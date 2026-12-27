# Feature review

- Task, story, owner and peer
- Figma frame and before/after states
- Branch, changed paths and other developer’s integration point
- Endpoint, authorization, idempotency key scope and error example
- Schema change, rollback or forward correction
- Opening cash, principal, journal delta and closing totals if applicable
- Commands run and observed results by test ID
- Device, profile, mocked services and remaining unverified steps
- Next action, owner and unresolved decision

## M1 · Local foundation · feat/M1-local-foundation

Mangesh owns the root Maven build, gateway and infrastructure. Omkar is the O1/O2 reviewer. This supports P01 [Sign in 5:200](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=5-200) and P05 [Pay 3:96](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=3-96). M1 adds local startup to the documentation baseline. No UI or cash postings.

- Java 21, Maven wrapper verify passed four tests. GET /actuator/health returned 200 UP over local HTTPS. A spoofed actor on GET /api/v1/funds returned 401. Internal Fund access returned 404. The test server used HTTP and the Compose gateway used HTTPS.
- O1 review uses contracts/week1.json 1.0.0 directly. All seven operations matched one route each. Keep the /api/v1 prefix, Bruno keys and fixture UUID suffixes 0001 fund, 0002 member, 0003 Admin. Omkar to confirm Financial HTTPS 8083, Notification 8084 and internal health paths. M2 supplies token validation before protected traffic can pass. M3 supplies Active, outsider 404 and unavailable 503 access cases.
- Compose config and PostgreSQL 17 check.sh passed. Eight own-database connections, forty refused connections and schema privilege checks passed. See [local setup](../docs/LOCAL_SETUP.md) for credentials and volume recovery. O2 owns financial_db changesets. Grant financial_runtime SELECT and INSERT only on ledger_entries. No application tables or privileges seeded.
- No upstream services, device, identity provider or financial fixtures ran. T11 and T12 require O3/O4 and M2/M3. Check zero opening cash, pending 70000 paise, independent confirmation and a single 70000 paise posting on retry. No idempotency key applies to gateway health.

## M2 · Identity · feat/M2-identity

Mangesh, peer Omkar (O2/O3). P01 [Sign in 5:200](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=5-200). Local sign-in now returns a signed access token and rotating refresh token through the HTTPS gateway. POST /api/v1/auth/google uses the O1 request and response. Invalid credentials give 401 with code, message and traceId. Session operations have no financial idempotency key or journal effects.

- See [local setup](../docs/LOCAL_SETUP.md) for the three subjects and verification contract. M3 supplies fund 0001 access for users 0002 and 0003, and must return 404 for 0004. Omkar should verify the same subject mapping in O3. Fund remains the role authority.
- Identity Liquibase identity-001 creates users and sessions only in identity_db. Apply corrections in new changesets. Preserve the database and signing material across restarts. Logout revokes refresh, existing access expires in ten minutes.
- Java 21 Maven verify passed four gateway tests. Compose PostgreSQL 17 check.sh passed all eight role checks. Python check_identity.py passed after a cold restart, including invalid credentials, distinct subjects, bearer verification, refresh rotation, replay and logout. The gateway test uses an unmapped protected URL to distinguish authorized 404 from 401.
- Local profile simulates Google verification. Live Google, Android, T19 session switching and T11/T12 financial integration remain unverified. Login rate limiting is pending before external exposure.

## O3 · Payment submission · feat/O3-payment-submit

Omkar owns Financial. Mangesh reviews the Identity principal and dated Fund lookup. P05 [Pay 3:96](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=3-96), UPI 3:130, Reference 3:153 and Submitted 3:173. Android implementation belongs to O5.

- POST /api/v1/funds/{fundId}/payments preserves the O1 Submit contract. Use one UUID Idempotency-Key per intent. A lost response has unknown commit status. Retry the same fields, actor and key. The effective roster is checked on paidOn before locking the fund. A different actor, route or payload under the same fund and key returns 409 KEY_CONFLICT after authorization. A reused active UPI reference under a new key returns 409 REFERENCE_CONFLICT.
- Under services/financial-service, change o3-01 adds payments and scoped unique indexes. Use the existing seed-local.ps1 for the local demo. The upgrade applied one changeset after O2 and retained one 70000 paise due. Use a forward migration for corrections. Keep stored operation results for retries.
- Run `./mvnw.cmd -f services/financial-service/pom.xml verify` from root with Java 21 and Docker. T11 uses HTTP, disposable PostgreSQL 17, M1 roles, Liquibase and the O1 fixtures. Simultaneous and subsequent submissions returned 201 with the same ID. Changing 70000 to 70001 returned 409. One SUBMITTED row and one operation remained. Cash, principal, reserves, advance, gross settlement, residual and journal delta stayed zero. Dues stayed 70000. The actual payment date is 2026-12-10. No confirmation date exists yet.
- Test-only signed JWTs use M2 subjects, RS256, issuer apna-identity and audience apna-api. M3 uses loopback HTTP fixtures. Checks cover 401, outsider 404, unavailable 503 and invalid inputs 422. The existing gateway suite passed separately. No gateway-to-Financial success, live delegation or device test is claimed.
- For integration, set SIGNING_CERTIFICATE to the file URI of the M2 public signing certificate. M3 must agree service delegation and provide FUND_URL and a private FUND_SERVICE_TOKEN. Configure TLS before connecting the gateway. Financial uses port 8083 on loopback, POSTGRES_PORT and FINANCIAL_RUNTIME_PASSWORD. O4 owns independent review, posting and T12.

## M3 · Mangesh / Omkar · P01 [My funds 5:131](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=5-131)

Added the read-only Fund service, local Live roster, owner-only Liquibase migration and gateway trust configuration. GET /api/v1/funds uses the signed subject. Internal access requires the Financial bearer and X-Actor-Token matching actorId. O3 can use the setup in docs/LOCAL_SETUP.md. Use a new Fund changeset for corrections. No financial effects or idempotency keys.

Maven verify and python -B infrastructure/check_fund.py passed on Java 21 and PostgreSQL 17. Both roles matched O1, the outsider saw an empty list and 404, foreign funds returned 404 and mismatched delegation returned 401. Local Google fixtures only. Outage injection and T11/T12 await Financial integration.

## O4 · Confirm and read · feat/O4-confirm-ledger

Omkar owns Financial. Mangesh reviews M3 delegation and fund isolation. P05 [Payments 4:186](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=4-186) and [Verify payment 5:328](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=5-328), P06 [Ledger 4:431](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=4-431), P04 Home 3:15.

- Financial implements the existing dashboard, payments and ledger GETs and POST /api/v1/funds/{fundId}/payments/{paymentId}/confirm. It verifies the user JWT and delegates that subject to M3 before acquiring the account lock. The fixed roster permits the independent Admin to confirm a member payment. Only the Vice Admin may review an Admin payment.
- Keep one UUID Idempotency-Key for the same fund, actor, route and target after an unknown result. A matching retry returns the original 200. Different payment under the same key returns 409 KEY_CONFLICT. A second decision under another key returns 409 ALREADY_DECIDED. Foreign access returns 404.
- Changesets o4-01 and o4-02 add decision audit, allocations, posting uniqueness and payer role. Apply forward corrections. See [Financial setup](../services/financial-service/README.md) for commands and the local Compose overlay. No shared Compose edits.

| T12 state in paise | Cash | Principal | Due | Reserved | Advance | Gross settlement | Residual | Journal rows |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Submitted | 0 | 0 | 70000 | 0 | 0 | 0 | 0 | 0 |
| Confirmed | 70000 | 0 | 0 | 0 | 0 | 0 | 0 | 1 |
| Replayed | 70000 | 0 | 0 | 0 | 0 | 0 | 0 | 1 |

- Financial Maven verify passed seven tests on PostgreSQL 17. T11 and T12 include concurrent retries, two competing keys, self-review refusal, reference masking and a one-paisa mismatch that rolled back the decision, allocation, charge update, journal and operation. A 10 December payment confirmed on 11 December kept 10 December as its effective date.
- All seven public Bruno requests passed through the local HTTPS gateway with M2 Identity, M3 Fund and Financial. Two sessions returned the same contribution, including after a Financial restart. The replayed payment ID was f4b0d7da-9532-4b49-a98c-3c8067c5b878. No live Google account, real transfer or Android device was used. O5 owns the screens. The integration tests retain doubles for controlled refusal and outage cases.

## M4: Add Expo Android sign-in, secure sessions and My Funds

Mangesh / Omkar · P01 [Sign in 5:200](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=5-200) to [My Funds 5:131](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=5-131). Expo 54 debug client uses local Identity fixtures, Android SecureStore for refresh, and GET /funds through the HTTPS gateway. No schema, journal or operation key changes.

Android 34 x86_64 emulator showed Demo Fund as Member, then returned to sign-in after logout. npm run typecheck, two session tests and Gradle assembleDebug passed. T19 partial coverage includes offline sign-out and discarding a late login. Cold startup produced a 504 and intermittent Android system ANR dialogs on the 8 GB host. The successful flow used warm services. Retry now repeats the failed login, verified by type check only. Live Google and payment screens await later integration. See apps/mobile/README.md.

## M5: Bind Home and the mobile client to the selected fund

Mangesh / Omkar · P01 [My Funds 5:131](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=5-131) to P04 [Home 3:15](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=3-15). Switch fund and Android Back close the current client and reload memberships. FundScreenProps passes fundId, role and the authenticated client to the shell Home. O5 screen replacement is pending. Financial writes keep caller-supplied intent keys. No migrations or journal changes.

TypeScript, five mobile tests including T19 late-response isolation and four gateway tests passed. After extending GET timeouts, a cold restart of gateway and Financial passed the Node client check against local HTTPS. Member and Admin saw zero cash and total, with dues of 70000 and 0 paise respectively. Outsider saw no funds. The two-fund switch used synthetic responses because O1 seeds one fund. M5 emulator navigation and live Google remain unverified.

## M6: Gate pending review and verify independent payment decisions

Mangesh / Omkar · P05 and P06 [Approvals 5:296](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=5-296). The shell exposes pending payments to Admin and Vice Admin and refreshes on return. Financial makes the per-payment authorization decision. The O5/O6 feature screens are pending, so the live check exercises the authenticated TypeScript client from Node.

