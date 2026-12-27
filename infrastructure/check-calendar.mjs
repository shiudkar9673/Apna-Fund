import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { readFileSync, writeFileSync, unlinkSync } from "node:fs";
import { randomUUID } from "node:crypto";
import { fileURLToPath } from "node:url";
import { get } from "node:https";
import { setTimeout as wait } from "node:timers/promises";

// Test-only fixtures and assertions against separate databases in the disposable calendar project.
const project = "apna-b2m6-calendar";
assert.equal(process.env.COMPOSE_PROJECT_NAME, project);
const root = new URL("../", import.meta.url);
const id = n => "00000000-0000-0000-0000-" + String(n).padStart(12, "0");
const fund = id(1);
const token = process.env.FUND_SERVICE_TOKEN;
if (!token) throw new Error("Set the local Financial-to-Fund service credential");
const ca = readFileSync(new URL(".local/fund-service.pem", root));
function sql(database, input) {
  return execFileSync("docker", ["compose", "-p", project, "exec", "-T", "postgres",
    "psql", "-U", "postgres", "-d", database, "-v", "ON_ERROR_STOP=1", "-qAt"],
    { input, encoding: "utf8", cwd: root, timeout: 30000 }).trim();
}
const cursor = () => sql("fund_db",
  "SELECT next_financial_date,coalesce(dispatch_version,0) FROM funds WHERE id='" + fund + "'");
async function until(predicate) {
  for (let i = 0; i < 60; i++) {
    if (predicate()) return;
    await wait(3000);
  }
  throw new Error("Calendar did not reach the expected checkpoint");
}
function roster(on, status, target = fund, credential = token) {
  return new Promise((resolve, reject) => {
    const path = "/internal/v1/funds/" + target + "/daily-roster?on=" + on;
    const req = get({ hostname: "127.0.0.1", port: 18082, servername: "fund-service", path, ca,
      headers: {Authorization: "Bearer " + credential} }, res => {
      let body = "";
      res.on("data", chunk => body += chunk);
      res.on("end", () => {
        try {
          assert.equal(res.statusCode, status);
          if (status === 200) assert.match(res.headers["cache-control"], /no-store/);
          resolve(JSON.parse(body));
        } catch (error) { reject(error); }
      });
    });
    req.on("error", reject);
    req.setTimeout(20000, () => req.destroy(new Error("Roster timeout")));
  });
}

sql("fund_db", `
  INSERT INTO funds(id,name,status,roster_version,first_financial_date,next_financial_date)
    VALUES ('${id(99)}','Setup fixture','SETUP',1,'2026-12-01','2026-12-01') ON CONFLICT DO NOTHING;
  INSERT INTO memberships(id,fund_id,user_id,role,active_from,ended_on)
    VALUES ('${id(14)}','${fund}','${id(4)}','MEMBER','2026-12-03','2026-12-05') ON CONFLICT DO NOTHING;
  INSERT INTO memberships(id,fund_id,user_id,role,joined_on,status)
    VALUES ('${id(15)}','${fund}','${id(5)}','MEMBER','2026-12-02','CATCH_UP_DUE') ON CONFLICT DO NOTHING;
  INSERT INTO memberships(id,fund_id,role,active_from,joined_on,display_name,offline_creator,offline_key)
    VALUES ('${id(16)}','${fund}','MEMBER','2026-12-03','2026-12-03','Offline','${id(3)}','${id(500)}')
    ON CONFLICT DO NOTHING;
`);
await roster("2026-12-01", 401, fund, "wrong");
await roster("2026-12-01", 404, id(99));
await roster("2026-12-01", 404, id(98));
await roster("2026-11-30", 404);
await roster("2026-12-11", 404);
for (const [on, ids] of [["2026-12-01",[12,13]],["2026-12-03",[12,13,14,16]],["2026-12-05",[12,13,16]]]) {
  assert.deepEqual(await roster(on, 200), { fundStatus: "LIVE", firstFinancialDate: "2026-12-01",
    rosterVersion: 1, on, effectiveRoster: ids.map(id) });
}
console.log("Private dated roster, effective intervals and Setup exclusion passed");
if (cursor() !== "2026-12-11|0") {
  await until(() => cursor() === "2026-12-01|1");
  assert.equal(sql("financial_db", "SELECT count(*) FROM job_runs"), "0");
  sql("financial_db", `INSERT INTO fund_rules(fund_id,version,effective_from,contribution,interest_rate_bps,
    loan_limit,max_loan_months,deadline_day,grace_days,penalty_per_day)
    VALUES ('${fund}',1,'2026-12-01',70000,0,100000,6,20,0,0) ON CONFLICT DO NOTHING;`);
  await until(() => cursor() === "2026-12-11|0");
}
const runs = () => sql("financial_db", "SELECT business_date,id FROM job_runs WHERE fund_id='" + fund + "' ORDER BY business_date");
const before = runs();
assert.deepEqual(before.split("\n").map(row => row.split("|")[0]),
  Array.from({ length: 10 }, (_, i) => "2026-12-" + String(i + 1).padStart(2, "0")));
