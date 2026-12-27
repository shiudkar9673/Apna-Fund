import React from "react";
import { render, fireEvent, screen, waitFor } from "@testing-library/react-native";
import { Corrections } from "../src/features/funds/Corrections";
import { correction as t } from "../src/features/funds/correctionText";
import { receipts, validReason } from "../src/features/funds/correction";

jest.mock("expo-crypto", () => ({ randomUUID: () => "operation" }));
const entry = { id: "receipt", entryType: "CONTRIBUTION", effectiveDate: "2026-12-10", amountPaise: "70000" };
const waiting = { ...entry, reversalStatus: "PENDING", reason: "Duplicate" };
const posted = { id: "correction", reversesId: entry.id, reason: "Duplicate", amountPaise: "70000", entryType: "REVERSAL" };
const press = title => fireEvent.press(screen.getByText(title));

test("independent decisions and linked history", () => {
  for (const reason of [" ", "a\nb", "x".repeat(256)]) expect(validReason(reason)).toBe(false);
  expect(receipts([entry], "MEMBER")[0].action).toBeUndefined();
  expect(receipts([entry], "VICE_ADMIN")[0].action).toBeUndefined();
  expect(receipts([waiting], "ADMIN")[0].action).toBeUndefined();
  expect(receipts([waiting], "VICE_ADMIN")[0].action).toBe("confirm");
  expect(receipts([entry, posted], "ADMIN")).toMatchObject([{ posted, action: undefined }]);
  expect(receipts([{ ...entry, entryType: "OPENING" }], "ADMIN")).toEqual([]);
});

test("review warns about split receipts, blocks offline and retries only the original intent", async () => {
  const session = { ledger: jest.fn().mockResolvedValue({ entries: [entry], cashPaise: "75000" }) };
  const client = { reverse: jest.fn().mockRejectedValueOnce(new Error("timeout"))
    .mockResolvedValue({ id: "op", amountPaise: "75000", status: "POSTED", effectiveOn: "2026-12-11" }) };
  const view = (online, visible = true) => <Corrections role="ADMIN" close={jest.fn()} {...{ session, client, online, visible }} />;
  const { rerender } = render(view(true));
  await screen.findByText(t.reverse);
  press(t.reverse);
  fireEvent.changeText(screen.getByLabelText(t.reason), " Duplicate ");
  press(t.review);
  expect(screen.getByText(t.unknownTotal)).toBeTruthy();
  rerender(view(false));
  press(t.submit);
  expect(client.reverse).not.toHaveBeenCalled();
  rerender(view(true));
  await waitFor(() => expect(screen.getByText(t.submit)).toBeEnabled());
  press(t.submit);
  await screen.findByText(t.unknown);
  rerender(view(true, false));
  rerender(view(true));
  await screen.findByText(t.retry);
  press(t.retry);
  await screen.findByText(t.total);
  expect(client.reverse.mock.calls).toEqual(Array(2).fill(["receipt", "Duplicate", "operation"]));
}, 20000);

test("vice confirmation sends only the selected ID and key, refreshes on conflict", async () => {
  const session = { ledger: jest.fn().mockResolvedValueOnce({ entries: [waiting], cashPaise: "70000" })
    .mockResolvedValue({ entries: [entry, posted], cashPaise: "0" }) };
  const client = { confirmReversal: jest.fn().mockRejectedValue(new Error("409")) };
  render(<Corrections visible online role="VICE_ADMIN" close={jest.fn()} {...{ session, client }} />);
  await screen.findByText(t.confirm);
  press(t.confirm);
  press(t.approve);
  await screen.findByText(t.conflict);
  await screen.findByText(/Correction for entry/);
  expect(client.confirmReversal).toHaveBeenCalledWith("receipt", "operation");
  expect(screen.queryByText(t.confirm)).toBeNull();
}, 20000);
