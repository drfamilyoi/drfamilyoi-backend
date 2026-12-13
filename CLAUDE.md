# drfamilyoi-backend

The DrFamilyOi server. Spring Boot 4 / Java 21, on Render. `README.md` has the
endpoints, local run and env vars — read it first. This file is what the README
doesn't say: the state of things around the code, as of 2026-09-28.

## This is the server

The original Node/TypeScript BFF (`drfamilyoi/node-ts-be-server`) is
**deprecated** and its Render service is suspended. This repo is a port of it,
endpoint for endpoint (2026-09-13). Don't port new work back to Node, and don't
trust Node-era docs over this file.

Work on a branch off `dev`, PR back to `dev`. Don't force-push shared branches.

## Package placement convention

Keep the backend's layer folders consistent:

- HTTP controllers belong in `controller/`.
- Application and business services belong in `service/`.
- Spring configuration and `@Bean` definitions belong in `config/`.
- Feature packages such as `report/` hold feature-specific domain ports,
  persistence adapters, and external clients—not controllers, services, or
  configuration classes.
- Tests mirror the production package of the class under test.

Follow this placement for every new feature unless the team explicitly adopts
a different repository-wide architecture.

## Deploy

Render web service, runtime Docker, from the `Dockerfile` at the root. Render
has no native Java runtime, so the README's old "JDK 21 build command" setup
never worked. Free tier: 512 MB, sleeps after ~15 min idle, and the JVM adds a
few seconds on top of Render's cold start.

Secrets live in the Render dashboard only. New deployments use
`SUPABASE_SECRET_KEY=sb_secret_...`; it authorizes the database `service_role`.
The old `SUPABASE_SERVICE_ROLE_KEY` environment variable is accepted only as a
temporary compatibility fallback for deployments still using the legacy key.

## Scheduled jobs (DFOI-234, decision D3)

**Every scheduler lives in Supabase**, not here: `@Scheduled` stops when the
free tier sleeps. A `pg_cron` job calls `net.http_post` on a `/jobs/...`
endpoint with `X-Cron-Secret` and `timeout_milliseconds := 60000`, and the
call itself wakes Render. One pattern for every job, including jobs that only
touch the database: they still go through an endpoint so all jobs log the same
way and can be triggered by hand the same way. Push jobs must, since Firebase
Admin lives here.