On an isolated local O4 Compose stack with O1 seed data, set NODE_EXTRA_CA_CERTS to the gateway PEM and run node --experimental-strip-types scripts/check-review.mjs from apps/mobile. It leaves one synthetic pending payment. T11 passed through HTTPS. An identical retry returned the same result, a changed amount returned 409, member self-confirmation returned 403, and Admin loaded the pending reference. Opening and closing cash and journal delta were zero, member dues 70000 paise. TypeScript and five mobile tests passed. Local Google fixtures. No migration. T12 confirmation follows in M7.

## M7: Verify two-session confirmation and document Android demo steps

Mangesh / Omkar · P05 [Submitted 3:173](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=3-173), P06 [Ledger 4:431](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=4-431). Follow docs/LOCAL_SETUP.md M7 with the O1 synthetic seed and local identities. Node runs two separate mobile client sessions. Bruno performed review and confirmation as allowed by the week-one fallback. Two simultaneous Android devices and O5/O6 screen integration remain unverified.

T11 and T12 passed against local HTTPS and PostgreSQL 17. Four Bruno requests passed. Self-confirmation returned 403, conflicting payload 409 and foreign replay 404. Cash rose from zero to 70000 paise, principal stayed zero, dues fell to zero and both sessions saw one contribution. After the four-service restart, cold requests encountered 503 and a timeout. Fund checks then passed and fresh sessions read the same ledger ID 2267e40a-28a1-4eaf-8ae3-d22aa5fe28e9. No schema changes. Preserve the O1 keys for replay.

## O5 · Home, Pay and pending review · feat/O5-home-pay-review

Omkar owns home and payments. Mangesh reviews the selected-fund integration. App.tsx changes one import to replace the placeholder. M5 supplies the client and session boundary. M6 supplies review permissions. P04 [Home 3:15](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=3-15) and P05 Pay, Reference, Submitted, Payments and [Verify payment 5:328](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=5-328) use the week-one dashboard and payments routes. No contract or migration changes.

- Rebuild the Expo development client after installing the new native dependencies. In apps/mobile run `npm.cmd ci`, `npm.cmd run typecheck`, `node --experimental-strip-types --test test/*.mjs src/features/payments/intent.test.mjs`, `npx.cmd jest --preset jest-expo --runInBand --runTestsByPath src/features/payments/screens.test.tsx` and `npx.cmd expo export --platform android`. TypeScript, eight Node tests, seven screen tests and Android bundle export passed.
- Start on a fresh O1 fixture. Choose Member, Demo Fund, Pay ₹700, Enter payment details. Use synthetic reference 261210000123 and payment date 2026-12-10. POST /funds/{fundId}/payments records one pending item. No money moves. Select Admin in a separate session and open Pending review. Ordinary members see only receipts submitted in the selected session. The server controls reference masking.
- T11 on disposable local M2/M3/O4 via HTTPS used a Node transport and the mobile client. Dropping the successful response and retrying reused the original key. One payment remained, dues 70000 paise, zero cash and no journal change. Outsider returned 404. T19 component tests cover offline and fund change. Draft and key remain in memory across Pay remounts for the selected client. They are discarded on switch, logout or process exit. A 422 permits editing. An unknown result freezes the body and refreshes before replay.
- No Android emulator, live Google or UPI handoff was used. Layout follows the supplied frames with device fonts and a synthetic UPI step. O6 owns confirmation and ledger integration.

## O6 · Confirmation and ledger · feat/O6-confirm-ledger-ui

