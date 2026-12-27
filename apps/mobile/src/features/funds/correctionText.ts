export const correction = {
  title: "Payment corrections", cash: "Cash balance", empty: "No payment receipts yet.",
  types: { CONTRIBUTION: "Contribution", ADVANCE_IN: "Advance", INTEREST: "Interest", PENALTY: "Penalty" },
  row: "Receipt allocation", total: "Whole payment", reverse: "Reverse payment",
  reason: "Reason for correction", public: "All active members can read this reason. Use 1–255 characters.",
  review: "Review reversal", cancel: "Cancel", submit: "Reverse whole payment",
  warning: "This reverses the entire payment, including all allocations. Dues may reopen. An Admin payment requires independent Vice Admin approval.",
  unknownTotal: "Only this allocation is shown. The full amount may be higher. Verify the original payment before continuing.",
  confirm: "Review pending reversal", approve: "Confirm whole reversal", pending: "Awaiting Vice Admin",
  posted: "Reversed", retry: "Retry same request",
  unknown: "Delivery uncertain. Retry the original request to retrieve its result.",
  conflict: "Correction unavailable. Check the refreshed ledger and permissions before trying again.",
  result: "Original response", linked: "Correction for entry", entry: "Entry",
};
