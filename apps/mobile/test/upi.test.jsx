import React from "react";
import { Linking } from "react-native";
import { render, fireEvent, screen, waitFor } from "@testing-library/react-native";
import QRCode from "react-native-qrcode-svg";
import * as clipboard from "expo-clipboard";
import { UpiHandoff } from "../src/features/funds/UpiHandoff";
import { upi as t } from "../src/features/funds/upiText";
import { destination, upiLink } from "../src/features/funds/upi";
import { PayScreen } from "../src/features/payments/PayScreen";
import { createSession } from "../src/features/payments/session";

jest.mock("expo-clipboard", () => ({ setStringAsync: jest.fn().mockResolvedValue(true) }));
jest.setTimeout(30000);
const fixture = { fundId: "demo", upiId: "apna.demo@invalid", payeeName: "Demo Admin", demo: true };
const uri = "upi://pay?pa=apna.demo%40invalid&pn=Demo%20Admin&am=700.25&cu=INR";
const press = label => fireEvent.press(screen.getByText(label));
afterEach(() => jest.restoreAllMocks());

test("recipient cannot change the scheme, amount or fund", () => {
  const to = destination(fixture, "demo");
  expect(upiLink(to, "70025")).toBe(uri);
  expect(upiLink(to, "1")).toContain("&am=0.01&");
  expect(upiLink(to, "9007199254740993")).toContain("&am=90071992547409.93&");
  expect(upiLink(to, "0")).toBeUndefined();
  expect(upiLink({ ...to, payeeName: "A & B" }, "100")).toContain("pn=A%20%26%20B&am=1.00");
  expect(() => destination(fixture, "other")).toThrow();
  expect(() => destination({ ...fixture, upiId: "a@invalid&am=1" }, "demo")).toThrow();
});

test("missing app opens the matching QR, copy uses only the ID, and editing resets QR", async () => {
  const open = jest.spyOn(Linking, "openURL").mockRejectedValue(new Error("no handler"));
  const client = { upiRecipient: async () => fixture };
  const view = (amountPaise, ready = true) => <UpiHandoff fundId="demo" {...{ ready, amountPaise, client }} />;
  const { rerender } = render(view("70025"));
  await screen.findByText(t.open);
  press(t.open);
  await screen.findByText(t.unavailable);
  expect(open).toHaveBeenCalledWith(uri);
  expect(screen.UNSAFE_getByType(QRCode).props.value).toBe(uri);
  press(t.copy);
  await screen.findByText(t.copied);
  expect(clipboard.setStringAsync).toHaveBeenCalledWith(fixture.upiId);
  clipboard.setStringAsync.mockRejectedValueOnce(new Error("unavailable"));
  press(t.copy);
  await screen.findByText(t.copyFailed);
  rerender(view("1"));
  expect(screen.queryByText(t.hide)).toBeNull();
  rerender(view("1", false));
  expect(screen.queryByText(fixture.upiId)).toBeNull();
});

test("UPI launch response never submits, explicit payment details remain separate", async () => {
  const open = jest.spyOn(Linking, "openURL").mockResolvedValue("SUCCESS");
  const client = { dashboard: async () => ({ cashPaise: "0", totalPaise: "0", duesPaise: "70025" }),
    upiRecipient: async () => fixture, submit: jest.fn() };
  const session = createSession("demo", client, () => "key");
  render(<PayScreen online session={session} fundId="demo" today="2026-12-10" onBack={jest.fn()} onReview={jest.fn()}
    upi={(amountPaise, ready) => <UpiHandoff fundId="demo" {...{ amountPaise, ready, client }} />} />);
  await screen.findByText(t.open);
  press(t.open);
  await waitFor(() => expect(open).toHaveBeenCalledWith(uri));
  expect(client.submit).not.toHaveBeenCalled();
  press("Enter payment details");
  expect(screen.getByLabelText("UPI reference number").props.value).toBe("");
  expect(client.submit).not.toHaveBeenCalled();
});

test("unavailable and unconfigured recipients never expose a destination", async () => {
  const client = { upiRecipient: jest.fn().mockRejectedValueOnce(new Error("503"))
    .mockResolvedValue({ ...fixture, upiId: null, payeeName: null }) };
  render(<UpiHandoff fundId="demo" ready amountPaise="100" client={client} />);
  await screen.findByText(t.retry);
  press(t.retry);
  await screen.findByText(t.missing);
  expect(screen.queryByText(t.open)).toBeNull();
});