assert.equal(sql("fund_db", "SELECT next_financial_date,dispatch_version FROM funds WHERE status='SETUP' AND id='" + id(99) + "'"), "2026-12-01|");
// Simulate a lost Fund checkpoint after Financial committed the last date.
sql("fund_db", "UPDATE funds SET next_financial_date='2026-12-10',dispatch_version=1 WHERE id='" + fund + "'");
await until(() => cursor() === "2026-12-11|0");
assert.equal(runs(), before);
assert.equal(sql("financial_db", "SELECT count(*),sum(amount) FROM charges WHERE type='CONTRIBUTION'"), "2|140000");
assert.equal(sql("financial_db", "SELECT cash,outstanding_principal,reserved,residual FROM fund_accounts WHERE fund_id='" + fund + "'"), "0|0|0|0");
console.log("10 ordered dates, unchanged replay IDs, two contributions and unchanged cash passed");


// Exercise a stale, uncommitted request independently of the completed first fund.
const second = id(88);
sql("financial_db", "INSERT INTO fund_accounts (fund_id) VALUES ('" + second + "') ON CONFLICT DO NOTHING");
sql("fund_db", `
  INSERT INTO funds(id,name,status,roster_version,first_financial_date,next_financial_date,dispatch_version)
    VALUES ('${second}','Version fixture','LIVE',2,'2026-12-10','2026-12-10',1) ON CONFLICT DO NOTHING;
  INSERT INTO memberships(id,fund_id,user_id,role,active_from)
    VALUES ('${id(89)}','${second}','${id(3)}','ADMIN','2026-12-10') ON CONFLICT DO NOTHING;`);
const secondCursor = () => sql("fund_db", "SELECT next_financial_date,coalesce(dispatch_version,0) FROM funds WHERE id='" + second + "'");
if (secondCursor() !== "2026-12-11|0") {
  await until(() => secondCursor() === "2026-12-10|0");
  assert.equal(sql("financial_db", "SELECT count(*) FROM job_runs WHERE fund_id='" + second + "'"), "0");
  console.log("Stale version released without skipping the second fund's date");
  sql("financial_db", `INSERT INTO fund_rules(fund_id,version,effective_from,contribution,interest_rate_bps,
    loan_limit,max_loan_months,deadline_day,grace_days,penalty_per_day)
    VALUES ('${second}',1,'2026-12-01',70000,0,100000,6,20,0,0) ON CONFLICT DO NOTHING;`);
  await until(() => secondCursor() === "2026-12-11|0");
}
assert.equal(sql("financial_db", "SELECT business_date,roster_version FROM job_runs WHERE fund_id='" + second + "'"), "2026-12-10|2");
assert.equal(runs(), before);
console.log("Independent checkpoint and current version retry passed");

if (process.argv.includes("--bru")) bruno({ baseUrl: "https://127.0.0.1:18082", serviceToken: token });
function bruno(values) {
  const folder = new URL(".local/bru/node_modules/@usebruno/cli/", root);
  const { bin } = JSON.parse(readFileSync(new URL("package.json", folder)));
  const cli = fileURLToPath(new URL(typeof bin === "string" ? bin : bin.bru, folder));
  const env = new URL(".local/" + randomUUID() + ".bru", root);
  const vars = Object.entries(values).map(([key, value]) => "  " + key + ": " + value);
  writeFileSync(env, ["vars {", ...vars, "}", ""].join("\n"), { flag: "wx", mode: 0o600 });
  const requests = ["Roster.bru"];
  try {
    execFileSync(process.execPath, [cli, "run", ...requests, "--env-file", fileURLToPath(env)], {
      cwd: new URL("contracts/calendar-bruno/", root), stdio: "inherit", timeout: 120000,
    });
  } finally {
    unlinkSync(env);
  }
}
