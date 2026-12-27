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
  if (path.includes("/upi-recipient") && expected === 200)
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
  const requests = ["Recipient.bru"];
  try {
    execFileSync(process.execPath, [cli, "run", ...requests, "--env-file", fileURLToPath(env)], {
      cwd: new URL("contracts/upi-bruno/", root), stdio: "inherit", timeout: 120000,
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

try {
  const member = await login("member"), admin = await login("admin"), outsider = await login("outsider");
  const root = "/api/v1/funds/" + seed.fundId;
  const path = root + "/upi-recipient";
  const expected = { fundId: seed.fundId, upiId: "apna.demo@invalid", payeeName: "Demo Admin", demo: true };
  const before = await call(root + "/dashboard", member, 200);
  await call(path, null, 401);
  await call(path, outsider, 404);
  await call("/api/v1/funds/" + randomUUID() + "/upi-recipient", member, 404);
  assert.deepEqual(await call(path, member, 200), expected);
  assert.deepEqual(await call(path, admin, 200), expected);
  if (process.argv.includes("--bru")) bruno({ baseUrl: base + "/api/v1", fundId: seed.fundId, memberToken: member });
  assert.deepEqual(await call(root + "/dashboard", member, 200), before);
  assert.deepEqual((await call(root + "/payments", member, 200)).items, []);
  console.log("Recipient access, privacy and unchanged demo balances passed");
} finally {
  for (const refreshToken of sessions) await call("/api/v1/auth/logout", null, 204, { refreshToken });
}
