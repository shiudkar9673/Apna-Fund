import { rupees as money } from "../funds/client";
import React, { useRef, useState } from "react";
import { Text, TextInput, View } from "react-native";
import { en } from "./en";
import { decimal, paise, statusOf, validDay, type Payment, type ScreenProps } from "./session";
import { Button, Page, Row, s, useRead } from "./ui";
import { Details } from "./ReviewScreen";

type Props = ScreenProps & { onBack: () => void; onReview: () => void; upi?: (paise: string | undefined, ready: boolean) => React.ReactNode };

export function PayScreen(props: Props) {
  if (props.session.fundId !== props.fundId) return <Page title={en.denied}>{null}</Page>;
  return <Pay key={props.session.instance} {...props} />;
}

function Pay({ session, online, today, onBack, onReview, upi }: Props) {
  const { data, ready, indicator, refresh } = useRead(session.dashboard, online);
  const pending = session.pending();
  const [details, showDetails] = useState(!!pending);
  const [amount, setAmount] = useState(pending && decimal(pending.amountPaise));
  const [ref, setRef] = useState(pending?.upiRef ?? "");
  const [day, setDay] = useState(pending?.paidOn ?? today);
  const [error, setError] = useState("");
  const [receipt, setReceipt] = useState<Payment>();
  const [busy, setBusy] = useState(false);
  const guard = useRef(false);
  const input = amount ?? (data ? decimal(data.duesPaise) : "");
  const amountPaise = paise(input);
  const locked = busy || !!pending;
  const clear = () => setError("");

  async function submit() {
    if (guard.current || !ready || !amountPaise) return;
    const upiRef = ref.replace(/ /g, "");
    if (!/^\d{12}$/.test(upiRef) || !validDay(day, today)) {
      setError(en.invalidDetails);
      return;
    }
    guard.current = true;
    setBusy(true);
    clear();
    const draft = { amountPaise, upiRef, paidOn: day };
    try {
      const result = await session.submit(draft);
      setReceipt({ ...draft, ...result });
      refresh();
    } catch (failure) {
      const code = statusOf(failure);
      setError(
        code === 422
          ? en.correction
          : code === 409
            ? en.conflict
            : [401, 403, 404].includes(code ?? 0)
              ? en.denied
              : en.unknown,
      );
    } finally {
      setBusy(false);
      guard.current = false;
    }
  }

  if (receipt)
    return (
      <Page title={en.status} back={onBack}>
        <Text style={s.body}>{en.submitted}</Text>
        <Text style={s.amount}>{money(receipt.amountPaise)}</Text>
        <View style={s.note}>
          <Text style={s.link}>{en.waiting}</Text>
          <Text style={s.body}>{en.notice}</Text>
        </View>
        <Details item={receipt} />
        {indicator}
        <View style={s.bottom}>
          <Button title={en.see} onPress={onReview} />
        </View>
      </Page>
    );

  if (!details)
    return (
      <Page title={en.payDues} back={onBack}>
        {data && (
          <>
            <Text style={s.strong}>{en.amount}</Text>
            <TextInput
              accessibilityLabel={en.amount}
              style={s.field}
              keyboardType="decimal-pad"
              value={input}
              onChangeText={(v) => {
                clear();
                setAmount(v);
              }}
              maxLength={20}
            />
            <Text style={s.body}>{en.partial}</Text>
            <Row label={en.contribution} value={money(data.duesPaise)} />
            <Text style={[s.heading, { marginTop: 24 }]}>{en.upi}</Text>
            {upi ? upi(amountPaise, ready) : <View style={s.note}>
              <Text style={s.link}>{en.demo}</Text>
              <Text style={s.body}>{en.simulated}</Text>
            </View>}
            {!!error && (
              <Text accessibilityRole="alert" style={s.warning}>
                {error}
              </Text>
            )}
          </>
        )}
        {indicator}
        <View style={s.bottom}>
          <Button
            title={en.proceed}
            disabled={!ready}
            onPress={() => {
              if (!amountPaise) return setError(en.invalid);
              setAmount(input);
              clear();
              showDetails(true);
            }}
          />
        </View>
      </Page>
    );

  return (
    <Page
      title={en.details}
      back={
        busy
          ? undefined
          : pending
            ? onBack
            : () => {
                clear();
                showDetails(false);
              }
      }
    >
      {data && (
        <>
          <Text style={s.body}>{en.monthly}</Text>
          <Text style={[s.amount, { marginBottom: 24 }]}>{money(amountPaise!)}</Text>
          <Text style={s.strong}>{en.ref}</Text>
          <TextInput
            accessibilityLabel={en.ref}
            style={s.field}
            keyboardType="number-pad"
            editable={!locked}
            autoCorrect={false}
            value={ref}
            onChangeText={(v) => {
              clear();
              setRef(v);
            }}
            maxLength={14}
          />
          <Text style={s.strong}>{en.date}</Text>
          <TextInput
            accessibilityLabel={en.date}
            style={s.field}
            editable={!locked}
            value={day}
            placeholder={en.example}
            onChangeText={(v) => {
              clear();
              setDay(v);
            }}
            maxLength={10}
          />
          <Text style={s.body}>
            {en.hint} {en.example}
          </Text>
          {(error || pending) && !busy && (
            <Text accessibilityRole="alert" style={s.warning}>
              {error || en.unknown}
            </Text>
          )}
        </>
      )}
      {indicator}
      <View style={s.bottom}>
        {error === en.conflict && <Button secondary title={en.see} onPress={onReview} />}
        <Button
          title={busy ? en.sending : pending ? en.retrySubmit : en.submit}
          disabled={!ready || busy || error === en.denied || error === en.conflict}
          onPress={submit}
        />
      </View>
    </Page>
  );
}
