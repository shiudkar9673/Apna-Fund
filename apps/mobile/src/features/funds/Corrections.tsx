import React, { useRef, useState } from "react";
import { Modal, Text, TextInput, View } from "react-native";
import { randomUUID } from "expo-crypto";
import { statusOf, type Session } from "../payments/session";
import { Button, Page, Row, s, useRead } from "../payments/ui";
import { rupees, type FundScreenProps, type Reversal } from "./client";
import { receipts, validReason } from "./correction";
import { correction as t } from "./correctionText";

type Props = Omit<FundScreenProps, "fundId"> & {
  visible: boolean; session: Session; online: boolean; close: () => void;
};
type Intent = { id: string; action: "reverse" | "confirm"; reason: string; key: string };

export function Corrections(props: Props) {
  // An uncertain delivery belongs to this authenticated fund session, across modal remounts.
  const [pending, remember] = useState<Intent>();
  return props.visible ? <History {...props} pending={pending} remember={remember} /> : null;
}

function History({ session, client, online, role, close, pending, remember }: Props & {
  pending?: Intent; remember: (intent?: Intent) => void;
}) {
  const { data, indicator, ready, refresh } = useRead(session.ledger, online);
  const [selected, select] = useState<string>();
  const [reason, change] = useState("");
  const [review, preview] = useState<Intent>();
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<Reversal>();
  const [conflict, setConflict] = useState(false);
  const lock = useRef(false);
  const rows = data ? receipts(data.entries, role) : [];
  const intent = pending ?? review;
  const focus = intent?.id ?? selected;
  const back = () => { if (!lock.current) close(); };
  function reset() {
    select(undefined);
    change("");
    preview(undefined);
    remember(undefined);
  }
  async function send(request: Intent) {
    if (!ready || lock.current) return;
    lock.current = true;
    setBusy(true);
    try {
      const receipt = request.action === "confirm"
        ? await client.confirmReversal(request.id, request.key)
        : await client.reverse(request.id, request.reason, request.key);
      if (!receipt?.id || !["PENDING", "POSTED"].includes(receipt.status) ||
          !/^\d+$/.test(receipt.amountPaise)) throw new Error("Invalid receipt");
      reset();
      setResult(receipt);
      refresh();
    } catch (error) {
      if ([400, 401, 403, 404, 409, 422].includes(statusOf(error) ?? 0)) {
        reset();
        setConflict(true);
        refresh();
      } else remember(request);
    } finally {
      lock.current = false;
      setBusy(false);
    }
  }
  return <Modal visible animationType="slide" onRequestClose={back}>
    <Page title={t.title} back={back}>
      {indicator}
      {data && <Row label={t.cash} value={rupees(data.cashPaise)} />}
      {conflict && <Text style={s.warning}>{t.conflict}</Text>}
      {result && data && <View style={s.note} accessibilityLiveRegion="polite">
        <Text style={s.strong}>{t.result} · {result.status === "POSTED" ? t.posted : t.pending}</Text>
        <Row label={t.total} value={rupees(result.amountPaise)} />
        {result.effectiveOn && <Text style={s.body}>{result.effectiveOn}</Text>}
      </View>}
      {data && !rows.length && <Text style={s.body}>{t.empty}</Text>}
      {rows.map(({ entry, action, posted, waiting, label }) => {
        if (focus && focus !== entry.id) return null;
        return <View key={entry.id} style={s.note}>
          <Text style={s.heading}>{label} · {entry.effectiveDate}</Text>
          <Text selectable style={s.small}>{t.entry} · {entry.id}</Text>
          <Row label={t.row} value={rupees(entry.amountPaise)} />
          {entry.paymentAmountPaise && <Row label={t.total} value={rupees(entry.paymentAmountPaise)} />}
          {posted && <>
            <Text style={s.strong}>{t.posted} · {posted.effectiveDate} · −{rupees(posted.amountPaise)}</Text>
            <Text style={s.body}>{posted.reason}</Text>
            <Text selectable style={s.small}>{t.linked} · {posted.reversesId}</Text>
          </>}
          {waiting && <>
            <Text style={s.strong}>{t.pending}</Text>
            <Text style={s.body}>{entry.reason}</Text>
          </>}
          {!focus && action && <Button title={action === "reverse" ? t.reverse : t.confirm} disabled={!ready}
            onPress={() => {
              setResult(undefined);
              setConflict(false);
              select(entry.id);
              if (action === "confirm") preview({ id: entry.id, action, reason: entry.reason!, key: randomUUID() });
            }} />}
          {focus && !intent && <>
            <Text style={s.strong}>{t.reason}</Text>
            <Text style={s.body}>{t.public}</Text>
            <TextInput accessibilityLabel={t.reason} style={s.field} value={reason} maxLength={255} onChangeText={change} />
            <Button title={t.review} disabled={!ready || action !== "reverse" || !validReason(reason)}
              onPress={() => preview({ id: entry.id, reason: reason.trim(), action: "reverse", key: randomUUID() })} />
          </>}
          {intent && <>
            <Text style={s.warning}>{t.warning}</Text>
            {!entry.paymentAmountPaise && <Text style={s.strong}>{t.unknownTotal}</Text>}
            {!waiting && <Text style={s.body}>{intent.reason}</Text>}
            {pending && <Text style={s.warning}>{t.unknown}</Text>}
            <Button title={pending ? t.retry : intent.action === "reverse" ? t.submit : t.approve}
              disabled={busy || !ready || (!pending && (intent.action !== action ||
                (action === "confirm" && entry.reason !== intent.reason)))}
              onPress={() => send(intent)} />
          </>}
          {focus && !pending && <Button secondary disabled={busy} title={t.cancel} onPress={reset} />}
        </View>;
      })}
    </Page>
  </Modal>;
}