| `cron.job` | Schedule (UTC) | Endpoint |
|---|---|---|
| `drfamilyoi-reminders` | `*/10 * * * *` | `POST /jobs/reminders` — also keeps Render awake |
| `payouts-run` | `0 2 * * *` (09:00 VN) | `POST /jobs/payouts/run` (DFOI-309) — `claim_due_payouts()` from the 5th (VN), `PayoutGateway.transfer`, `complete_payout()` / `fail_payout()` (retry next day, 3 failures escalate to the admin), push `PAYOUT_PAID` / `PAYOUT_FAILED` |
| `consultation-expiry` | `*/5 * * * *` | `POST /jobs/consultations/expiry` — expires unanswered requests (15 min) and drains request push retries (DFOI-47/237) |
| `payments-reconcile` | `*/5 * * * *` | `POST /jobs/payments/reconcile` — asks the gateway about every PENDING subscription payment of the last 24 h and settles it; unpaid after 2 h → CANCELLED; consultation payments are closed after 15 min, and it asks again about consultation payments it closed (a late success is refunded `LATE_PAYMENT`). Without it a payment finished after the app left its waiting screen stays PENDING (the IPN never arrived on the sandbox, 13/10) |
| `payments-refunds` | `*/5 * * * *` | `POST /jobs/payments/refunds` (DFOI-308) — `claim_refunds()` leases each queued refund, the sandbox refund runs (`RefundJob.refund`), `complete_refund()` / `fail_refund()` (3 failures → escalated to the admin), then `PaymentNotices` sends the `payment_events` outbox (`PAYMENT_REFUNDED`, `INVOICE_ISSUED`; channel `payments`). Set the cron after migration 082 is live |
| `subscriptions-expiry` | `*/5 * * * *` | `POST /jobs/subscriptions/expiry` — `claim_subscription_expiries()` (073): pushes `SUBSCRIPTION_EXPIRED` once to each user whose plan just dropped (a stacked renewal of the same plan stays silent), and cancels upcoming bookings of anyone no longer covered by Gold (push `BOOKING_CANCELLED` to both sides, data `bookingId` + `role` = `PATIENT`\|`PHARMACIST`). Freezing groups and locking members needs no job — it is derived from dates. The claim is stamped before the pushes, so a crash after it loses that push (the downgrade itself is derived from dates, nothing else is lost) |
| `bookings-expiry` | `*/5 * * * *` | `POST /jobs/bookings/expiry` — expires booking requests nobody answered (DFOI-232) and pushes the patient |
| `missed-doses` | `*/5 * * * *` | `POST /jobs/missed-doses` — calls `claim_missed_dose_alerts(30)` as redefined by migration 069 (2-hour lower bound, active plans only; 039 is the original): doses 30 min to 2 h overdue become MISSED (older ones stay PENDING, never alerted), and each caregiver gets an FCM (channel `missed_doses`, `type=MISSED_DOSE`, `patientId`, `logId`). The claim is atomic, so no repeat alerts; a crash after it loses that push. The job only finds doses after the `reminders` cron has created the PENDING logs. `claimed` counts alert rows (missed log x caregiver with a token), not logs marked MISSED. Create the pg_cron job only after migration 069 (lower bound on `claim_missed_dose_alerts`, so the old PENDING backlog is not flipped/pushed) has run and the app build handling `MISSED_DOSE` on channel `missed_doses` is out (DFOI-44/293) |

Adding a job: endpoint behind `cronAuthorised(secret)` (401 otherwise, fails
closed when `CRON_SECRET` is unset), body wrapped in `JobRun.run("<name>", ...)`,
the work idempotent per window (claim rows in SQL, like `claim_due_reminders`),
then `select cron.schedule('<name>', '<cron>', $$ select net.http_post(...) $$);`
copied from an existing row of `cron.job`. When the host or secret changes,
every row's URL and secret change with it.

Where a run is logged: Render's log, one `[job] <name> start= end= ms= result=`
or `error=` line (`JobRun`); `cron.job_run_details` (did pg_cron fire);
`net._http_response` (status and response body, which has the row counts).
Manual run for a demo: the same POST with the secret, e.g. from the SQL editor
`select net.http_post(...)` copied from `cron.job`, or curl.

## The schema is in the Flutter repo

`github.com/drfamilyoi/drfamilyoi-mobile`, branch **`dev`**: `migrations/`
plus `database/schema.sql`. Its `CLAUDE.md` is the most current account of
which migrations ran. There is no schema here and there should not be one.

Ran on the live project (as of 2026-10-05): 001–004, 006–013, 015–020,
024–027, 032–035, 041. Not run: 005 (draft policies, unreviewed), 014 (on
purpose, see below), 021 (Zalo ZNS tokens), 023 (monthly active users), 030,
031 (vitals columns).

What changed after this code was written (13/09), and what it means here:

- **013 rebuilt the pharmacist schema.** `pharmacist_applications` was dropped
  and recreated with new columns (`certificate_name`, `licence_number`,
  `certificate_path`, `portrait_path`, …), plus `pharmacist_profiles`,
  `pharmacist_credentials`, `payout_accounts`, `availability_periods`,
  `account_requests`, and a private `pharmacist-docs` bucket.
  The old `POST /pharmacist/apply` (pre-013 columns) is gone; its
  replacement is `POST /api/v1/pharmacist-applications` (DFOI-170), next to
  `GET /api/v1/auth/pharmacist/session` (DFOI-169). Both act as the caller,
  so the 013 policies still apply underneath. The app's wizard still inserts
  directly until DFOI-197 switches it over. Design:
  `docs/superpowers/specs/2026-10-01-pharmacist-session-application-design.md`.
