import type { Entry, FundScreenProps } from "./client";
import { correction } from "./correctionText";

export function validReason(value: string) {
  return !!value.trim() && value.length <= 255 && !/[\x00-\x1f\x7f-\x9f]/.test(value);
}

export function receipts(entries: Entry[], role: FundScreenProps["role"]) {
  const links = new Map(entries.filter(e => e.reversesId).map(e => [e.reversesId, e]));
  const pending = new Set(entries.filter(e => e.reversalStatus === "PENDING" && e.paymentId).map(e => e.paymentId));
  return entries.flatMap(entry => {
    if (entry.reversesId || !Object.prototype.hasOwnProperty.call(correction.types, entry.entryType)) return [];
    const posted = links.get(entry.id);
    const waiting = entry.reversalStatus === "PENDING";
    const action = posted ? undefined : waiting
      ? role === "VICE_ADMIN" && entry.reason ? "confirm" as const : undefined
      : role === "ADMIN" && !entry.reversalStatus && !pending.has(entry.paymentId) ? "reverse" as const : undefined;
    return [{ entry, posted, waiting, action, label: correction.types[entry.entryType as keyof typeof correction.types] }];
  });
}
