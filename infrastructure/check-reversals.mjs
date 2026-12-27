import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { writeFileSync, unlinkSync, readFileSync } from "node:fs";
import { randomUUID } from "node:crypto";

const base = "https://127.0.0.1:18080";
const seed = JSON.parse(readFileSync(new URL("../contracts/seed.json", import.meta.url)));
const sessions = [];
async function call(path, token, expected, body, key, retry = true) {
  const response = await fetch(base + path, {
    method: body || key ? "POST" : "GET",
    headers: {
      "Content-Type": "application/json",
      ...(token && { Authorization: "Bearer " + token }),
      ...(key && { "Idempotency-Key": key }),
    },
    body: body && JSON.stringify(body),
    signal: AbortSignal.timeout(25000),
  });
  if (retry && [502, 503, 504].includes(response.status) && (key || !body)) {
    await new Promise(resolve => setTimeout(resolve, 2000));
    return call(path, token, expected, body, key, false);
  }
  assert.equal(response.status, expected, path.replace(/invitations\/.+\/accept/, "invitations/[code]/accept") + " returned " + response.status);
  if (path.includes("/reverse") && expected === 200)
    assert.match(response.headers.get("cache-control") ?? "", /no-store/);
  if (response.ok && expected !== 204) return response.json();
}
function bruno(values) {
  const root = new URL("../", import.meta.url);
  const folder = new URL(".local/bru/node_modules/@usebruno/cli/", root);
  const { bin } = JSON.parse(readFileSync(new URL("package.json", folder)));
  const cli = fileURLToPath(new URL(typeof bin === "string" ? bin : bin.bru, folder));
  const env = new URL(".local/" + randomUUID() + ".bru", root);
  const vars = Object.entries(values).map(([key, value]) => "  " + key + ": " + value);
  writeFileSync(env, ["vars {", ...vars, "}", ""].join("\n"), { flag: "wx", mode: 0o600 });
  const requests = ["History.bru"];
  try {
    execFileSync(process.execPath, [cli, "run", ...requests, "--env-file", fileURLToPath(env)], {
      cwd: new URL("contracts/reversal-bruno/", root), stdio: "inherit", timeout: 120000,
    });
  } finally {
    unlinkSync(env);
  }
}

async function login(name) {
  const session = await call("/api/v1/auth/google", null, 200, { idToken: "local-" + name });
  sessions.push(session.refreshToken);
  return session.accessToken;
}


// Synthetic isolated project only. Fixed operation keys allow a rerun on this fixture.
const key = n => "00000000-0000-0000-0000-0000000005" + String(n).padStart(2, "0");
try {
  const member = await login("member"), admin = await login("admin"), vice = await login("outsider");
  const root = "/api/v1/funds/" + seed.fundId;
  const ledger = async () => (await call(root + "/ledger", member, 200)).items;
  const balance = () => call(root + "/dashboard", member, 200);
  const pay = async (actor, reviewer, amountPaise, n) => {
    const p = await call(root + "/payments", actor, 201, {
      method: "UPI", purpose: "DUES", paidOn: seed.paidOn, amountPaise, upiRef: "2612100005" + n,
    }, key(n));
    await call(root + "/payments/" + p.id + "/confirm", reviewer, 200, null, key(n + 1));
    return p.id;
  };
  const path = id => root + "/ledger/" + id + "/reverse";
  const body = { reason: "Duplicate receipt" };
  const payment = await pay(member, admin, "75000", 10);
  const original = await ledger();
  const entry = original.find(e => e.entryType === "CONTRIBUTION");
  const sibling = original.find(e => e.entryType === "ADVANCE_IN" && e.amountPaise === "5000");
  const route = path(entry.id);
  await call(route, member, 403, body, randomUUID());
  await call(route, vice, 403, body, randomUUID());
  await call(route, admin, 422, { reason: " " }, randomUUID());
  await call(path(randomUUID()), admin, 404, body, randomUUID());
  if (original.length === 2) assert.equal((await balance()).cashPaise, "75000");
  const direct = await call(route, admin, 200, body, key(12));
  assert.equal(direct.status, "POSTED");
  assert.equal(direct.paymentId, payment);
  assert.equal(direct.amountPaise, "75000");
  assert.deepEqual(await call(route, admin, 200, body, key(12)), direct);
  await call(route, admin, 409, { reason: "Changed" }, key(12));
  await call(path(sibling.id), admin, 409, body, randomUUID());
  const corrected = await ledger();
  for (const row of [entry, sibling]) {
    const links = corrected.filter(e => e.reversesId === row.id);
    assert.equal(links.length, 1);
    assert.equal(links[0].amountPaise, row.amountPaise);
    assert.equal(links[0].reason, body.reason);
  }
  assert.equal((await balance()).duesPaise, "70000");
  const adminPayment = await pay(admin, vice, "12000", 20);
  const own = (await ledger()).find(e => e.entryType === "ADVANCE_IN" && e.amountPaise === "12000");
  const request = path(own.id);
  const pending = await call(request, admin, 200, body, key(22));
  assert.equal(pending.status, "PENDING");
  assert.equal(pending.paymentId, adminPayment);
  assert.equal(pending.effectiveOn ?? null, null);
  const waiting = await ledger();
  if (!waiting.some(e => e.reversesId === own.id)) {
    assert.equal(waiting.find(e => e.id === own.id).reversalStatus, "PENDING");
    assert.equal((await balance()).cashPaise, "12000");
  }
  const confirm = request + "/confirm";
  await call(confirm, admin, 403, null, randomUUID());
  await call(confirm, member, 403, null, randomUUID());
  await call(confirm, vice, 422, {}, randomUUID());
  const posted = await call(confirm, vice, 200, null, key(23));
  assert.equal(posted.id, pending.id);
  assert.equal(posted.status, "POSTED");
  assert.deepEqual(await call(confirm, vice, 200, null, key(23)), posted);
  assert.deepEqual(await call(request, admin, 200, body, key(22)), pending);
  assert.deepEqual(await balance(), { cashPaise: "0", totalPaise: "0", duesPaise: "70000" });
  const end = await ledger();
  assert.equal(end.length, 6);
  assert.equal(end.filter(e => e.reversesId === own.id).length, 1);
  assert.ok(!end.some(e => e.reversalStatus));
  if (process.argv.includes("--bru")) bruno({ baseUrl: base + "/api/v1", fundId: seed.fundId, memberToken: member });
  console.log("Direct, independent review, denial, replay, linked history and reconciliation passed");
} finally {
  for (const refreshToken of sessions) await call("/api/v1/auth/logout", null, 204, { refreshToken });
}