- **DFOI-336 pre-check (migration 118).** `ApplicationPrecheck` (pure rules) +
  `ApplicationPrecheckService` (Storage, Gemini, save). `POST /jobs/application-prechecks`
  (X-Cron-Secret, cron every minute from 118) and `POST /admin/pharmacist-applications/{id}/precheck`
  (Admin re-run, PENDING and not already running, 409 otherwise; returns only a saved result).
  `review` takes `acknowledged: true` for NEEDS_REVIEW; the DB gate answers
  `conflict: precheck not passed` → 409. Ambiguity (Gemini down, empty reply, misread) is
  NEEDS_REVIEW, never FAILED: FAILED cannot be approved. Needs 118 before deploy (the list
  selects `precheck_*`).
- **013 also auto-approves every application on insert** (a dev-only trigger
  that grants PHARMACIST to the applicant). 014 removes it; it stays until the
  team wants to test the real review flow. Never ship to production with it.
- **017** rebuilt `review_pharmacist_application(p_application, p_admin,
  p_approve, p_notes)` — same signature, so `/review` still works — and added
  `review_payout_change` and `verify_credential`. All three check that
  `p_admin` is an ADMIN and are callable only by `service_role`. **Don't
  rename the params**; `PharmacistService` passes them by name.
- **018** column-grants `pharmacist_profiles`: a pharmacist can update only 7
  columns of their own row (not `suspended`, not `licence_number`).
- **019** stores payout details raw: `payout_accounts.bank_bin` (6-digit NAPAS
  BIN); `payment_qr_path` is nullable. The QR is rebuilt from the fields.
- **020** hides `pharmacist_profiles.suspension_reason` with a column-level
  SELECT grant, so **`select=*` on `pharmacist_profiles` is denied** under a
  user token. List the columns. The owner reads the reason through
  `my_suspension_reason()`.

## Before debugging anything that returns nothing

RLS on + zero policies = every read is `[]` with no error. Most feature tables
(`medication_*`, `consultation_sessions`, `family_relationships`, …) are still
like that; the 6 pharmacist tables from 013 and `users`, `health_profiles`,
`chat_messages` have policies. Check first:

```sql
select policyname, cmd from pg_policies where tablename = '<table>';
```

Zero rows means the fix is a policy (a new migration in the Flutter repo), not
a switch to `asAdmin()`.

## The assistant (`/ai/chat`)

Two halves of a harness around Gemini, in `ai/`. `AgentLoop` controls the
model: at most 3 calls, `mode ANY` so it can only call functions, the first
call may only run `find_drugs`, the middle one may also run `find_foods`, and
the last may only `answer`. `Verifier` does not trust the model: citations,
unverified names, the allergy / interaction net and the final risk come from
what was actually looked up. `ScheduleVerifier` keeps a reminder draft only in
a shape S19 accepts, and only for a plan the user has; `FoodCitations` appends
a food's `citation` verbatim when the reply names that food. `SafetyRules`
runs on the user's own words: `crisis()` answers self-harm with a fixed reply
before the cap, the quota and Gemini; `apply()` runs last and only raises the
risk, adds one fixed line per rule (overdose/115, dose change, children,
pregnancy, asking for someone else, dose-changing or deleting drafts) and the
pharmacist chip, and replaces a reply that leaks the canary. `AiService`
(`service/`) wires them together behind `POST /ai/chat`; `AiReply` and
`ChatMessage` are the endpoint's `dto/response` and `dto/request` types. Design:
`docs/superpowers/specs/2026-09-28-ai-rag-agent-design.md` in the Flutter repo.

- Needs migrations 025/026 (`find_drugs`, `monograph_names`) and 032/035
  (`find_foods`) on the live project; without them a question that reaches the
  missing RPC is a 502.
