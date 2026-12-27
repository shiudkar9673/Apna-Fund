import assert from "node:assert/strict";
import test from "node:test";
import { createFundClient, rupees } from "../src/features/funds/client.ts";

test("T19: discarded requests cannot show a previous fund", async () => {
  let resolve;
  const old = createFundClient("first", () => new Promise(done => { resolve = done; }));
  const pending = old.dashboard();
  old.close();
  const next = createFundClient("second", async path => ({ path }));
  assert.equal((await next.dashboard()).path, "/funds/second/dashboard");
  resolve({ totalPaise: "70000" });
  await assert.rejects(pending, /inactive/);
  await assert.rejects(old.payments(), /inactive/);
});

test("retries preserve keys, path and payment payload", async () => {
  const requests = [];
  const client = createFundClient("demo", async (path, options) => requests.push([path, options]));
  const body = { amountPaise: "70000", method: "UPI", purpose: "DUES", paidOn: "2026-12-10", upiRef: "123" };
  await client.submit(body, "intent");
  await client.submit(body, "intent");
  await client.confirm("payment", "decision");
  assert.deepEqual(requests[0], requests[1]);
  assert.equal(requests[0][1].headers["Idempotency-Key"], "intent");
  assert.equal(requests[2][0], "/funds/demo/payments/payment/confirm");
  assert.equal(requests[2][1].headers["Idempotency-Key"], "decision");
});

test("format paise without floating point", () => {
  assert.equal(rupees("0"), "₹0");
  assert.equal(rupees("70000"), "₹700");
  assert.equal(rupees("10000001"), "₹1,00,000.01");
});

test("P14 rules are scoped to the selected fund and replay the same version and key", async () => {
  const sent = [];
  const client = createFundClient("circle", async (path, options) => sent.push([path, options]));
  const body = { expectedVersion: 2, effectiveFrom: "2027-01-01" };
  await client.rules();
  await client.scheduleRules(body, "intent");
  await client.scheduleRules(body, "intent");
  assert.equal(sent[0][0], "/funds/circle/rules");
  assert.deepEqual(sent[1], sent[2]);
  assert.equal(sent[1][0], sent[0][0]);
  assert.equal(sent[1][1].method, "POST");
  assert.equal(sent[1][1].headers["Idempotency-Key"], "intent");
  assert.deepEqual(JSON.parse(sent[1][1].body), body);
  client.close();
  await assert.rejects(client.rules(), /inactive/);
});

test("cash controls stay separate from UPI review and preserve the decision key", async () => {
  const sent = [];
  const client = createFundClient("circle", async (path, opts) => {
    sent.push([path, opts]);
    return { items: [{ method: "CASH", status: "SUBMITTED" }] };
  });
  await client.cashMembers();
  assert.equal(sent[0][0], "/funds/circle/cash-members");
  await client.disputeCash("p", "Amount differs", "key");
  assert.equal(sent[1][0], "/funds/circle/payments/p/dispute");
  assert.equal(sent[1][1].headers["Idempotency-Key"], "key");
  assert.deepEqual(JSON.parse(sent[1][1].body), { reason: "Amount differs" });
  const { reviewQueue } = await import("../src/features/funds/client.ts");
  assert.deepEqual(await reviewQueue({ client, role: "ADMIN" }), []);
});

test("P04 charge reads and waiver retry stay in the selected fund", async () => {
  const requests = [];
  const client = createFundClient("circle", async (path, options) => requests.push([path, options]));
  await client.charges("2026-12");
  const body = { reason: "Office closed", amountPaise: "2000" };
  await client.waive("charge", body, "key");
  await client.waive("charge", body, "key");
  assert.equal(requests[0][0], "/funds/circle/charges?month=2026-12");
  assert.equal(requests[1][0], "/funds/circle/charges/charge/waive");
  assert.equal(requests[1][1].headers["Idempotency-Key"], "key");
  assert.deepEqual(JSON.parse(requests[1][1].body), body);
  assert.deepEqual(requests[1], requests[2]);
  client.close();
  await assert.rejects(client.waive("charge", body, "key"), /inactive/);
});

test("P06 reversal retries preserve reason, confirmation is bodyless and scoped", async () => {
  const requests = [];
  const client = createFundClient("circle", async (path, options) => requests.push([path, options]));
  await client.reverse("a/b", "Duplicate", "request");
  await client.reverse("a/b", "Duplicate", "request");
  await client.confirmReversal("a/b", "decision");
  assert.deepEqual(requests[0], requests[1]);
  assert.equal(requests[0][0], "/funds/circle/ledger/a%2Fb/reverse");
  assert.equal(requests[0][1].method, "POST");
  assert.deepEqual(JSON.parse(requests[0][1].body), { reason: "Duplicate" });
  assert.equal(requests[2][0], requests[0][0] + "/confirm");
  assert.equal(requests[2][1].headers["Idempotency-Key"], "decision");
  assert.equal(requests[2][1].body, undefined);
  client.close();
  await assert.rejects(client.reverse("a", "Duplicate", "request"), /inactive/);
});

test("P05 reads only the current fund's UPI destination", async () => {
  const paths = [];
  const client = createFundClient("one", async path => paths.push(path));
  await client.upiRecipient();
  client.close();
  await assert.rejects(client.upiRecipient(), /inactive/);
  assert.deepEqual(paths, ["/funds/one/upi-recipient"]);
});