Omkar owns the screens. Mangesh reviews the selected-fund integration. P04 Home 3:15 opens P06 [Ledger 4:431](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=4-431). P05 [Verify payment 5:328](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=5-328) leads to P06 [Confirmed 7:718](https://www.figma.com/design/W7vAVtwmUEeH2OsNG1w6Zk/Apna-Fund?node-id=7-718). No migration or contract changes.

- Admin or Vice Admin opens Pending review and checks the reference. Financial enforces independent approval on POST /funds/{fundId}/payments/{paymentId}/confirm. Concurrent taps share a request. After an uncertain outcome the client checks GET payments before replaying a pending decision with its original key. Keys live in the selected authenticated fund session only. Refresh reads GET dashboard and ledger.
- T11 and T12 used two React Native test-renderer sessions over local HTTPS with synthetic identities and O1 data. Submit ₹700 as Member, open the empty ledger, confirm as Admin, open View ledger and refresh Member. Member self-confirmation returned 403. Both sessions saw one contribution with the same ID and zero outstanding dues. PostgreSQL showed one payment, one allocation and version 1 after identical replay.
- In apps/mobile run `npm.cmd run typecheck`, `node --experimental-strip-types --test test/*.mjs src/features/payments/*.test.mjs`, `npx.cmd jest --preset jest-expo --runInBand --runTestsByPath src/features/ledger/ledger.test.tsx src/features/payments/screens.test.tsx` and `npx.cmd expo export --platform android`. TypeScript, 11 Node tests, 9 screen tests including T19 offline coverage and Android export passed. The separate HTTPS smoke harness used Node transport and mocked connectivity. No device, live Google or UPI transfer. O7 covers race and Bruno evidence.

Amounts in paise from the O1 contribution scenario. Unaffected balances remain at fixture values.

| State | Cash | Principal | Dues | Reserves | Advance | Gross settlement | Residual | Journal entries |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Pending | 0 | 0 | 70000 | 0 | 0 | 0 | 0 | 0 |
| Confirmed | 70000 | 0 | 0 | 0 | 0 | 0 | 0 | 1 |
| Replay | 70000 | 0 | 0 | 0 | 0 | 0 | 0 | 1 |

## O7 · Confirmation races and restart evidence · test/O7-race-demo

Omkar owns Financial verification. Mangesh reviews gateway and client integration. P05 Verify payment (5:328) → P06 Confirmed (7:718) and Ledger (4:431). Base e68f4c7, Java 21, PostgreSQL 17, local synthetic identities and a fresh O1 volume. Only SubmissionTest.java and this handoff changed. No migration, contract or runtime changes.

### Results

- **T11 passed.** Member POST payments returned 201 twice for the same fund and key with payment ID d0901b2d-2e33-4d55-a0df-ed4fd5b50195. Changing 70000 to 70001 returned 409 KEY_CONFLICT (trace 84af9e3e-0297-49d1-9e3f-e0373c09cdbc). Outsider received 404. Member self-confirmation returned 403 (6a3b70f7-73e8-4bfd-b7e8-f35ae5be29ba). Send an empty confirmation body. A probe with JSON null returned 422 before authorization.
- **T12 passed.** Bruno 4.4.0 ran all seven requests through HTTPS with local Identity, Fund and Financial. Admin POST payments/{id}/confirm replay returned 200 with the original payment. Foreign fund replay returned 404 (78959f8e-a580-449e-9f3c-916d573b7b51). Fresh Member and Admin sessions saw the same contribution 6d6a4a05-24ae-4808-a62f-55c1bcd5afbb before and after restarting all four Java services. The entry kept the payment date 10 Dec 2026. Review occurred 26 Dec IST.
- **Race and rollback passed.** PostgreSQL Testcontainers with fixture Fund access. Hold the account row until two HTTP confirmations are waiting for locks. Same key yields two matching 200 responses. Distinct keys yield 200 and 409 ALREADY_DECIDED. Both outcomes survive retry. Only the winning operation links to the allocation and journal. The separate imbalance test rolls back and allows key reuse after fixture correction.

| PostgreSQL checkpoint | Cash | Dues | Operations | Allocations | Entries | Account version |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Seed | 0 | 70000 | 0 | 0 | 0 | 0 |
| Pending and retry | 0 | 70000 | 1 | 0 | 0 | 0 |
| Confirmed | 70000 | 0 | 2 | 1 | 1 | 1 |
| Replay | 70000 | 0 | 2 | 1 | 1 | 1 |
| Restart and replay | 70000 | 0 | 2 | 1 | 1 | 1 |

Amounts in paise. Principal, reserves, waiting exits and residual stayed zero. No advance or gross settlement in this fixture. Closing cash plus principal equals the single 70000 contribution. Submit operation 74df104e-bde9-4e92-b845-41ba6c430bcc and Confirm operation 27965a58-4db7-4a9c-bc45-c9c531138aaa remained unchanged after replay.

### Reproduction and gaps

Run `./mvnw.cmd -o verify` (4 gateway tests, no Identity or Fund unit tests) and `./mvnw.cmd -o -f services/financial-service/pom.xml verify` (7 tests passed twice). Omit -o without a warm cache. Follow [M7 setup](../docs/LOCAL_SETUP.md#member-and-reviewer) on a fresh project. At pending, run `bru run --env-file <private-file>` from bruno with O1 seed values, baseUrl, local-member as googleIdToken and fresh memberToken and adminToken. Reuse the original confirmKey and payment ID for replay. Restart services with the same database and verify both sessions. On dynamic ports rediscover the gateway with `docker compose port gateway 8080`. The first post-restart probe used the old port and failed to connect.

Mobile typecheck, 11 Node and 9 renderer tests passed including offline controls. Two physical Android sessions, Google and UPI remain unverified. Mangesh and Omkar should repeat on devices before pilot. Linked reversals and combined imbalance/concurrency testing remain outside this contribution demo.

## M7 follow-up - verify the integrated Member and Admin app flow

Mangesh / Omkar, base bbc12ca. P05 Submitted (3:173) and Verify payment (5:328) through P06 Confirmed (7:718) and Ledger (4:431). T11, T12 and T19. Removed the unused interim Home and fixed two garbled messages. The app shell now accepts an isolated session for testing. Production token storage and REST contracts are unchanged.

Follow docs/LOCAL_SETUP.md, Member and reviewer. The opt-in app test passed on two fresh local stacks using separate Member and Admin sessions through HTTPS Gateway, Identity, Fund, Financial and PostgreSQL. Member submitted the O1 fixture and had no confirmation control. Admin refreshed and confirmed. After fund reselection both saw one contribution, ₹700 cash and total, zero dues and an empty queue via --verify. Both signed out. Entry 9fbde8be-599c-485e-ae02-40c745cd9324 survived the four-service restart. The second run returned 8fac001e-3dfe-4224-b4c5-b4fb58dfd465. No request trace IDs were captured.

TypeScript, 11 Node tests, 9 standard Jest tests, the live app test, Fund access probe and Android Hermes bundle export passed. The live test substitutes native storage, network state, HTTPS transport and UUIDs and uses local Google fixtures. No real payments. Two simultaneous Android devices and live Google sign-in remain unverified. One AVD was configured and no physical devices were connected.

## B1-O2 · Financial bootstrap · omkar/b1-o2-financial-bootstrap

Omkar · P02 frames 55, 61–64 and 89. Peer integration with Mangesh on Fund.
See [B1-O1](../contracts/B1-O1.md) and the [HTTP contract](../contracts/financial-bootstrap-v1.json).
Changes stay in Financial, its fixtures and this handoff.

- Set Financial property `financial.bootstrap-token` privately for inbound Fund calls.
  An empty value disables private calls. Use a separate credential from the outbound
  `FUND_SERVICE_TOKEN`. Bruno uses `bootstrapServiceToken` for the inbound credential.
  Bootstrap also requires the raw delegated Admin JWT in `X-Actor-Token`, matching
  actorId. The seal action uses the Admin JWT as bearer. Verification accepts only
  the Fund service credential. Keep both internal paths private.
- Financial checks Active Setup Admin and the IST roster via Fund before locking.
  It stores the real start date and ordered effective months. A period ends when
  the next starts. Only contribution varies in the bootstrap history supplied by B1-O1.
- Use one UUID key per intent. The existing operations constraint reserves a key
  per fund. Changed actor, route, target or canonical JSON returns 409 KEY_CONFLICT.
  Retry an unknown outcome unchanged. Duplicate creation with a fresh key returns
  409 ALREADY_BOOTSTRAPPED. Sealing requires the reviewed cutoff, matching versions,
  balanced totals and the exact set of confirming membership IDs.
- Apply Liquibase `omkar:b1-o2-01` after the payment schema. Correct forward with
  another changeset. Leave existing accounts and posted history intact.

| PostgreSQL test checkpoint | Cash | Principal | Opening net | Opening journal delta |
| --- | ---: | ---: | ---: | ---: |
| New draft or refused seal | 0 | 0 | 0 | 0 |
| Confirmed zero opening | 0 | 0 | 0 | 0 |
| Reviewed nonzero opening | 400000 | 600000 | 1000000 | 1000000 |
| Identical replay | 400000 | 600000 | 1000000 | 0 |

All values in paise. No charges, reserves, advances, settlements or residual changes.
The OPENING entry records the baseline at cutoff. It is excluded from later flows.
No payment date or transfer is involved.

Run `./mvnw.cmd -o -f services/financial-service/pom.xml verify` with a warm cache
and Docker. Twelve tests passed on disposable PostgreSQL 17, including T11/T12
regression, parallel creation, retry, one-paisa imbalance refusal (T20), role checks
and generic foreign-seal 404 (T23). The tests use a signed fixture JWT, an HTTP
Fund double and migration-owner staging of reviewed amounts and confirmations.

**Integration pending.** Current Fund access only serves Live. The proposed Setup
snapshot, initial Admin and offline consent need agreement with Fund. The review
writer must lock the account before changing a draft and invalidate confirmations
on edits. It is outside this slice. Do not enable concurrent roster changes without
the Fund permit protocol. Gateway, device and Fund go-live remain unverified.

## B1-O3 · Opening entry and member confirmation · omkar/b1-o3-opening-balances

Omkar · P02 frames 61–64 and 84–89. Financial provider and
[contract examples](../contracts/financial-bootstrap-v1.json) for Mangesh's Setup client.
Based on #18. The Financial tests now call the entry and confirmation APIs in place
of migration-owner staging.

### Contract under /api/v1/funds/{fundId}

- POST /opening-balances as Setup Admin with the bootstrap batch ID, expected
  batch version and current roster version. Send a complete replacement including
  every effective membership exactly once. Dates run from fund start through cutoff
  for joins. Preserve imported principal, rate in basis points and due date even
  for an overdue loan. Return 200 and the new version with a signed difference.
- GET /opening-balances/{id} with the member's bearer JWT to review only their
  own figures, cutoff, versions and confirmation state. A foreign fund or batch
  gives generic 404. No member selector is accepted for confirmation.
- POST /opening-balances/{id}/confirm with the two reviewed versions. Each active
  member, including the Admin, confirms their own row. No proxy or automatic
  offline consent. A stale version or nonzero difference gives 409. A successful
  edit clears current confirmations and preserves previous receipts and figures.
  Every current membership must confirm again before sealing.
- For both writes, generate one UUID Idempotency-Key per intent. After a timeout
  the outcome is unknown. Retry the same request and key for the original receipt.
  Reusing the key with a changed request returns 409 KEY_CONFLICT. Refresh the
  current review after replay because a receipt can describe an older version.

### Reconciliation and verification

Paise use decimal strings. Net income equals received income less expenses and
must equal signed member shares plus signed undistributed residual. Net assets
include contributions, unused advances and net income once. Unpaid dues add no
assets. Difference equals cash plus outstanding loan principal less net assets.
Invalid components return 422. An imbalanced draft remains editable.

| API checkpoint | Account cash | Principal | Journal delta | Residual |
| --- | ---: | ---: | ---: | ---: |
| Draft with difference -1 | 0 | 0 | 0 | 0 |
| Corrected and confirmed | 0 | 0 | 0 | 0 |
| Sealed | 400000 | 600000 | 1000000 | 0 |
| Retried seal | 400000 | 600000 | 0 | 0 |
| Separate residual case after seal | 400001 | 600000 | 1000001 | 1 |

No new charges, reserves, settlements or payment allocations. The entry stores
historical advances and dues as opening figures. Migration to operational loans
and charges is outside this slice. Apply Liquibase omkar:b1-o3-01 after B1-O2.
Use forward changesets for corrections and retain sealed history.

Run `python contracts/check.py --bru` and
`./mvnw.cmd -o -f services/financial-service/pom.xml verify` with Docker and a warm
Maven cache. Check T12 retries, T20 imbalance and competing writes, T23 member
privacy and cross-fund denial. Bruno uses independent synthetic snapshots.
Financial tests use PostgreSQL 17, signed fixture JWTs and a Fund HTTP double
with a fixed Setup roster. Real Setup access, roster permits, gateway, Android
and activation remain pending. No lifecycle changes in this PR.

## B1-M1: Add Android Google sign-in and private profile

P01 · Sign in (5:200), My Funds (5:131), Profile (5:76). B1-M1 only.

- Connect Android Google sign-in to the existing verified Identity exchange. Keep synthetic sign-in behind local configuration and the development build.
- Persist the display name on sign-in and return the authenticated user's own profile through GET /api/v1/me. My Funds loads memberships separately and clears profile state at sign-out.
- Add the versioned contract, local smoke test, Bruno example and setup notes in apps/mobile/README.md.

Verified with Java 21 and Node 22. Maven verify passed (5 gateway and 2 Identity tests), TypeScript, 11 Node tests, 10 Jest tests and Android bundle export passed. Local HTTPS and Bruno passed on the upgraded PostgreSQL database. Two users remained isolated, repeat sign-in preserved identity, and invalid credentials were rejected. No financial writes. The opt-in M7 payment demo was skipped.

The native account picker and Google claims were simulated in tests. Live Google sign-in needs the public Web client ID and a registered Android signing certificate. A native device build and fresh database installation were not tested for this PR.

## B1-O4 · Opening seal and go-live verification · omkar/b1-o4-opening-seal

Omkar · Financial provider for P02 frames 64 and 89, based on #20. Mangesh owns
Fund activation. See [OpenAPI 1.3](../contracts/financial-bootstrap-v1.json)
and [Bruno verification](../contracts/bootstrap-bruno/09-VerifyGoLive.bru).

### Consumer check before activation

1. The Setup Admin calls POST /api/v1/funds/{fundId}/opening-balances/{id}/seal
   with the reviewed batchVersion and rosterVersion. For an unknown commit retry
   the same key and body. A different key after success returns 409 ALREADY_SEALED.
2. Fund uses its private Financial bearer to read
   `GET /internal/v1/funds/{fundId}/opening-seals/{sealId}?openingBatchId={id}&batchVersion={version}&rosterVersion={roster}`.
   Supply all three expected values from the pending Setup transition. The original
   query-free lookup still reads the receipt but cannot compare caller expectations.
3. Require 200 and the matching receipt. Do not cache it. A missing or foreign seal
   gives generic 404. A mismatch gives 409 STALE_VERSION. Partial or duplicate
   parameters give 422. Keep Setup on errors, timeouts or failed reconciliation.
   Fund must still check that its pending transition and roster have not changed
   when applying Live. Financial never switches lifecycle or calls Fund under lock.

Financial rebuilds the reviewed amounts from the stored revision and member
figures before sealing. Verification uses one read-only PostgreSQL snapshot to
check confirmations, the batch, opening net, original operation and opening journal.
A zero opening has a seal and no journal entry. Later transactions can change cash
without changing the opening receipt. Ordinary Financial access needs Fund Live
and a matching local seal whenever a bootstrap batch exists. Pre-bootstrap Live
accounts without a batch retain their original behavior.

### Evidence in whole paise

| Scenario | Cash | Principal | Total | Opening rows |
| --- | ---: | ---: | ---: | ---: |
| Failed journal write, transaction rolled back | 0 | 0 | 0 | 0 |
| Successful retry or concurrent seal | 400000 | 600000 | 1000000 | 1 |
| Repeated verification | 400000 | 600000 | 1000000 | 1 |
| Live fixture after independent 70000 payment confirmation | 470000 | 600000 | 1070000 | 1 |

The seal creates no charges, reserves, advances or settlement. The payment in
the no-charge fixture is an unused advance. The original opening remains 1000000.
T12 covers replay and foreign scope, T20 covers competing seals, one-paisa drift
and rollback, and T23 covers privacy regression. No schema changes.

Run `./mvnw.cmd -o -f services/financial-service/pom.xml verify` with Docker and a
warm cache, then `python contracts/check.py --bru`. PostgreSQL 17 and Financial
HTTP are real in the service tests. Fund Setup and Live are HTTP fixtures. Bruno
uses loopback doubles. Real Fund activation, roster permits, gateway and Android
remain outside this provider check.

## B1-M2: Create a fund in Setup with historical contribution rules

P02 Create fund (7:278), Manage fund (5:230) and P01 My Funds (5:131). T12 retry and isolation pattern, T19 connectivity and fund switching.

- Create, review and reopen a Setup fund. Preserve the real start date, contribution periods and seven initial rule fields in the authenticated creation request. Display rupees and percentages, submit integer paise strings and basis points.
- POST /api/v1/funds atomically reserves the actor-scoped request key and creates the Setup fund and its Admin membership. GET /api/v1/funds?includeSetup=true includes owned drafts. The default Live list and internal Live access remain unchanged.
- Financial retains ownership of balances and effective rules. No bootstrap, payments or activation in this task.

Maven verify (9 tests), TypeScript, 11 Node tests, 13 Jest tests across the standard and targeted runs, Android bundle export, Bruno and local HTTPS checks passed. On upgraded PostgreSQL, two concurrent saves returned the same ID. A changed payload returned 409, invalid history returned 422, and neither the outsider nor the Live list exposed the draft. One synthetic Setup fund was created. See apps/mobile/README.md and contracts/setup-v1.md to repeat.

The app tests simulate native connectivity and transport. Device walkthrough, fresh database installation and the opt-in M7 payment demo were not run. Retry keys last for the current form. Check My Funds after an app restart.

## B1-O5 · Financial integration and two-fund isolation · omkar/b1-o5-two-fund-isolation

Omkar · P01 frame 28, P02 frames 61–64 and 89, P05 frames 2–5, 11 and 33.
Based on #21. All code changes are in Financial tests. Both groups share one
Financial service and one PostgreSQL 17 financial_db. Actor 0003 is Admin of A
and Member of B, with different membership IDs. Actor 0002 belongs only to A.
Actor 0004 is Admin only in B. The roster versions are 1 and 7.
Financial imports A's rules from the bootstrap contract and B's from the
B1-M2 creation example. Both histories and their distinct start dates are checked.

### Reproduce from the root

Use JDK 21, Docker and the [O1 prerequisites](../contracts/O1.md). Omit -o
on a cold Maven cache. The default Financial suite uses a Fund HTTP double.

```powershell
./mvnw.cmd -o -f services/financial-service/pom.xml verify
python contracts/check.py --bru
```

To exercise the real Live access provider, package the unchanged Fund service
first. Run the following on the same checkout. Omit the test filter to run the
whole suite. Only the two-fund scenarios use the extra provider.

```powershell
./mvnw.cmd -o -pl services/fund-service package
./mvnw.cmd -o -f services/financial-service/pom.xml "-Db1.liveFund=true" "-Dtest=SubmissionTest#twoFund*" test
```

The optional mode starts the Fund JAR in eclipse-temurin:21-jre on a disposable
Testcontainers network. The test router forwards Live access over HTTPS with the
original service and actor headers. Fund reads its own fund_db. Setup snapshots,
activation and the injected outage remain fixtures. The harness generates private
test keys, seeds synthetic Live rosters and inserts December charges in Financial
because the monthly job is outside B1. No shared Compose volumes are used.

### Evidence

| Checkpoint in paise | A cash | A principal | A dues | B cash | B principal | B dues |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Live and both submissions pending | 400000 | 600000 | 70000 | 250000 | 0 | 50000 |
| A confirmed, B pending | 470000 | 600000 | 0 | 250000 | 0 | 50000 |
| Both confirmed and replayed | 470000 | 600000 | 0 | 300000 | 0 | 0 |

- P02 and T12. A can go Live while B still has no confirmations or journal.
  Foreign reviews, decisions and seals return generic 404 responses. A simulated
  B outage returns 503 while A remains readable.
- T11 and T12. Both funds reuse intent keys and the synthetic UPI reference.
  Each has a separate payment, one contribution allocation, two ledger rows
  including opening, and seven operations. Replays preserve IDs and totals.
  Reserves, waiting exits and residual remain zero. No new advance or settlement.
- T20. The test waits until PostgreSQL reports A blocked on a row lock. B commits
  before that lock is released. A then rejects a one-paisa imbalance, rolls back
  and accepts the original key after fixture correction. B stays reconciled.
- T23. The same viewer sees the full reference as A's assigned reviewer and a
  masked reference as B's ordinary member. B refuses their confirmation with 403.

Real Setup delegation, invitation redemption, lifecycle activation, gateway and
Android switching are separate integration points for Mangesh. No device or
external payment is involved in these checks.

## B1-O6 · Financial Setup and go-live integration · omkar/b1-o6-setup-go-live

Omkar · P02 frames 55, 61–64, 84 and 89. Based on #23. See the
[Financial 1.4 contract](../contracts/financial-bootstrap-v1.json),
[import request](../contracts/bootstrap-bruno/11-BootstrapSavedSetup.bru)
and [status example](../contracts/bootstrap-bruno/12-OpeningStatus.bru).

### Handoff to Fund and the Setup client

1. After Fund commits Setup, call POST /internal/v1/funds/{fundId}/bootstrap
   privately with the Fund service bearer, raw Admin JWT in X-Actor-Token, one
   UUID Idempotency-Key and the verified actorId and rosterVersion. Do not hold
   a database lock across this call. Financial checks the delegated subject
   and fresh Active Setup Admin access before any import.
2. With just these two fields, Financial reads GET /api/v1/funds?includeSetup=true
   from Fund using the Admin bearer alone. It selects the exact owned Setup ID
   and imports startDate, contributionPeriods and rules. The full B1-O1 body is
   still supported. Partial histories, zero monthly contributions and future
   periods are invalid. Retry unknown outcomes with the original key. Matching
   effective input replays the same account, while changed input gives 409.
3. The Setup Admin can reopen GET /api/v1/funds/{fundId}/opening-balances
   without a saved batch ID. DRAFT needs entry. UNBALANCED reports the signed
   difference. CONFIRMATIONS_PENDING shows aggregate counts. READY_TO_SEAL
   requires a fresh POST seal decision. STALE_ROSTER withholds the seal.
   Refresh the roster before editing an unsealed draft. Stop on a stale sealed
   roster pending reconciliation. SEALED returns the verified sealId. This
   read is uncached and exposes no member figures. Members retain the B1-O3
   individual review and confirmation paths.
4. Fund must independently verify the seal against the expected batch and roster
   using the B1-O4 private GET before changing lifecycle. Neither a sealed status
   nor a client assertion grants Live access. After Live, Setup reads return 404
   and ordinary Financial requests require both Live membership and a local seal.

### Integration evidence

Run the B1-O5 prerequisites, then from the repository root run

```powershell
./mvnw.cmd -o -pl services/fund-service package
./mvnw.cmd -o -f services/financial-service/pom.xml "-Db1.liveFund=true" verify
./mvnw.cmd -o -f services/financial-service/pom.xml verify
python contracts/check.py --bru
```

The packaged-provider test uses the unchanged Fund JAR for creation, creation
replay, the saved Setup list and Live access over HTTPS. The Financial HTTP
service and PostgreSQL 17 are real. The test imports the January 15 start,
50000 and 70000 paise periods and all seven rule fields. Explicit confirmation
and sealing produce one 400000 paise opening and four Financial operations.
Bootstrap and recovery retries add no rows. Cash remains 400000 after activation.
Principal, dues, reserves, advances, settlements and residual remain zero.
A separate one-paisa shortfall stays unsealed. T12 replay, T20 reconciliation
and T23 privacy regressions run with the same suite.

**Remaining Fund boundary.** At #23, internal Fund access returns Live only
and Fund has no go-live handler. The test supplies the Setup membership snapshot
and simulates activation only in the disposable Fund database after receipt
verification. The production Financial service never reads or writes fund_db.
Without Setup access from Fund, Financial refuses bootstrap. Mangesh owns those
Fund transitions, gateway routing and the mobile client. No device test or
production activation was performed.

## B1-M3: Invite members with single-use email-bound codes

P03 · Invite (7:195), Invited (7:778), Invitation (5:172), My Funds (5:131). T12 replay and isolation, T19 offline, T23 privacy.

- Admins create codes on Setup or Live funds and share them privately. Android generates a random UUID v4 and a separate retry key. Fund persists hashes of the code and normalized address. Identity signs the verified email digest at login and refresh.
- Acceptance locks the invitation and creates one pending membership. The same actor and key can replay the receipt. A different account cannot redeem the code. Catch-up due members stay outside Live access and effective rosters. No money is posted.
- Defaults are seven days and ten redemption attempts per actor per minute. See contracts/invitations-v1.md and apps/mobile/README.md.

Root Maven verify (11 tests), Financial verify (24 tests), TypeScript, 11 Node tests, 16 Jest tests and Android bundle export passed. Local HTTPS on upgraded PostgreSQL covered concurrent replay, changed input, duplicate membership, role and account denial, visibility and throttling. Both Bruno requests passed. A cold stack initially timed out creating a test fund. The repeated test used a fresh synthetic Setup fund.

The native share sheet and live Google sign-in were not exercised. No physical device, seven-day elapsed-time check, external share or M7 payment demo.

Open regression for review: the optional Financial test with -Db1.liveFund=true ran twice against a disposable PostgreSQL 17 and the updated Fund jar. Three of four tests passed each time. twoFundPaymentKeysReferencesAndAllocationsStayScoped received HTTP 503 on the first a.submit(70000) both times. Root cause unconfirmed. The standard 24-test Financial run preceded the O6 sync at 94f6421. The second live run included O6. Omkar has the reproduction steps.

## B1-M4: Add offline members and link verified accounts in place

P03 · Offline member (7:210), Added (7:790) and Invite (7:195). T12 replay and fund isolation, T19 connectivity and T23 privacy.

Admins can register a member by name without a login, review their status, and issue a verified-email invitation for that specific membership. New records use the Fund business date and start at CATCH_UP_DUE. Linking updates the user ID in place, preserving the membership ID, display name, join date and status. It makes no Financial calls or balance changes. Historical consent, activation and catch-up settlement are separate decisions.

A newer code supersedes the previous one. Role and fund checks protect the list and invitations. Row locks and the existing fund/user uniqueness constraint guard against concurrent redemption and duplicate account claims. See contracts/offline-v1.md and apps/mobile/README.md.

Maven verify, TypeScript, 11 Node tests, 18 standard Jest tests and Android bundle export passed. Local HTTPS on upgraded PostgreSQL covered replay, original ID and date, wrong email and fund, stale code, one-time acceptance, and regular invitations. Bruno verified offline creation replay and ordinary invitation issue and acceptance.

Same-name and duplicate-account checks passed. The second record stayed unlinked after a conflicting account claim. Native device sign-in, imported balances, the opt-in payment demo and the separate Financial suite were not exercised for M4. The live Financial 503 noted in M3 remains a separate follow-up.

## B1-O7 · Financial end-to-end verification and handoff

Omkar · Based on #24 and verified with the Fund changes from #25. Covers P01
My Funds (5:131), P02 Opening balances and review (7:437, 7:506, 7:962), and
P05 payment submission and review. See the B1-O4 and B1-O6 handoffs for the
provider contract and call order.

### Reproduce

From the repository root with JDK 21 and Docker, build the Fund JAR on the same
checkout used by the Financial tests. Omit -o with a cold Maven cache.

```powershell
./mvnw.cmd -o -pl services/fund-service package
./mvnw.cmd -o -f services/financial-service/pom.xml "-Db1.liveFund=true" verify
./mvnw.cmd -o -f services/financial-service/pom.xml verify
python contracts/check.py --bru
```

The packaged-provider suite uses real Financial HTTP, separate databases on
disposable PostgreSQL 17, and the Fund JAR for Setup creation and retrieval
and Live access over HTTPS. The fixture supplies Setup membership and applies
the lifecycle change in the disposable Fund database after seal verification.
The default suite uses a Fund HTTP double. Bruno checks contract examples on
loopback. No physical payment is involved.

### Financial evidence

| Scenario | Result |
| --- | --- |
| P02 Setup import and retry | The Fund creation replay returns the same ID. Financial imports the January 15 start, the 50000 and 70000 paise contribution periods, and all seven rule fields. Compact and expanded retries return the same account. |
| P02 opening review and seal | A one-paisa shortfall blocks sealing. Corrections invalidate old confirmations. The verified opening has one 400000 paise journal row and four Financial operations. The dashboard remains hidden until the fixture marks the fund Live. |
| T11 and T12 two-fund isolation | The same key and synthetic reference can be used in A and B. A ends at 470000 cash, 600000 principal and zero dues. B ends at 300000 cash, zero principal and zero dues. Replays do not add journal rows and foreign resources return 404. |
| T20 rollback and concurrent posting | B commits while A waits for its account lock. A then rolls back on a one-paisa imbalance. The original key succeeds after correction. B remains reconciled. |
| T23 reference privacy | The shared actor can see A's full reference as assigned reviewer. B masks its reference for the same actor and returns 403 on an unauthorized confirmation. |

### Outstanding integration

The actual Fund access endpoint returns 404 for a valid Setup Admin. The
Financial bootstrap test checks that this leaves the account count at zero
before enabling the Setup fixture. Mangesh owns Setup access and Fund's
go-live transition. The first shared check is to create a Setup fund, bootstrap
with its delegated Admin, enter and confirm opening figures, then verify the
seal with the expected batch and current roster before Fund transitions to Live.
Confirm the dashboard and payment flow after that transition.

Invitation redemption, gateway routing and Android switching are outside the
Financial run. T19 device behavior remains unverified. A simulated member access
outage produces 503 for the affected fund while the other remains readable.

### Run record

On base da014dc, the packaged-Fund suite passed 27 of 27 both before and after
adding the Setup denial assertion. The 503 previously reported in B1-M3 on
the first contribution submission did not recur in either run. Its cause
remains unconfirmed. Contract validation passed all three OpenAPI documents,
28 Financial fixture cases and 23 Bruno requests.

The default suite also passed 27 of 27 with the Fund HTTP double.

## B2-O2 · Financial daily jobs

Omkar · P04 Home and Balances (frames 1 and 6) and P14 effective rules.
Based on #28. See the [daily jobs contract](../contracts/B2-O1.md).

POST /internal/v1/funds/{fundId}/daily-jobs/{businessDate} takes a
rosterVersion and a dedicated scheduler bearer configured privately as
financial.jobs-token. The configured token must differ from the bootstrap
bearer. The scheduler sends eligible IST dates in order. An identical retry
returns the stored receipt, and a changed version returns 409. Failed work
leaves the date retryable. No application timer is installed. The scheduler
can use this endpoint when the provider dependency is available.

### Fund handoff

New runs read GET /internal/v1/funds/{fundId}/daily-roster?on=YYYY-MM-DD
with the Financial service bearer and expect fundStatus, firstFinancialDate,
on, rosterVersion and effectiveRoster membership IDs. firstFinancialDate
is the stable first eligible IST date, after opening cutoff when applicable.
An unavailable or malformed snapshot fails before writes. This is the
proposed Fund-side boundary. Use a dated snapshot with no pending or
exited memberships included outside their effective intervals. Fund still
needs to provide it. The Financial test supplies an HTTP double.

### Accounting and limits

| PostgreSQL fixture checkpoint | Cash | Principal | Contribution due | Interest due | Penalty added |
| --- | ---: | ---: | ---: | ---: | ---: |
| Sealed opening | 400000 | 600000 | 0 | 0 | 0 |
| December 1 run and replay | 400000 | 600000 | 140000 | 7500 | 0 |
| December 2 runs after rollback fixture is corrected | 400000 | 600000 | 140000 | 7500 | 10000 |
| Separate advance fixture after December 1 | 1010000 | 0 | 130000 | 0 | 0 |

All figures are paise. Assessment leaves available cash, reserves, exit
amounts and residual unchanged. Conversion of 10000 paise of existing
ledger advance creates paired ADVANCE_USED and CONTRIBUTION entries,
with equal amounts and no cash movement. A later confirmed contribution
still reconciles. T4 and T17 charge through the actual paid date.
Covering submissions defer subsequent dates. Rejection allows a later
run to restore them under the original dates without changing the old
receipt. T22 checks date ordering, replay, concurrent requests and rollback.

Interest uses outstanding principal and rates from sealed opening loans.
Operational loan posting and historically dated principal movements need
the later loan provider. An unexplained principal amount stops the run.
This slice applies recorded advances to contributions. A run that would
apply an advance to higher-priority interest or penalty dues stops before
posting because their receipt shares are unavailable. Imported advance
figures remain opening history. Same-month penalties stop at the configured cap. Cross-month or deferred
cap calculations, invalid short-month deadlines and waiver history are
blocked by the interim policy.
The catch-up quote and activation are separate tasks.

Run `./mvnw.cmd -o -f services/financial-service/pom.xml verify` with Docker and
a warm cache and `python contracts/check.py --bru` for the contract doubles.

## B2-O3 · Financial catch-up quote

Omkar · P03 Catch-up (frame 71), based on #29. The read-only
`GET /api/v1/funds/{fundId}/catch-up?asOf=YYYY-MM-DD` returns one pending
member's quote under the [B2 contract](../contracts/financial-jobs-v1.json).
Supply the Identity bearer and a single date. The date must be within the
recorded joining date and today in India. The response is private and
uncached. It contains the member's own membership ID, totals and effective
rule periods. A foreign, Setup or Active membership returns generic 404.

### Fund handoff

Financial uses the private
`GET /internal/v1/funds/{fundId}/catch-up-access?actorId={actorId}`.
It sends the Financial service bearer and the original Identity JWT in
`X-Actor-Token`. Fund must check both credentials, verify that the
delegated subject owns the linked membership in the named Live fund, and
return the saved joining date. The scope is this caller and fund. An
eligible response contains `fundId`, `actorId`, `membershipId`,
`joinedOn`, `status` with value `CATCH_UP_DUE`, and `fundStatus` with
value `LIVE`. Ineligible and absent memberships yield 404. An outage or
invalid successful response prevents the quote with 503.
The current Fund list exposes pending status alone. The dedicated lookup
and the gateway route are Fund-side integration work.

### Evidence

- T3 returns 150000 paise for January through March at 50000 paise.
- T18 returns 650000 through November and 720000 through December.
  A missing initial month or rule version returns 409 without a partial
  quote. The Financial query uses the persisted start month and rule
  versions through the as-of month from one PostgreSQL snapshot.
- The total and subtotals are exact decimal strings even when they exceed
  the signed 64-bit range. A later posting must check its storage limits.
- T23 checks generic denial, upstream outage, subject mismatch and
  privacy on reads. The integration test compares the exact response
  shape and verifies that cash, the opening journal and operation
  counts remain the same. Charges and payments stay empty.

Run `./mvnw.cmd -o -f services/financial-service/pom.xml verify` with Docker
and a warm cache. Financial HTTP and PostgreSQL 17 are real. The tests use
signed fixture JWTs and a Fund HTTP double for delegated access.
Run `python contracts/check.py --bru` for loopback contract examples.
After the provider and gateway are available, fetch a November quote
for a real synthetic pending member, repeat in December, then switch
funds and check that the foreign quote returns 404. Payment, receipt
approval and activation are separate tasks.

## B1-M5: Prepare opening balances for saved Setup funds

P02 · My Funds 5:131, Create fund 7:278, Opening balances 7:437.

The creator Admin can prepare a draft and reopen Setup to see current progress. Fund persists one operation key and roster version per fund before calling Financial over private TLS. Financial owns the account, batch and balances. The gateway exposes only preparation and progress for this flow. A roster mismatch blocks replay. Entry, seal and activation remain with M6.

For existing local checkouts rerun services/financial-service/setup-local.ps1 and recreate Fund and Financial with the compose overlay. See contracts/prepare-opening-v1.md for the verification commands.

- T12 and T23 · Gateway and Bruno replay returned the same zero account and batch. Two synthetic funds had separate IDs. Outsider, forged body, missing authentication, private route and Live dashboard checks passed.
- T19 · The mobile test recovered a draft after a simulated lost response. Root Maven verify, contract fixtures, Fund SQL in a clean temporary schema and the existing database upgrade passed.
- Mobile · TypeScript, 11 Node tests, 19 Jest tests and Android export passed. One opt-in test skipped. Physical device and two-session checks remain for M7. Financial was packaged separately and tested through Compose. Its standalone Testcontainers suite was not rerun.

Regression on main 89de3a9 · Setup replay and isolation passed. Both demo accounts retained 70000 paise, zero dues and the single contribution 2267e40a-28a1-4eaf-8ae3-d22aa5fe28e9.

## B2-O4 · Financial advance allocation

Omkar · P04 Home and Balances (frames 1 and 6), based on #30.
The private Financial daily job uses each Active member's confirmed
advance balance available on its IST business date. Pending payments
and later paid dates do not increase the amount available to that run.
The job assesses that day's charges, then applies credit to penalties,
interest and contributions, oldest first within each type. A remaining
balance carries forward. Catch-up has its own membership and payment
flow.

### Accounting

The account lock covers charge updates, allocation rows, paired journal
entries, income shares, the residual and the job receipt. An
ADVANCE_USED outflow is offset by contribution, interest and penalty
receipts. These entries reclassify held cash. A member's applied
interest and penalty are split across the effective roster on the
application date in whole paise. The remainder stays in the fund
residual. The receipt and allocation links preserve which charges were
settled, including penalties restored to an earlier assessment date.

| Mixed dues fixture in paise | Cash | Principal | Dues | Unused advance | Residual |
| --- | ---: | ---: | ---: | ---: | ---: |
| After confirmed advance and assessment, before application | 450000 | 600000 | 177501 | 50000 | 0 |
| After job commit and replay | 450000 | 600000 | 127501 | 0 | 1 |

The 50000 application clears 10001 of penalties, 7500 of interest and
32499 of contributions. The two Active members receive 5000 paise each
in penalty shares and 3750 each in interest shares. One paise remains
undistributed. Opening net 1000000 plus 50000 in settled dues equals
cash plus principal. Reserves and settlements remain zero. The original
payment contributes cash on its actual paid date. Applying it later
moves no cash.

### Verification and scope

Run `./mvnw.cmd -o -f services/financial-service/pom.xml verify` and
`python contracts/check.py --bru`. PostgreSQL 17 and Financial HTTP are
real. The tests supply the dated Fund roster over a local HTTP double.
T7 covers the share and residual calculation, T12 and T22 cover replay,
and T20 covers a forced share insert failure and retry. The fixtures also
verify cross-fund isolation, carry-forward and a future-dated deposit.
The API receipt retains advancesAppliedPaise.

New allocation rows link to a dated receipt. Existing contribution
applications remain readable with a null link under the forward-only
migration. Opening import figures remain historical, and reversal,
refund and direct cash receipt handling have their own policy and
implementation tasks. The live scheduler still needs Fund's dated
roster endpoint.

All 38 Financial tests and 28 Bruno requests passed. A disposable
PostgreSQL 17 upgrade check applied the B2-O4 SQL to the B2-O2 schema
with a legacy application and confirmed the row survived and the receipt
constraint applies to subsequent writes.

After syncing #31, the default and packaged-Fund suites each passed all
38 tests. The older Setup handoff fixture now uses the packaged Fund
service for authorized Setup access. It still injects a stale roster
for its refusal check. B2 daily roster access remains simulated.

## B1-M6: Review opening balances and verify the seal before going live

P02 · Opening balances 7:437, member 7:458, loan 7:486, balance check 7:506 and review 7:962.

The Setup creator can enter rupees and loan rates, preview the difference, review their own saved figures, confirm, seal and then go live. Financial owns revisions, money, confirmations and seals. Fund checks the immutable receipt over private TLS against the fund, batch, roster and versions before conditionally switching to Live. No database locks during REST. No membership transitions or delegated consent.

The current Setup flow has one active creator. Entry stops if the effective roster has multiple members. Correction retains the personal row and requires re-entry of aggregate totals because Financial only returns personal figures. Pending members remain pending.

See contracts/go-live-v1.md and run infrastructure/check-bootstrap.mjs --live --bru with the gateway CA. Applies Fund migration 007. No new service credentials.

Verification against c1686b9 with synthetic data
- T20 imbalance and T12 replay scenarios through Compose and Bruno · One paisa short, missing confirmation, stale batch or roster, wrong seal and outsider access blocked. After correction and replay the dashboard showed 400000 paise cash and 1000000 total with 600000 on loan. Existing demo retained one 70000 paise contribution and zero dues.
- T19 mobile coverage · Offline controls and unknown outcomes checked with mocks. TypeScript, 11 Node tests, 23 Jest tests and Android export passed. One opt-in test skipped.
- Root Maven verify, clean Fund SQL schema, local Liquibase upgrade and contract fixtures passed. Financial was packaged separately and exercised via HTTPS. Its standalone Testcontainers suite was not rerun. Mangesh owns physical device and two-session verification in M7.

## B1-M7: Verify two mobile sessions through fund activation

P01 My Funds 5:131 · P02 Setup and review 7:278, 7:437, 7:962 · P03 frame 51

Added an opt-in two-session walkthrough in apps/mobile/test/b1-demo.test.jsx and reproduction steps in apps/mobile/README.md. The fixture accounts have separate in-memory token stores. The test renders two AppShell instances against local HTTPS Gateway, Identity, Fund, Financial and PostgreSQL. Native network state, UUIDs, SecureStore and emulator transport are substituted. Each run leaves one synthetic fund and linked pending record. Management actions now announce the fund name for screen readers.

- T19 · Offline entry disabled. On remount the signed-out owner stayed out and the invitee restored independently without dashboard access.
- P02 and T20 · Linked the offline record, saved and confirmed the opening, sealed and activated. The dashboard showed ₹4,000 cash and ₹6,000 principal for ₹10,000 total. A one-paisa imbalance and missing confirmation blocked sealing in the gateway test.
- T12 · Bruno preparation, activation and offline record replays passed. The existing contribution remained one entry for ₹700 with zero dues in both sessions.
- TypeScript, 11 Node tests, 24 Jest tests and contract fixtures passed. The legacy fresh-volume contribution test was skipped to preserve the populated database. No backend or schema changes.

Android · assembleDebug x86_64 succeeded. ADB installed the APK on a temporary read-only API 34 emulator. Metro bundled the app and React Native logged main startup. Android system ANRs, a framebuffer error and a null accessibility root prevented visual and touch verification. Metro also warned about manifest assets. Mangesh still needs the native two-device walkthrough on responsive devices. Live Google OAuth and the native secure store remain unverified.

## B2-O5 · Financial cash payments

Omkar · P05 and P06 · Check cash (12), Offline cash (39), Cash (44).
Based on #32. Financial records the actual cash date and the server's
recording time separately. Cash only enters the ledger after independent
acknowledgement. Omkar owns the Financial endpoints. The gateway and
mobile wire the contract in their own slices.

### HTTP handoff

Send the Identity bearer and one UUID Idempotency-Key per intent.
POST /api/v1/funds/{fundId}/payments accepts the existing UPI body
or a cash body with exactly these fields.

```json
{"method":"CASH","purpose":"DUES","amountPaise":"75000","paidOn":"2026-12-10","payerMembershipId":"00000000-0000-0000-0000-000000000012"}
```

An Admin records for a linked member. An Admin or Vice Admin may record
for an active unlinked offline member. The server resolves the payer in
the Fund and records the officer. A successful submission returns 201
with id, status SUBMITTED and amountPaise. A retry with the same key and
payload returns the original receipt. Changed input yields 409.

POST /api/v1/funds/{fundId}/payments/{paymentId}/confirm takes an empty
body. For a linked member, the payer acknowledges. The Vice Admin may
acknowledge an unanswered record after seven full elapsed days from the
server's recording time, independent of paidOn. This is the selected
interpretation of the open day-seven cutoff. An Admin's own recorded
payment needs the Vice Admin. Offline cash needs the other officer
role and an independent actor. Current linked status controls review
if the membership has been linked since recording.

POST /api/v1/funds/{fundId}/payments/{paymentId}/dispute takes a reason of
1–255 characters and an idempotency key. The assigned cash acknowledger
can dispute instead of confirming. The payment remains DISPUTED with
the actor, time and reason, and no ledger posting. A disputed record
cannot be confirmed by the fallback. Resolution is a later decision.
Both decision routes return 200 with the original amount, id and new
status. A different key after a decision returns 409 ALREADY_DECIDED.

GET /api/v1/funds/{fundId}/payments includes method CASH on cash records.
The payer, recorder and officers see payerMembershipId,
recordedByMembershipId and recordedAt, plus disputeReason when present.
Other Active members see the amount, actual paid date and status.
The UPI response retains its existing shape and reference masking.

### Fund boundary

The existing delegated Live access check supplies the recorder's or
reviewer's current role. Financial also calls
GET /internal/v1/funds/{fundId}/cash-payer?actorId={actorId}&membershipId={payerMembershipId}&on={date}
with its service bearer and the original authenticated X-Actor-Token.
Fund must authorize that actor for this member lookup within the same
fund and return fundId, membershipId, on, fundStatus, status, offline
and effectiveRoster. Use a Live fund, an Active membership, and the
dated roster of Active memberships, including eligible offline records.
The offline flag means unlinked on the requested date. The result
contains no contact details. Unknown, unauthorized or foreign records
return generic 404. A timeout, missing required data or unavailable
provider yields 503. Current membership controls the decision and
the paid-date roster determines income shares. The Fund endpoint is
pending and the tests supply an HTTP double.

### Accounting and verification

| Contribution fixture in paise | Cash | Principal | Dues | Unused advance | Reserves | Residual | Settlement |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| After recording | 0 | 0 | 70000 | 0 | 0 | 0 | 0 |
| After independent approval and retry | 75000 | 0 | 0 | 5000 | 0 | 0 | 0 |

Confirmed cash first clears assessed penalties, then interest, then
contributions, oldest first within each type. Income is split in whole
paise over the paid-date roster and posting cash plus principal still
reconciles. The ledger date is paidOn, while confirmedAt records review
time. The tested 7200 paise partial receipt clears 5001 of penalties
and 2199 of interest, with 7196 allocated as income shares and a four
paise residual. The test verifies a later assessment remains unpaid.
Cash for pending catch-up, late corrections and reversals use separate
policies and posting paths.

Run `./mvnw.cmd -o -f services/financial-service/pom.xml verify` and
`python contracts/check.py --bru`. The Financial suite tests PostgreSQL 17
with signed fixture JWTs, T11/T12 replay and concurrent confirmation,
T20 rollback, T23 masking and T25 fallback and dispute. When the Fund
lookup is ready, record a synthetic offline receipt, switch to the
other officer, confirm and compare posted cash and the ledger.

All 42 Financial tests and 28 loopback Bruno requests passed. The
PostgreSQL upgrade check retained a legacy UPI payment and its reference
validation. The cash tests use the dedicated Fund lookup fixture.

## B2-O6 · Financial penalty waivers

Omkar · P04 Waiver and Waived (frames 53 and 81), based on #35.
`POST /api/v1/funds/{fundId}/charges/{chargeId}/waive` uses the Identity
bearer and a UUID Idempotency-Key. The body carries a nonblank reason of
up to 255 characters and can include amountPaise as a positive decimal
string. Omit the amount to waive the full unpaid penalty at the time of
approval. An approval only reduces unpaid assessed penalties. Previously
paid amounts remain in the journal.

A 200 receipt includes the waiver id, chargeId, amountPaise for this
waiver, waivedPaise for the cumulative amount, remainingPaise, status,
reason and waivedOn. Keep the same key after an unknown outcome.
Replay returns the original receipt even after further waivers. A new
request for an already settled or non-penalty charge gives
409 CHARGE_NOT_WAIVABLE. A request above the unpaid balance gives
409 WAIVER_EXCEEDS_DUE with no partial change. Confirmed cash and
contribution or interest assessments have separate decision paths.

`GET /api/v1/funds/{fundId}/charges?month=YYYY-MM` returns the fund's
charges for that cycle in date and ID order. Each charge includes paid,
waived and remaining paise, and its waiver reasons with dates. All Active
members of the named Live fund can read the reasons. Responses are
uncached and omit approver and actor identifiers.

### Roles and Fund handoff

The Admin may waive another Active member's penalty. The Vice Admin may
waive the Admin's penalty. Financial checks the actor, fund and effective
roster through the existing Live access lookup. Foreign or ineligible
resources return generic 404. A self-waiver or an ordinary member's
decision returns 403.

For a Vice Admin decision, Financial also calls
`GET /internal/v1/funds/{fundId}/waiver-member?actorId={actorId}&membershipId={membershipId}&on={date}`.
Fund must validate the Financial bearer and delegated actor JWT in
X-Actor-Token. Return fundId, membershipId, on, role, status, fundStatus
and rosterVersion for the in-fund target. Financial requires an Active
Admin in the Live fund at the same roster version. Unknown targets
return generic 404. Mismatched versions return 409 and unavailable
verification gives 503. This lookup is a proposed Fund boundary and uses
an HTTP double in the Financial suite. Gateway and Android routing
remain separate integration tasks.

### Accounting

| Partial waiver fixture in paise | Cash | Principal | Paid penalty | Waived penalty | Unpaid penalty | Reserves | Advance | Residual | Settlement |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Before approval | 0 | 0 | 1000 | 0 | 4000 | 0 | 0 | 0 | 0 |
| After approving 2000 | 0 | 0 | 1000 | 2000 | 2000 | 0 | 0 | 0 | 0 |
| After waiving the rest | 0 | 0 | 1000 | 4000 | 0 | 0 | 0 | 0 | 0 |

The fixture starts with a partly paid charge to exercise the outstanding
limit. Financial locks the fund account and commits the audit, updated
charge and replay receipt together. The waiver has no receipt allocation,
ledger entry or cash movement. The reconciliation invariant is checked
before commit. Daily jobs include waivers effective on their IST business
date and preserve prior assessments. Gross assessments remain the cap
basis. The approval date comes from the server.

Run the existing Financial Maven verify command with Docker, plus
`python contracts/check.py --bru`. T11/T12 replay patterns, T20 rollback
and concurrent approval, T23 access isolation and T17 paid-date
coverage are exercised. Use the Fund boundary above for the first
cross-service check and compare member-visible reasons after a replay.

All 46 Financial tests passed on disposable PostgreSQL 17, along with
28 Bruno requests across the existing regression collections.

## B2-M1: View fund rule versions and review next-cycle changes

P14 · Rules 7:300, Edit rules 7:343, Penalties 7:395, Scheduled 7:826. B2 starts with the versioned forms in planning/FUTURE_BACKLOG.md.

Adds a Live fund rules screen and authenticated GET and POST gateway routes to Financial. Active members and vice admins can read current and scheduled versions. Admins can review changed fields before scheduling. The client takes the next cycle from the server, preserves paise and basis points, blocks duplicate schedules, and reuses the same intent after uncertain outcomes. Setup shares the validation logic.

**Integration pending** · Omkar owns the Financial provider. Main at be5141d does not yet expose GET or POST /api/v1/funds/{fundId}/rules. The client shows an unavailable state when the route is missing. No sample balances or rule values are substituted in the app. See contracts/B2-M1.md, contracts/rules-v1.json and contracts/rules-bruno for the proposed interface.

- P14 and T19 · Tested read-only roles, offline review, conflicts, retry, invalid inputs, null versus zero caps, year rollover and fund isolation with fixtures.
- R2, T4 and T22 · Pending provider checks for server-side authorization, IST boundary, durable idempotency and unchanged historical charges and loan rates. No Financial tables or service code changed.

Root Maven verify, TypeScript, 12 Node tests, 30 Jest tests and Android export passed. Both Bruno examples passed against a loopback fixture. Two opt-in onboarding and demo tests were skipped. No physical device or end-to-end Financial rules verification.

## B2-O7 · Financial payment reversal

Omkar · P06 Reverse entry and Reversed (frames 48 and 77). Based on #37.
Use `POST /api/v1/funds/{fundId}/ledger/{entryId}/reverse` with the Identity
bearer, a UUID Idempotency-Key and a nonblank reason of up to 255
characters. The entry must be an original confirmed payment receipt
in the named Live fund. One request reverses the entire payment even
when it has several receipt rows. An Admin can post corrections directly
for another member's payment. An Admin payment requires an independent
Vice Admin. This includes a payment whose recorded payer role was Admin
or whose payer is the requesting Admin.

For an Admin payment, the first call returns PENDING. A different
active Vice Admin uses the same original entry ID at
`POST /api/v1/funds/{fundId}/ledger/{entryId}/reverse/confirm` with a separate
UUID Idempotency-Key and an empty body. The payer cannot confirm their
own correction. Both routes return an id, paymentId, amountPaise, status
and effectiveOn. The effective date is null until posting. A matching
retry returns its original receipt, including the PENDING receipt after
a separate confirmation. A changed request under the same key gives
409 KEY_CONFLICT. A second request under any sibling receipt of a posted
payment gives 409 ALREADY_REVERSED. Foreign IDs return generic 404.

The ledger shows a pending marker and the reason on the selected
original while review is pending. After posting, the corrective rows
include reversesId and reason. The original payment and allocation
records retain their dates and amounts. Its status becomes REVERSED.

### Accounting and integration

| Contribution and advance fixture in paise | Cash | Principal | Contribution due | Unused advance | Reserves | Residual | Settlement |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Before reversing a 75000 receipt | 75000 | 0 | 0 | 5000 | 0 | 0 | 0 |
| After reversal and replay | 0 | 0 | 70000 | 0 | 0 | 0 | 0 |

Financial locks the fund account and commits one correction per receipt,
the reopened dues, restored share balances, the cash adjustment and
the replay receipt together. The 70000 contribution and 5000 unused
advance are distinct linked outflows. For income, each original share
receives an equal negative entry and the original undistributed
remainder is removed from residual. Paid date continues to control
the original receipt. The reversal takes effect on the posting day in
IST. Historical penalty checks preserve dates before that correction.
A canceled deposit cannot fund a new application during missed-job
recovery.

Posting requires cash above reserves and waiting exits. If a pooled
advance might have been spent, or a payer or income beneficiary lacks
a current Active membership, Financial stops with
409 REVERSAL_REVIEW_REQUIRED. That is the safe behavior for the open
backdating and spent-advance policies. The eligibility check uses Fund
Live access before the lock. Fund operation permits remain a separate
integration dependency for concurrent role changes.

Run `./mvnw.cmd -o -f services/financial-service/pom.xml verify` and
`python contracts/check.py --bru`. T12 covers replay and fund scoping.
T20 covers competition, reconciliation rollback and retry. Financial
tests use actual PostgreSQL 17 and fixture roles over the Fund HTTP
boundary. Gateway and Android wiring follow the Financial contract
above.

All 51 Financial tests passed on disposable PostgreSQL 17, along with
28 existing Bruno regression requests.

## B2-M2: Show pending members their catch-up contribution history

P03 · My Funds 5:131 and Catch-up 7:684. Implements the Fund and gateway handoff from B2-O3.

Pending members can open their own read-only quote from My Funds. The mobile client requests today's IST date, checks fund and date scope and validates exact paise and continuous monthly coverage before display. The private Fund lookup verifies both the service bearer and delegated Identity subject. Financial owns quote calculation. This change does not collect payment, activate memberships or alter the active roster.

- T3 and T18 · March ₹1,500 and November ₹6,500 checked with fixtures. The real December quote returned ₹3,000 plus ₹4,200 for ₹7,200 and replayed unchanged. The local joining date is December 10, so the live service correctly refused November.
- T19 and T23 · Offline, incomplete history and lost access tested. The real gateway denied outsiders, active members, Setup access and the private route. Direct checks rejected invalid service credentials, missing delegation and subject mismatch.
- Root Maven verify, TypeScript, 12 Node tests, 35 Jest tests including two local app sessions, Android export and three Bruno checks passed. The demo retained its single ₹700 contribution and zero dues. See contracts/B2-M2.md and run infrastructure/check-bootstrap.mjs --live --catch-up --bru.

One fresh-volume payment test was skipped. Native boundaries were simulated for the two-session test. Financial was packaged and exercised through Compose without rerunning its standalone Testcontainers suite. No device or real Google login test.

## B2-M3: Record and independently review cash dues

P05/P06 · Check cash 4:218, Offline cash 5:498 and Cash 7:39. Integrates the B2-O5 cash handoff.

Fund now checks delegated membership, service identity, current authority, dated links and the paid-date roster. The public list limits ordinary members to their own row. The gateway routes cash disputes to Financial and keeps the dated lookup private. No Financial service or schema changes.

The Cash payments screen in Live funds supports recording, review, acknowledgement and disputes separately from UPI. A member can compare their code with the recorder's selection. An unresolved retry retains the original key and request while the selected fund remains mounted. Financial rechecks permissions and posts the receipt.

- T11/T12 · A fresh isolated PostgreSQL 17 and four services verified no self-review, no posting after dispute, rejection of unknown payers and dates before membership, changed-input conflicts and identical confirmation replay. ₹750 left ₹0 cash while pending. Approval produced ₹700 contribution and ₹50 advance on the actual payment date, ₹750 total, ₹0 dues. Replay left both ledger IDs unchanged. Bruno checked visibility before acknowledgement.
- T19/T25 · Mobile tests cover offline decisions, lost responses, officer separation and fallback exactly seven days from recording. Linked payer exercised against real services. Vice Admin and offline officer combinations used fixtures.
- See contracts/B2-M3.md for the separate Compose project and verification steps. Both temporary stacks are stopped with their volumes retained. The original demo retained one ₹700 contribution and zero dues.

Root Maven verify, TypeScript, 13 Node tests, 39 Jest tests and Android export passed. Two opt-in demo tests skipped. No physical device run or standalone Financial Testcontainers rerun. Financial was packaged separately and tested over HTTPS.

## B2-M4: Add monthly charge history and reviewed penalty waivers

Integrates B2-O6 with Fund Home > Monthly charges (P04 frames 53 / 7:240 and 81 / 7:814, R14). Members can review monthly amounts and dated public reasons. Admins can waive another active member's penalty. Vice Admins can waive only the Admin's penalty. Review the exact amount or waive the full remaining balance at approval.

The gateway publishes GET charges and POST waive. The private Fund lookup verifies both service and actor credentials and reads the target role and roster version together. Financial owns authorization at commit, idempotency and money. No changes to Financial or production schemas.

Verification (T4, T12, T19, T20, T23)
- Root Maven verify and Financial packaging. TypeScript, 14 Node tests and 42 Jest tests passed.
- Isolated PostgreSQL and four services with synthetic local identities. Checked self/role denials, invalid reason, non-penalty, excessive amount, partial and full approval, changed payload, retry after settlement, member history via Bruno, unchanged ledger and zero cash. Repeated the API checks successfully. See contracts/B2-M4.md.
- Default demo verified separately with one 70000-paise contribution and zero dues.

Android export passed. The focused waiver suite passed after allowing 15 seconds for the render/reopen test. Two opt-in demo suites, physical-device checks and the standalone Financial test suite were not run. An uncertain approval keeps its original key in memory for this fund session. After leaving the fund or restarting, check history before submitting again.

## B2-O8 · Financial end-to-end verification and handoff

Omkar · Based on #38 and verified with the B2-M2 catch-up provider from #39. Covers P04 Home, Balances and
Waiver (frames 1, 6, 53 and 81), P03 Catch-up (71), P06 cash and reversal
(12, 39, 44, 48 and 77), P05 payment review and P14 effective rules.

### Reproduce

From the repository root with JDK 21, Docker and the Bruno prerequisites
in [the local runbook](../docs/LOCAL_SETUP.md):

```powershell
./mvnw.cmd -o -pl services/fund-service package
./mvnw.cmd -o -f services/financial-service/pom.xml verify
./mvnw.cmd -o -f services/financial-service/pom.xml "-Db1.liveFund=true" verify
python contracts/check.py --bru
```

Omit `-o` when the Maven cache needs dependencies. Financial runs over HTTP
against disposable PostgreSQL 17 with the IST test clock. The packaged
Fund profile runs the B1 Setup and Live access paths and the B2 catch-up
lookup over HTTPS. The catch-up membership is seeded in the disposable
Fund database. Daily jobs, cash payer lookup and waiver eligibility use
Fund HTTP fixtures. Bruno validates fixed HTTP exchanges on loopback.

### Financial evidence

| Scenario | Result and evidence |
| --- | --- |
| T3 and T18 · Catch-up | Pass. The real and fixture Fund providers both authorize the pending member's March quote for 150000 paise. November is 650000 and December is 720000 across two effective rates. Quote replay leaves charges, payments and the opening journal unchanged. Gaps and foreign requests are covered separately. |
| T4 and T17 · Paid date and deferred penalties | Pass at the Financial boundary. The tests keep the paid day's fee, defer a later date while covered, and fill that date once after a seeded rejection. Cash allocation excludes a charge after the actual paid date. The exact 81000 paise T4 example is verified by the Bruno fixture. |
| T11 and T12 · Review, replay and fund scope | Pass. Pending leaves cash and journal unchanged. Confirmation preserves the payment ID and adds three receipts once. The officer who recorded cash cannot acknowledge it. Foreign confirmation, waiver and reversal return 404 and the other fund's dashboard and ledger stay unchanged. |
| T22 · Jobs and advance allocation | Pass. Identical dated calls replay their original run IDs. Skipped dates, stale rosters and reconciliation failure cannot post. Advance conversion pays dues in priority order without new cash, carries unused amounts forward and rolls back on share failure. |
| T25 · Cash fallback | Pass. Vice Admin is refused one second before seven elapsed days and can post an undisputed payment at seven days. A dispute blocks fallback and leaves cash unchanged. |
| T20 · Waiver and reversal | Pass. Waiver, advance and reversal regressions verify rollback and safe retry. An Admin payment needs independent Vice Admin approval. A potentially spent advance stops for review. The new lifecycle checks one linked correction per receipt and equal negative income shares. |

The integrated test `SubmissionTest#financialLifecycleReconcilesDailyDuesWaiverCashAndReversal`
uses one sealed fund and a second readable fund for foreign-ID checks.
All amounts below are paise. Journal counts are relative to the state
after the waiver. The payer's 70000 contribution and 10000 in penalties
come from actual daily-job calls.

| Phase | Cash | Payer due | Receipt and correction rows added |
| --- | ---: | ---: | ---: |
| After daily assessments | 1000000 | 80000 | 0 |
| After the 2000 waiver and replay | 1000000 | 78000 | 0 |
| Cash submitted and replayed | 1000000 | 78000 | 0 |
| Cash confirmed and replayed | 1083000 | 0 | 3 |
| Reversed and replayed | 1000000 | 78000 | 6 |

Confirmation applies 8000 to penalties and 70000 to contribution and
holds 5000 as advance. The two roster members receive 4000 of income
each. Reversal posts linked outflows for those three amounts, mirrors
both income shares and leaves the 2000 waiver in effect.

### Integration handoff

| Gate | Status and next owner |
| --- | --- |
| Scheduled work with a live Fund provider | Blocked. Mangesh owns the dated `daily-roster` provider and calendar integration. Verify that the scheduler emits eligible IST dates in order, skips Setup funds and resumes missed dates with the correct roster. |
| Cash and waiver eligibility with live memberships | The B2-M3 and B2-M4 handoffs record live Fund coverage for the dated cash-payer lookup and waiver-member eligibility. The Financial test suite exercises the same boundaries using fixtures. |
| Gateway and two Android sessions | B2-M2 through B2-M4 record local gateway and simulated app checks for catch-up, cash and waivers. Reversal routing and the physical two-session checks for role changes, offline controls and refreshed balances remain open. |
| Concurrent role changes and historical corrections | Open. Fund operation permits are needed to verify role changes during a posting. Omkar should repeat the Financial checks with permits and with the final rules for spent advances and already settled members. |

### Run record

On base 456c4ba, the default and packaged-Fund suites each passed 52 of
52 tests on PostgreSQL 17. Contract validation passed four OpenAPI
documents, 28 bootstrap fixture cases, 24 jobs and catch-up fixture cases
and 28 Bruno requests.

## B2-M5: Review and reverse whole payments from the ledger

P06 Reverse entry (frame 48, 7:141) and Reversed (frame 77, 7:766). Open Ledger > Payment corrections. Admins review the public reason and whole-payment warning. Admin payments require a separate Vice Admin decision. Members see pending reasons and posted links. Uncertain requests retain the same key across modal navigation for this fund session.

Gateway forwards POST /api/v1/funds/{fundId}/ledger/{entryId}/reverse and /reverse/confirm to B2-O7. Financial owns role checks, accounting, posting date and replay. No Financial code or schema changes.

T12, T19, T20 and T23 evidence
- Isolated PostgreSQL 17 and four real local services with synthetic identities. Reversing a 75000-paise receipt posted linked 70000 and 5000 corrections. A 12000-paise Admin payment remained pending until independent approval. Checked denials, missing entry, invalid input, changed payload, sibling duplicate and replay after confirmation.
- Six final rows, three linked corrections verified with Bruno, cash and total zero, contribution due 70000. Separate read-only default demo check preserved one 70000-paise contribution.
- Root Maven verify, Financial packaging, TypeScript and 15 Node tests passed. See contracts/B2-M5.md for the isolated run.

The current Financial ledger only exposes allocation amounts before submission. The review warns that the whole payment can be higher. Verify the original payment separately. Omkar was asked to supply paymentId and paymentAmountPaise. The app reads those optional fields when available. Until then only the selected original has a pending marker.

Android export passed. All 45 enabled Jest tests passed on a complete rerun after an invitation test timed out. Two opt-in demo suites, physical-device sessions and the standalone Financial test suite were not run. Concurrent Fund role-change permits remain a separate dependency.

## B2-M6: Schedule missed financial days with dated Fund rosters

P04 Home and Balances (frames 1 and 6), P14 effective rules, T22. Integrates the B2-O2 daily jobs API and B2-O8 handoff. Fund provides an authenticated internal daily-roster read and an opt-in IST scheduler. Neither route is published through the gateway. Financial retains all accounting decisions. No mobile changes.

New activation persists the later of the Live date and the day after the verified opening cutoff. The calendar sends up to 31 days per fund per tick. Persist the dispatch version before calling Financial without a database lock. Advance only on a matching receipt and refresh stale uncommitted fingerprints separately from unknown outcomes.

Verification
- Root Maven verify, Financial packaging, fresh PostgreSQL 17 Liquibase migration and SQL upgrade from the prior Fund schema passed.
- Live local services with synthetic data and Bruno. Verified no-store service access, pre-start and future rejection, Setup exclusion, pending, offline and ended membership boundaries.
- Ten consecutive dates through December 10. Simulated a lost checkpoint and verified identical run IDs, two 70000-paise contributions, zero cash and no duplicate charges. An independent stale request resumed December 10 at version 2 without changing the first fund.
- Synthetic rules supplied only in the isolated test database. Production scheduling is off by default. Older undated Live funds need verified dates before scheduling. See contracts/B2-M6.md for credentials, limits and reproduction.

Standalone Financial tests, physical Android sessions and concurrent roster changes were not exercised. Fund operation permits remain separate work.

## B3-M1: Open Android UPI apps with QR and copy fallback

P05 UPI (frame 3, 3:130), T19 and Android device matrix. Fund Home supplies the UPI options on Pay. Use the same amount and recipient for the Android link and local QR. Offer a copyable ID and show QR if no handler opens. No callback submits or confirms a payment.

GET /api/v1/funds/{fundId}/upi-recipient is a read-only, no-store Fund lookup for Active members of Live funds. Require the configured Admin membership to remain effective. Unavailable, unconfigured and stale recipients cannot launch. Only the local Demo Fund has a synthetic recipient. Verified real recipient provisioning and Admin handover remain separate work. No changes to Financial.

- Root Maven verify, PostgreSQL clean migration, prior schema upgrade and read-only privilege checks passed.
- Four local services and Bruno verified member and Admin reads, unauthenticated, outsider and foreign fund denial, ended Admin suppression, no new payments and unchanged balances.
- TypeScript, 16 Node tests, 49 Jest tests and Android export passed. Simulated intent and clipboard, rendered QR and checked identical URI. Two opt-in demo tests skipped. Android app compileDebugKotlin passed with Clipboard linked.
- Rebuild the Android development client for Expo Clipboard. No Android device was attached. Physical QR scanning, provider acceptance and cancel/return remain unverified. No money transferred. See apps/mobile/README.md and contracts/B3-M1.md.