- `./mvnw test -Pevals` runs 53 real-Gemini cases in categories (billed, needs
  `GEMINI_API_KEY`; crisis cases never call the model). `EVAL_RUNS=3` repeats
  each case, `EVAL_CATEGORY=<name>` runs one category, and a pass-rate table
  prints at the end. Change the prompt or `SafetyRules`, run them again. A
  free-tier key allows only 20 requests per model per day (a full run is ~150),
  so use a paid key that is not production's.
- Model: `gemini-4-hydrogen` (Render `GEMINI_MODEL`, since 22/11/2026; was
  `gemini-3.8-flash`). One setting for all three Gemini features: chat, S21
  OCR and the application precheck.
- The prompt lists the user's active plans with dose, times and plan id
  (`CurrentPlan`), so it can explain them one by one (S27, DFOI-57) and draft an
  update or delete of the right plan (DFOI-46). The agent still never writes:
  the draft goes back as `schedule` and the user saves it in S19.
- `POST /ai/medication-check` (DFOI-42/60) is the same conflict net without the
  model: `Verifier.conflicts()` over one `find_drugs` call (with a `name`, only
  conflicts whose drugs include the new drug's ingredients or product name are
  returned; two ingredients of one product never conflict with each other). Chronic conditions
  (`medical_data.chronic_conditions`) only count when a monograph's
  contraindications name them. A condition matches as written and by its part
  before a qualifier (type 2, độ, mạn…), each also without a leading "bệnh";
  candidates under 5 chars are dropped; three synonyms are mapped
  (`CONDITION_SYNONYMS`). Profile entries too short to match safely (allergy
  under 4 letters, e.g. "Sữa"; condition candidates under 5, e.g. "Gan") are
  returned as `uncheckedProfile`: nothing was checked for them, and the app asks
  the user to write them more specifically. `unverified` also lists names
  find_drugs ignored. Any failed read is a 502 `check unavailable`, never an
  empty check.
- DFOI-343: `{"names": [...]}` (1–30, S22 saving a whole prescription) checks
  the batch with itself and the plans, filtered like `name` (the two may be
  sent together). `Verifier.duplicates()` adds `DUPLICATE` (CAUTION): one
  monograph ingredient behind two checked drugs (Hapacol + Panadol), `drugs` =
  the ingredient, `evidence` = the drugs as asked. Medication check only, not
  the chat's net. "Active plans" here and in chat are `status = ACTIVE` **and**
  `end_date >= today` (VN): a finished course stays ACTIVE until stopped.
- Curated pairs (migration 044 `drug_interactions`, `InteractionTable`,
  `CuratedInteractions`): hand-written drug–drug and drug–food pairs from FDA
  labels, because monograph interaction sections are often empty (8/25 classic
  pairs caught without them). A side matches whole words of a monograph name, or
  of a product's `hoat_chat_chinh` when no monograph matched, after
  `Verifier.key`; terms under 5 letters never match. Drug pairs join the
  conflict net with their own severity and a `source`, and replace the monograph
  line for the same pair. Food pairs are `foods` in the medication check (never
  part of `risk`) and, in chat, a line code appends when the user asks about a
  tagged food while on a matching plan. Unreviewed rows (`reviewed_at` null) say
  "chưa được dược sĩ DrFamilyOi duyệt". The table is cached an hour; before 044
  runs, a read error falls back to monographs alone instead of a 502.
- Schedule drafts: an update or delete always carries the plan's own name (the
  assistant does not rename plans) and only S19-faithful values: duration
  1–365 whole days (DFOI-280; S19 has a free field, no default — a draft
  without one leaves it for the user), dose 1–20 as an integer. For an update the app merges
  the draft onto the plan's current values, and `alarm_times` is the full set
  after the edit.
