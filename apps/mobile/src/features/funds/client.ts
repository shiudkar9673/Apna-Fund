import type { Charge, WaiverRequest, WaiverReceipt } from "./waiver";
import type { RuleSnapshot, RuleChange, RuleVersion } from "./rules";
import type { Fund } from "../../api";

export type UpiRecipient = { fundId: string; upiId: string | null; payeeName: string | null; demo: boolean };
export type Dashboard = { cashPaise: string; totalPaise: string; duesPaise: string };
export type Submission = {
  purpose: "DUES"; method: "UPI"; amountPaise: string; upiRef: string; paidOn: string;
};
export type CashMember = { id: string; displayName?: string | null; offline: boolean; role: Fund["role"] };
export type CashMembers = { self: string; items: CashMember[] };
export type CashSubmission = {
  method: "CASH"; purpose: "DUES"; payerMembershipId: string; amountPaise: string; paidOn: string;
};
export type Payment = {
  method?: "UPI" | "CASH"; payerMembershipId?: string; recordedByMembershipId?: string;
  recordedAt?: string; disputeReason?: string;
  id: string; amountPaise: string; upiRef?: string; paidOn?: string; payerName?: string;
  status: "SUBMITTED" | "CONFIRMED" | "REJECTED" | "DISPUTED" | "REVERSED";
};
export type Entry = {
  id: string; entryType: string; amountPaise: string; effectiveDate?: string;
  reversesId?: string; reversalStatus?: "PENDING"; reason?: string;
  paymentId?: string; paymentAmountPaise?: string;
};
export type Reversal = {
  id: string; paymentId: string; amountPaise: string; status: "PENDING" | "POSTED"; effectiveOn: string | null;
};

type Transport = (path: string, options: RequestInit) => Promise<unknown>;
export type FundClient = Omit<ReturnType<typeof createFundClient>, "close">;
export type FundScreenProps = { fundId: string; role: Fund["role"]; client: FundClient };

export function createFundClient(fundId: string, send: Transport) {
  const root = "/funds/" + encodeURIComponent(fundId);
  let active = true;
  function checkActive() {
    if (!active) throw new Error("inactive fund");
  }

  async function call<T>(path: string, options: RequestInit = {}): Promise<T> {
    checkActive();
    const data = await send(root + path, options);
    checkActive();
    return data as T;
  }

  return {
    close() { active = false; },
    rules: () => call<RuleSnapshot>("/rules"),
    scheduleRules: (body: RuleChange, key: string) => call<RuleVersion>("/rules", {
      method: "POST",
      headers: { "Content-Type": "application/json", "Idempotency-Key": key },
      body: JSON.stringify(body),
    }),
    upiRecipient: () => call<UpiRecipient>("/upi-recipient"),
    dashboard: () => call<Dashboard>("/dashboard"),
    payments: () => call<{ items: Payment[] }>("/payments"),
    ledger: () => call<{ items: Entry[] }>("/ledger"),
    reverse: (id: string, reason: string, key: string) =>
      call<Reversal>("/ledger/" + encodeURIComponent(id) + "/reverse", {
        method: "POST", headers: { "Content-Type": "application/json", "Idempotency-Key": key },
        body: JSON.stringify({ reason }),
      }),
    confirmReversal: (id: string, key: string) =>
      call<Reversal>("/ledger/" + encodeURIComponent(id) + "/reverse/confirm", {
        method: "POST", headers: { "Idempotency-Key": key },
      }),
    charges: (month: string) => call<{ items: Charge[] }>("/charges?month=" + encodeURIComponent(month)),
    waive: (id: string, body: WaiverRequest, key: string) =>
      call<WaiverReceipt>("/charges/" + encodeURIComponent(id) + "/waive", {
        method: "POST", headers: { "Content-Type": "application/json", "Idempotency-Key": key },
        body: JSON.stringify(body),
      }),
    cashMembers: () => call<CashMembers>("/cash-members"),
    disputeCash: (id: string, reason: string, key: string) =>
      call<Payment>("/payments/" + encodeURIComponent(id) + "/dispute", {
        method: "POST", headers: { "Content-Type": "application/json", "Idempotency-Key": key },
        body: JSON.stringify({ reason }),
      }),
    submit: (body: Submission | CashSubmission, key: string) => call<Payment>("/payments", {
      method: "POST",
      headers: { "Content-Type": "application/json", "Idempotency-Key": key },
      body: JSON.stringify(body),
    }),
    confirm: (paymentId: string, key: string) =>
      call<Payment>("/payments/" + encodeURIComponent(paymentId) + "/confirm", {
        method: "POST", headers: { "Idempotency-Key": key },
      }),
  };
}

export function rupees(paise: string) {
  if (!/^\d+$/.test(paise)) throw new Error("Invalid paise");
  const digits = paise.padStart(3, "0");
  const fraction = digits.slice(-2);
  return "₹" + BigInt(digits.slice(0, -2)).toLocaleString("en-IN")
    + (fraction === "00" ? "" : "." + fraction);
}

export function canOpenReview(role: Fund["role"]) {
  return role === "ADMIN" || role === "VICE_ADMIN";
}

// The list endpoint also returns the payer's own entries. Only Financial can
// decide whether this particular reviewer may confirm a given payment.
export async function reviewQueue({ role, client }: Pick<FundScreenProps, "role" | "client">) {
  if (!canOpenReview(role)) throw new Error("403");
  const { items } = await client.payments();
  return items.filter(item => item.method !== "CASH" && item.status === "SUBMITTED");
}
