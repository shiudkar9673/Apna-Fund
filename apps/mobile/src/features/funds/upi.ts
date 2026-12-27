import type { UpiRecipient } from "./client";

export function destination(data: UpiRecipient, fundId: string) {
  const { upiId, payeeName, demo } = data;
  if (data.fundId !== fundId || typeof demo !== "boolean") throw new Error("Invalid destination");
  if (upiId === null && payeeName === null) return null;
  if (typeof upiId !== "string" || upiId.length > 128 ||
      !/^[a-zA-Z0-9._-]+@[a-zA-Z0-9.-]+$/.test(upiId) ||
      typeof payeeName !== "string" || !payeeName.trim() || payeeName.length > 80 ||
      /[\x00-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]/.test(payeeName)) throw new Error("Invalid destination");
  return { upiId, payeeName: payeeName.trim(), demo };
}

export function upiLink(to: NonNullable<ReturnType<typeof destination>>, paise?: string) {
  if (!paise || !/^[1-9]\d{0,18}$/.test(paise) || BigInt(paise) > 9223372036854775807n) return;
  const amount = paise.padStart(3, "0");
  return "upi://pay?pa=" + encodeURIComponent(to.upiId) + "&pn=" + encodeURIComponent(to.payeeName)
    + "&am=" + amount.slice(0, -2) + "." + amount.slice(-2) + "&cu=INR";
}