- `FoodCitations` matches food names keeping diacritics. A reply that quotes
  nutrient quantities ("358 mg kali", "…/100 g", kcal) without a food lookup gets
  a "chưa được đối chiếu" line.
- No `service_role` anywhere in the chat path. An empty lookup means check the
  025 policies, not reach for `asAdmin()`.
- After the loop, `AiService.verify` runs one more `find_drugs` (code, not the
  model; trace line `find_drugs (kiểm lại) …`) on monograph names the answer
  mentions but nothing looked up. It only strengthens the allergy / interaction
  net: the model never saw those monographs, so the names stay unverified
  ("chưa được đối chiếu"), uncited, and ground nothing.
- Known gap: a brand name the model never looked up is not checked —
  `monograph_names()` only has active ingredients.

## Calls in a consultation (DFOI-56 / DFOI-255, ZegoCloud)

**Migration 072 (`072_consultation_calls.sql`, Flutter repo) must run before
this code is deployed**: it adds `call_records.caller_id` and the four
service_role functions below. Without it every call endpoint is a 502.
Before running it, `select session_id from call_records where ended_at is null
group by 1 having count(*) > 1;` must return 0 rows (072 adds a partial unique
index on open calls per session).

| Endpoint | Does |
|---|---|
| `POST /api/v1/consultations/{id}/calls` `{type: VOICE\|VIDEO}` | `call_start`: participant of an ACTIVE session only (403 otherwise), one open call per session (409). 201 `{callId, sessionId, type, roomId, appId, userId, token}`, then push `INCOMING_CALL` to the other side (channel `calls`, data `callId, sessionId, callType, callerName`). A failed push never fails the call |
| `POST /api/v1/calls/{callId}/join` | `call_join`: the callee answers, or either side asks for a fresh token. Same body as above. 409 once the call has ended |
| `POST /api/v1/calls/{callId}/end` | `call_end`: hang up / decline, idempotent. `{callId, endedAt}`; the first end sends a **data-only** `CALL_ENDED` push (`callId`) so a ringing phone stops |
| `POST /zego/callback` | ZegoCloud's server callback, unauthenticated in `SecurityConfig`, checked by signature |

- Room = call id, ZegoCloud user id = our user uuid. The token is **token04**
  (`call/ZegoToken`, a port of `ZEGOCLOUD/zego_server_assistant`), one hour,
  issued for one room (room_id = call id). ZegoCloud enforces that room
  privilege only if room/stream authentication is enabled for the project
  (console / ZegoCloud support); until then a token is not a hard per-call limit.
- **Duration is never the app's word.** `call_event` records each side's
  room-login callback (`caller_joined_at`, `callee_joined_at`); `connected_at`
  is the later of the two, set only once **both** exist and only within 90 s of
  `started_at` — one side alone in the room never counts (but a side that
  crashed stays in the room until ZegoCloud's heartbeat timeout, so the other
  side joining inside that window does connect). `ended_at` is the
  first of a room-logout callback, `/end`, or the consultation leaving ACTIVE
  (trigger in 072). The app can shorten a call, never lengthen it.
  `payable_calls` (061) does the rest. The app's 45 s ring timeout is UX only,
  not a payout control.
- A call not connected within 90 s counts as closed at `started_at + 90 s`:
  `/join` answers 409 (`call has ended`) for it, a late login closes it at that
  time instead of connecting it (a call never connects on a login after 90 s),
  and `call_start` / `/end` / the session-end trigger stamp that time too. If the
  login callbacks are delayed more than ~60–90 s, those writers can truncate a
  real call at `started_at + 90 s` — accepted. (The 409 itself writes nothing — a raise rolls
  the RPC back — so the next writer persists the close.) A connected call
  whose logout callbacks are lost stays open until `/end` or the consultation
  ends, and is then stamped `now()`, so it counts its full length.
