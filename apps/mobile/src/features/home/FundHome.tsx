import React, { useMemo, useState } from "react";
import { Modal, Text, View } from "react-native";
import { randomUUID } from "expo-crypto";
import { useNetworkState } from "expo-network";
import { canOpenReview, reviewQueue, type FundScreenProps } from "../funds/client";
import { en } from "../../en";
import { LedgerScreen } from "../ledger/LedgerScreen";
import { Corrections } from "../funds/Corrections";
import { correction as t } from "../funds/correctionText";
import { Charges } from "../funds/Charges";
import { CashPayments } from "../funds/CashPayments";
import { HomeScreen } from "./HomeScreen";
import { UpiHandoff } from "../funds/UpiHandoff";
import { PayScreen } from "../payments/PayScreen";
import { ReviewScreen } from "../payments/ReviewScreen";
import { createSession } from "../payments/session";
import { Button, s } from "../payments/ui";

// Keep the intent on the selected client while Pay and Review mount and unmount.
export function FundHome({ fundId, client, role }: FundScreenProps) {
  const session = useMemo(() => createSession(fundId, client, randomUUID), [fundId, client]);
  const [revision, reload] = useState(0);
  const reviewer = canOpenReview(role);
  const loadQueue = useMemo(
    () => (reviewer ? () => reviewQueue({ role, client }) : session.myPending),
    [client, role, session, reviewer],
  );
  const [page, setPage] = useState<"home" | "pay" | "review" | "ledger" | "corrections">("home");
  const network = useNetworkState();
  const online = network.isConnected === true && network.isInternetReachable !== false;
  const today = new Date(Date.now() + 330 * 60000).toISOString().slice(0, 10);
  const props = {
    fundId,
    session,
    today,
    online,
    onLedger: () => setPage("ledger"),
    onReview: () => setPage("review"),
    onBack: () => setPage("home"),
  };

  return (
    <>
      <Text style={s.link}>{en.roles[role]}</Text>
      {page === "home" ? (
        <>
          <HomeScreen key={revision} {...props} reviewer={reviewer} onPay={() => setPage("pay")} />
          <CashPayments key={fundId} client={client} online={online} refreshHome={() => reload(v => v + 1)} />
        </>
      ) : page === "corrections" ? null : (
        <Modal visible animationType="slide" onRequestClose={props.onBack}>
          <View style={s.page}>
            {page === "ledger" ? (
              <>
                <LedgerScreen {...props} />
                <Button secondary title={t.title} onPress={() => setPage("corrections")} />
              </>
            ) : page === "pay" ? (
              <PayScreen {...props} upi={(amountPaise, ready) =>
                <UpiHandoff key={session.instance} {...{ fundId, client, amountPaise, ready }} />} />
            ) : (
              <ReviewScreen {...props} reviewer={reviewer} loadQueue={loadQueue} />
            )}
          </View>
        </Modal>
      )}
      <Corrections key={session.instance} visible={page === "corrections"} session={session} client={client}
        online={online} role={role} close={() => setPage("ledger")} />
      <Charges key={fundId} client={client} online={online} refreshHome={() => reload(v => v + 1)} />
    </>
  );
}
