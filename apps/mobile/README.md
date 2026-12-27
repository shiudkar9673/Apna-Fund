# Apna Fund Android development build

Use JDK 21, Node 22 and the Android SDK. Follow the root local setup through M3 first, including .local/gateway.pem. The debug config plugin copies only that public certificate into Android resources. Rerun prebuild and rebuild when it changes or when native dependencies change. Builds from M4 need a rebuild for Expo Crypto, Expo Network and React Native SVG. See the [two-session demo](../../docs/LOCAL_SETUP.md#member-and-reviewer) for the opt-in local integration test.

From apps/mobile run the following in PowerShell with an Android emulator running.

```powershell
npm.cmd ci
npm.cmd run typecheck
node --experimental-strip-types --test test/*.mjs src/features/payments/*.test.mjs
.\node_modules\.bin\jest.cmd --preset jest-expo --runInBand
npx.cmd expo prebuild --platform android --no-install
adb reverse tcp:8081 tcp:8081
npx.cmd expo run:android --no-bundler
npm.cmd start -- --localhost
```

Open the local Metro URL from the development client. The emulator reaches the HTTPS gateway at 10.0.2.2:8080. Only debug builds expose the Member, Admin and Outsider fixtures. Select Member to see Demo Fund. Sign out, reopen and verify the sign-in screen. Select Outsider to verify the empty state. Sign out while offline clears the local refresh token but cannot revoke it on the server until connectivity is available.

## Fund navigation

Select a fund to open Home. Android Back and Switch fund invalidate the selected client, clear the dashboard and reload authorized memberships. The O1 seed intentionally supplies just one fund. Run the T19 two-fund isolation test with `node --experimental-strip-types --test test/funds.mjs`.

Start Financial with the O4 local Compose overlay described in services/financial-service/README.md before opening Home. Feature screens accept FundScreenProps from src/features/funds/client.ts. Each client is bound to a single authenticated fund. Use dashboard(), payments(), ledger(), submit(body, key) and confirm(paymentId, key). Reuse the original key after an uncertain response. Create another client only by selecting a fund through the shell.

## B1 Google sign-in

Register dev.apna.fund and the Android signing certificate SHA-1 with a personal Google project. Supply its public Web OAuth client ID as GOOGLE_CLIENT_ID in the root .env and EXPO_PUBLIC_GOOGLE_CLIENT_ID in the mobile .env. Set IDENTITY_PROFILE=google in the root .env and recreate Identity. Never put an OAuth secret in the app. Rebuild the Android development client to autolink the Google module and use a Google Play device. Restart Metro after changing environment variables.

Select Continue with Google, choose an account, expand My profile on My Funds, then sign out. Cancelling returns to sign-in. A profile is visible only to its owner. Omit the overrides to use synthetic accounts on a debug build. Keep the app and Identity in the same mode.

For a local fixture smoke test, run the gateway and Identity with the updated jars. From the repository root set NODE_EXTRA_CA_CERTS to the absolute path of .local/gateway.pem and run `node infrastructure/b1.mjs`. Use a private Bruno environment with baseUrl ending in /api/v1 and a fresh memberToken for contracts/b1-bruno.

## B1-M2 · Create fund

From My Funds, choose Create fund. Enter the real start date, initial monthly contribution, any historical changes and the loan and penalty rules. Review the figures, save, and return to My Funds. Select the Setup entry to inspect the saved rules. The local Fund clock uses 2026-12-10 IST. For the sample, start on 2026-01-15 at ₹500 and change to ₹700 in 2026-07. The creator administers Setup. No opening balance, charge or payment is posted.

Run these checks from the repository root with the upgraded local services and the existing local Bruno CLI. The fixture creates one Setup fund under the synthetic Member account. Repeat runs reuse its request key.

```powershell
$env:NODE_EXTRA_CA_CERTS = (Resolve-Path .local/gateway.pem).Path
node infrastructure/check-setup.mjs
node infrastructure/b1.mjs --bru --setup
```

If saving times out, retry in the review screen to preserve the key. If the app closes, check My Funds before entering the details again. The key is held in memory for the current form.

## B1-M3 · Member invitations

Rebuild Identity, Fund and the gateway. Sign in again to obtain a token with the verified email digest. From My Funds, an Admin chooses Invite member under the relevant fund, enters the Google account email and creates a code. Use Share code to open the device share sheet. Only the code is shared. The app does not send mail. Share privately before closing the screen. For a lost response, retry on the same screen to reuse the key.

The recipient signs in with the invited address, selects Accept invitation and pastes the code. After Join fund and Done, the fund shows Catch-up due. This membership is excluded from the effective roster and cannot open the Live dashboard. Payment and activation require later Financial integration. Codes expire after seven days. The server allows ten attempts per user in a one-minute window.

For a local synthetic check, wait for Identity, Fund and the gateway to start. Run from the repository root with the existing private Bruno CLI installation. The test creates a new Setup fund with a pending member. It uses the local Member as creator, the local Admin as recipient and the Outsider for denial checks. The --limit option uses the creator's full redemption allowance. Allow one minute between runs.

```powershell
$env:NODE_EXTRA_CA_CERTS = (Resolve-Path .local/gateway.pem).Path
node infrastructure/check-invitations.mjs --bru --limit
```

Omit --bru to run without the CLI. Keep invitation codes, URLs containing codes and private Bruno files out of logs and screenshots.

## B1-M4 · Offline members

Rebuild Fund and the gateway. From My Funds, choose Offline members under a fund you administer. Add a name without creating a login. Check the short ID and date when people share a name. Choose Link account on the intended record and enter the person's verified Google email. Creating another code invalidates the previous one for that record. The recipient uses Accept invitation in My Funds. Refresh the offline list to see Account linked.

Offline describes the member's lack of a login. The Admin still needs connectivity to save. New members start with catch-up due. Linking does not pay dues or confirm historical opening balances.

From the repository root, run these checks after the local stack is ready. Each creates synthetic Setup data and uses the private Bruno installation described above. Omit --bru to skip the CLI.

```powershell
$env:NODE_EXTRA_CA_CERTS = (Resolve-Path .local/gateway.pem).Path
node infrastructure/check-invitations.mjs --offline --bru
node infrastructure/check-invitations.mjs --bru
```

## B1 two-session verification

Use the local Identity fixture and start the four services with PostgreSQL as described in [local setup](../../docs/LOCAL_SETUP.md). Apply Financial migrations, rerun its local setup and use the compose overlay from [opening preparation](../../contracts/prepare-opening-v1.md). Keep both Google client ID variables unset for fixture testing. From the repository root in a fresh PowerShell session run

```powershell
$env:NODE_EXTRA_CA_CERTS = (Resolve-Path .local/gateway.pem).Path
$env:APNA_B1_DEMO = '1'
Set-Location apps/mobile
.\node_modules\.bin\jest.cmd --preset jest-expo --runInBand test/b1-demo.test.jsx
```

Each run leaves a uniquely named synthetic Live fund with one pending linked membership. Existing demo contributions stay untouched. This test uses both React Native app shells and real HTTPS services. Node supplies the emulator address translation, UUIDs and TLS transport. Connectivity and the two secure stores are simulated. The older APNA_LOCAL_DEMO contribution scenario requires its own fresh fixture and should stay disabled on a populated database.

### Repeat on Android

Use two independent Android emulator sessions, each with the current debug build, the local certificate and its own Metro reverse mapping. Keep codes private. Local fixture names identify accounts, while roles depend on the selected fund.

1. Sign in as Outsider on A and Admin on B. On A create a uniquely named fund starting 2026-01-15 with ₹700 monthly, 1% interest, ₹10,000 loan limit and deadline day 10. Save Setup and return to My Funds. B should have no entry for this name.
2. On A use Offline members for this fund, add Local guest, then link the record to local-admin@example.invalid. On B accept the code. Confirm that A sees Account linked and B sees Catch-up due without a fund button. Check that the screen reader distinguishes the management buttons by fund.
3. On A reopen Setup and prepare the draft. Disconnect A and verify entry is disabled. Reconnect, refresh and enter the same cutoff and join date, ₹4,000 cash, ₹10,000 contributions and a ₹6,000 loan at 1% due 2027-01-15. Leave the other amounts at zero. Preview a one-paisa shortfall first and verify saving is disabled. Correct it and save.
4. Review and confirm the creator's figures. Seal and go live separately. Expect ₹10,000 total, ₹4,000 cash and ₹6,000 on loan. Sign out on A, relaunch both apps and verify only B restores a session. B must still have no access to the new dashboard. Sign out on B.

For negative API and replay cases use [the go-live checks](../../contracts/go-live-v1.md) with --live --bru. No UPI app or actual transfer is needed.

### B3-M1 · UPI handoff

Rebuild the Android development client with the prebuild and run commands above for Expo Clipboard. Use only the synthetic local Demo Fund. The address ends in @invalid. No real bank details are required.

1. Open Pay and enter 700.25. Verify Demo Admin and the test warning. Show the QR, then change the amount and reopen it. Check the new amount and compare the decoded link with contracts/B3-M1.md.
2. Check Copy UPI ID and the selectable address. Disconnect the network and verify the address, QR and launch controls disappear. Reconnect and refresh.
3. On a device without a UPI handler, expect the QR and copy option. With Google Pay, PhonePe and Paytm, record whether each app opens or rejects the synthetic address. Stop before any transfer. Cancel, return and verify the reference field is empty and there is no new payment.
4. Only explicitly submitting a synthetic reference and date should create a pending record. Independent confirmation remains required.