- Callback: `signature == sha1(sort([ZEGO_CALLBACK_SECRET, timestamp, nonce]).join(""))`,
  lowercase hex, and `timestamp` within 10 minutes (the signature does not cover
  the body, so a captured one must go stale). Bad → 401, nothing written.
  Accepts JSON or form posts; JSON values are URL-decoded (form values already
  are, by the servlet), JSON nulls are skipped. A room id or
  `user_account` that is not a uuid, or any other event, is answered 200 and
  ignored. Answers `{"code":0}`.
- Residual risks, accepted:
  - The callback signature does not cover the body: a replay within the 10-minute
    window needs a captured timestamp/nonce/signature triple.
  - `CALL_ENDED` is pushed only on `/end`. Ends via the logout callback, the
    session-end trigger or the stale-ring close push nothing, so the app must
    time out ringing itself.
  - A logout during a network drop ends the call; this can only shorten it.
  - A ZegoCloud logout time earlier than an app `/end` now wins (SQL), and a late
    login callback is still accepted if it is before the end.
  - **Collusion.** A pharmacist who controls a GOLD patient account (GOLD also
    covers up to 7 family members via `consultation_covered`, 067) can farm
    the consultation earning with themselves. No per-pair cap yet. Later:
    cap paid sessions per (pharmacist, patient) pair in the earnings that
    `claim_due_payouts` (083) pays out, and have the admin review the top pairs
    before the 5th. On production `PAYOS_TEST_DIVISOR` and
    `CONSULTATION_ALLOW_IN_DEV` must be unset, or GOLD is near-free.
  - A crashed client's logout callback arrives only after ZegoCloud's heartbeat
    timeout, so a short call can be recorded ~60–90 s long (and become payable);
    the same applies before connect (see the one-side-alone rule above).
  - Tokens last one hour and are never renewed (no `renewToken` in the app);
    what a call longer than that does at expiry is untested.
- Env: `ZEGO_APP_ID`, `ZEGO_SERVER_SECRET` (32 chars) — without them the call
  endpoints answer 503 before touching the database. `ZEGO_CALLBACK_SECRET` —
  without it `/zego/callback` answers 503. `ZEGO_APP_SIGN` exists on Render but
  is **never read here and never sent to a client**.
- ZegoCloud console → project → Callback configuration: URL
  `https://drfamilyoi-backend.onrender.com/zego/callback`, events **room login**
  and **room logout**. Without them no call ever counts as connected.

## Consultation payments (DFOI-308)

Consultations are prepaid per session (migration 082). Money rules live in Postgres; this server only talks to the gateways.

