import React, { useEffect, useRef, useState } from "react";
import { AppState, Linking, Text, View } from "react-native";
import QRCode from "react-native-qrcode-svg";
import { Button, s } from "../payments/ui";
import { rupees, type FundClient } from "./client";
import { destination, upiLink } from "./upi";
import { upi as t } from "./upiText";

type Props = { fundId: string; client: FundClient; ready: boolean; amountPaise?: string };
type Recipient = ReturnType<typeof destination>;

export function UpiHandoff({ fundId, client, ready, amountPaise }: Props) {
  const [recipient, set] = useState<Recipient>();
  const [failed, fail] = useState(false);
  const [revision, reload] = useState(0);
  const [foreground, active] = useState(AppState.currentState !== "background");
  useEffect(() => {
    const sub = AppState.addEventListener("change", state => active(state === "active"));
    return () => sub.remove();
  }, []);
  useEffect(() => {
    let current = true;
    set(undefined);
    fail(false);
    if (ready && foreground) {
      client.upiRecipient().then(data => destination(data, fundId))
        .then(to => { if (current) set(to); })
        .catch(() => { if (current) fail(true); });
    }
    return () => { current = false; };
  }, [client, fundId, foreground, ready, revision]);

  if (!ready || !foreground) return null;
  if (failed) return <View>
    <Text style={s.warning}>{t.error}</Text>
    <Button secondary title={t.retry} onPress={() => reload(n => n + 1)} />
  </View>;
  if (recipient === undefined) return <Text style={s.body}>{t.loading}</Text>;
  if (!recipient) return <Text style={s.warning}>{t.missing}</Text>;
  return <Options key={amountPaise} to={recipient} amount={amountPaise} />;
}

function Options({ to, amount }: { to: NonNullable<Recipient>; amount?: string }) {
  const [qr, show] = useState(false);
  const [message, notify] = useState("");
  const [busy, setBusy] = useState(false);
  const guard = useRef(false);
  const link = upiLink(to, amount);
  async function launch() {
    if (!link || guard.current) return;
    guard.current = true;
    setBusy(true);
    notify("");
    try {
      // Opening an external handler never supplies evidence of payment.
      await Linking.openURL(link);
    } catch {
      notify(t.unavailable);
      show(true);
    } finally {
      guard.current = false;
      setBusy(false);
    }
  }
  async function copy() {
    try {
      // Older development clients can still use selectable text without the native module.
      const clipboard: typeof import("expo-clipboard") = require("expo-clipboard");
      notify(await clipboard.setStringAsync(to.upiId) ? t.copied : t.copyFailed);
    } catch {
      notify(t.copyFailed);
    }
  }
  return <View style={s.note}>
    {to.demo && <Text style={s.warning}>{t.demo}</Text>}
    <Text style={s.heading}>{to.payeeName}</Text>
    <Text selectable style={s.strong}>{to.upiId}</Text>
    <Text style={s.body}>{link ? t.verify : t.amount}</Text>
    <Button title={t.open} disabled={busy || !link} onPress={launch} />
    <Button secondary title={qr ? t.hide : t.show} disabled={!link} onPress={() => show(!qr)} />
    {qr && link && amount && <View accessible accessibilityRole="image"
      accessibilityLabel={[t.qr, to.payeeName, to.upiId, rupees(amount)].join(", ")}
      style={{ alignItems: "center", backgroundColor: "white", paddingVertical: 18 }}>
      <QRCode value={link} size={176} quietZone={16} />
      <Text style={s.strong}>{rupees(amount)}</Text>
    </View>}
    <Button secondary title={t.copy} onPress={copy} />
    {!!message && <Text accessibilityLiveRegion="polite" style={s.body}>{message}</Text>}
  </View>;
}