- `POST /api/v1/consultations/checkout` opens the payment; `POST /api/v1/consultations` answers 403/4002 (no direct create). `POST /api/v1/bookings` books with a trial/plan call (`plan_booking_create`, migration 106, Flutter repo); with none left it answers 403/4002 and the app pays through checkout.
- Booking actions use POST `/api/v1/bookings/{id}/accept`, `/reject`, `/join`, `/cancel`, `/reschedule`, `/reschedule/answer`, and `/reschedule/withdraw`. Migration 199 requires the displayed `proposalId` on both answer and withdrawal. Answer also requires a boolean `accept`. The database checks the proposal under the booking lock and returns HTTP 409 with code 4107 if it changed. Pushes carry `bookingId` and `role` for `BOOKING_CANCELLED`, `BOOKING_REQUESTED` (moved), and `BOOKING_CHANGE_PROPOSED|ACCEPTED|DECLINED`.
- Patient pushes (DFOI-331, `SubscriptionService`, channel `payments`): `CONSULTATION_PAID` when a confirm creates the request or booking. It is not sent when the confirm ended in a refund, because the outbox's `PAYMENT_REFUNDED` covers that. `CONSULTATION_PAYMENT_EXPIRED` when reconcile closes an unpaid consultation after 15 minutes. `POST /payments/{id}/cancel` is for the patient who leaves the payment screen: it asks the gateway first, then calls `fail_payment` CANCELLED, which releases the slot hold. Reconcile's late-paid sweep asks again about those as well.
- `POST /jobs/payments/refunds` (cron `payments-refunds`, `*/5`, `X-Cron-Secret`): refunds + payment pushes. Env `PAYMENTS_SANDBOX_REFUND_FAIL=true` makes every sandbox refund throw, to demo the retry ladder.
- Admin: `GET /admin/payments?purpose=CONSULTATION[&status=][&escalated=true]`, `POST /admin/payments/{id}/refund-retry`, `GET|PUT /admin/consultation-pricing`, `PUT /admin/pharmacists/{id}/years-experience`, `GET /admin/invoices`.
- `PATCH /admin/reports/{id}` with `"refund": true` (only with `status: RESOLVED`) resolves the complaint and queues the refund in one transaction.
- Automatic payouts (DFOI-309, migration 083): `POST /jobs/payouts/run` (cron `payouts-run '0 2 * * *'` = 09:00 VN, `X-Cron-Secret`). Admin: `GET /admin/payouts?period=&status=PROCESSING|PAID|FAILED`, `POST /admin/payouts/{id}/retry`, `POST /admin/earnings/adjustments` `{pharmacistId, amountVnd, reason}`, `GET /admin/finance/summary?month=YYYY-MM`. `/admin/payouts/{id}/paid`, `/jobs/payouts/compute` and `/jobs/payouts/overdue` are gone. Env `PAYOUTS_SANDBOX_FAIL=true` makes every sandbox transfer throw, to demo the retry ladder. `PayoutGateway` is the swap point for a real bank API; the payout id is its idempotency key.
- Error codes `[not defined in Appendix 5.3]`: 4201 (503, gateway not available), 4202 (502, gateway unavailable), 4203 (no price).

## Rules that outlive the port

- **`users.role` is never written from here** except through
  `review_pharmacist_application`. Clients can write only 6 columns of `users`
  (migration 004).
- **Money is decided in Postgres** (Flutter repo, migrations 060, 082, 083).
  Users buy monthly packages priced in `subscription_packages` and pay per
  consultation (082); every verified gateway result goes through
  `confirm_payment()`, which activates a subscription or creates the
  consultation request/booking (from a verified callback or a server-side status
  query, never from the return URL). Each paid consultation is a
  `pharmacist_earnings` row; the platform keeps a 30% commission. Pharmacists
  are paid automatically each month: `POST /jobs/payouts/run` calls
  `claim_due_payouts()` from the 5th (VN time), the `PayoutGateway` transfers,
  `complete_payout()` / `fail_payout()` record it. A transfer whose completion
  failed stays PROCESSING and is reclaimed (after 15 minutes) by the next run,
  which transfers again with the same payout id and completes it. There is no
  wallet and no withdrawal endpoint; `settle_payment` / `request_withdrawal`
  are dead, and so is the manual `record_payout_paid()` (062).
- **Patient EMR for the pharmacist** (DFOI-242, migration 071, needs to be run first):
  `GET /api/v1/consultations/{id}/emr` calls `consult_emr(p_actor, p_session)`. Only the
  session's pharmacist while it is ACTIVE (else 403, unknown session 404); every success
  writes one `emr_access_logs` row. Sections are empty (`null` / `[]`), never an error.
- **Storage paths start with the owner's uuid**: `<bucket>/<uid>/<file>`, in
  all four buckets (`avatars`, `certificates`, `prescriptions`,
  `pharmacist-docs`). Anything else is an opaque RLS permission error.

## Admin, until there is an admin web

Approvals are done by hand in the Supabase SQL editor through the 017
functions. Make yourself an admin first:

```sql
update public.users set role = 'ADMIN' where email = '<your email>';
select review_payout_change('<payout id>', '<admin id>', true, null);
select verify_credential('<credential id>', '<admin id>');
```

Rejecting takes a reason (`false, '<reason>'`), or the function raises
`reason required`.
