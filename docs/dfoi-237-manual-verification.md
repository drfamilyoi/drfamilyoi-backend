# DFOI-237 — pharmacist pending inbox and decisions

## Current Firebase reuse review — 2026-10-12

Reviewed finalized235 Firebase evidence in backend documentation commit
`b608e057c1c1c5a14e5e05f311c15ee9d38f9c52` and current shared contract/status. Its OAuth
exchange and validation-only HTTP200 establish local credential parsing, project permission
and synthetic-topic payload validation. Its18 disposable-account checks establish request/
cancel persistence and cleanup, not237 accept/reject phone delivery. No live tests repeated.

237 correctly injects the same configured FcmClient/Notification. JobsProperties binds
FCM_SERVICE_ACCOUNT_JSON from ignored backend .env; original JSON stays outside Git/mobile.
064 atomically writes one winning ACTIVE/REJECTED event to the PATIENT recipient_id;
claim_events joins that recipient's current non-deleted users.fcm_token. The patient role,
consultation_requests channel, CONSULTATION_STATE type and string session_id/event_id/status/
recipient_role/route_id fields are correct. ACTIVE routes to patient.consultationChat;
REJECTED to patient.consultationRequest. Generic body contains no patient request note.
No duty, API, session/error, SQL/migration, recipient or payload contract changed.

One published-client defect required a narrow fix: previously every HTTP400/404 caused
false/dead-token acknowledgement. These codes can describe payload/project failures, so
this could terminally discard a decision notification. FcmClient now returns false only for
an explicit google.firebase.fcm.v1.FcmError UNREGISTERED detail; unknown/invalid response,
generic400/404 and INVALID_ARGUMENT throw a sanitized send failure and remain unacknowledged
for lease retry. [Official Firebase error codes](https://firebase.google.com/docs/cloud-messaging/error-codes).
Unknown failures may need configuration correction; retryable means not terminally discarded,
not guaranteed self-healing. Provider response bodies are absent from the new send exception.

No-device events acknowledge NO_DEVICE, explicit dead tokens DEAD_TOKEN, accepted sends SENT.
SENT means provider acceptance, not physical phone receipt. Provider/claim/ack failure cannot
undo a saved decision. Existing two-minute lease/ack recovery and external234 job remain;
send-before-ack failure can cause duplicate physical push, requiring event_id dedupe/refetch.
No new scheduler/backoff or timeout setting added; request events do not honor239's new
Retry-After machinery. That uncommitted chat work remains separate.

Exact staged source exported without .env, target evidence or untracked239 code to ignored
target/review237-publish. Seven targeted classes compiled and ran:38 PASS,0 failures/errors/
skips (31 predecessor/237 checks plus7 added). Added classifier regression checks and both
ACTIVE/REJECTED provider-failure, explicit-dead-token, no-device and ack-loss/reclaim tests.
The latter simulates later leased reclaim; existing064/live evidence establishes SQL leases,
atomicity and recipient-event uniqueness. Isolated mocks do not validate real FCM or Supabase.

Publication scope: minimal shared FcmClient classification/sanitized-send diff, new
src/test/java/com/dfoi/drfamilyoi/jobs/FcmDecisionFailureTest.java, additions to
src/test/java/com/dfoi/drfamilyoi/service/ConsultationNotificationServiceTest.java, and this report.
The existing239 FcmClient working file is preserved byte-for-byte; only237's subset is staged.
239 Retry-After/OAuth changes and unrelated Java/README/tests/mobile065/pubspec.lock remain
unstaged. Published commit/hash recorded in shared IMPLEMENTATION-CONTRACT.md/STATUS.md.

Real phone receipt and foreground/background/closed-app routing remain UNVERIFIED; deployed
configuration, behavior and latency remain UNVERIFIED. Hosted8second database statement/lock
timeout can yield502/4008 under prolonged contention. DFOI-51 production eligibility and
DFOI-234 scheduled execution/monitoring remain teammate dependencies. No merge/deploy/Jira,
mobile routing, timeout modification, migration or live Supabase/provider operation in this review.
239 should reuse the now-published UNREGISTERED parser rather than reintroduce generic400/404
termination, retain separate message events/payloads and its pending chat verification gates.

Earlier dated entries below are historical; this review supersedes their Firebase classification
caveat and isolated-test count. Original237 implementation/mobile064 commits remain valid.

Prepared for Trần Minh Huy, 2026-10-11. Backend and mobile repositories are on
`codex/dfoi-237-consultation-decisions`, based on the actual DFOI-235 branches.
Finalized for publication on the existing237 branch. Authorized hosted SQL/Auth and local
backend API/race checks passed; see the final dated evidence below. No merge, deployment or
remote Jira change. Published hashes are recorded in the shared IMPLEMENTATION-CONTRACT.md
and IMPLEMENTATION-STATUS.md; this report is included in the backend237 commit.
Existing mobile `pubspec.lock` changes are preserved and unrelated.

## Implemented contract

All routes require the existing verified Supabase bearer JWT. Actor UUID comes from
its subject; persisted user role, approval, deletion, suspension, assignment and duty
are checked within the server-only RPC transaction. No mobile consultation-table access.
No cap on pending/active text requests, shared pool, voice/video queue, subscriptions,
payment, EMR, chat, patient/pharmacist screen or admin implementation is added.

| Method/path under `/api/v1/consultations` | HTTP200 `data` |
| --- | --- |
| GET `/pending?limit=20` | `{items:[PendingRequest],nextCursor,serverNow}` |
| POST `/{id}/accept`, no body | `{session,serverNow}`, status ACTIVE; acceptedAt=serverNow |
| POST `/{id}/reject`, no body | `{session,serverNow}`, status REJECTED; endedAt=serverNow; endedBy=pharmacist |

The existing ApiResponse envelope and Session DTO remain unchanged. PendingRequest is
`{id,patientId,patientName,topic,requestNote,createdAt,expiresAt,waitingSeconds}`.
Oldest first means ascending `(created_at,id)`, including UUID tie-breaks.
Waiting seconds = nonnegative floor of database serverNow minus createdAt.
Only assigned PENDING rows with deadline strictly after serverNow appear. Reading inbox
does not persist expiry; detail/decisions/sweep do. Exactly15minutes is expired.

`nextCursor` is null at end; otherwise `{createdAt,id}` of the last returned item.
Next GET sends both `afterCreatedAt=cursor.createdAt` and `afterId=cursor.id` (URL-encode).
Both must be present together; canonical UUID and ISO instant with at most microsecond
precision required. Limit1–100. Refresh from page one after push/open/resume/reconnect;
there is no snapshot guarantee. Existing235 list UUID-only pagination is unchanged.

Huy explicitly chose **On Duty required to accept existing PENDING requests** in this
chat. This is rechecked under locks; the API never changes duty automatically. Viewing
and rejecting existing requests remain available while Off Duty. Suspended, unapproved,
deleted or non-pharmacist accounts cannot use any of these three operations (403).

| HTTP/code | Meaning |
| --- | --- |
| 400/4001 | Invalid UUID, cursor or limit (existing validation code) |
| 403/4009 | Approved, non-suspended pharmacist required |
| 409/4010 | Request unavailable: missing, wrong assignment, expired or already handled |
| 409/4011 | Current On Duty required to accept a still-pending own request |
| 502/4008 | Sanitized persistence failure (existing code) |

Failure data is null, without foreign state disclosure. Accept/reject repeats return409;
they do not produce another transition/event. Patient cancel retains235 semantics.
Unavailable/expired state is evaluated before Off-Duty conflict. Expiry found by an
authorized own decision persists EXPIRED plus two expiry events before returning409;
Spring does not immediately send on this error, so the existing job drains those events.

Profile/user/approval SHARE locks hold authorization through commit. The owned session
FOR UPDATE lock serializes decisions with cancel/detail expiry/sweep. Server time is
read **after** locks. Conditional UPDATE repeats ownership/PENDING/expiry predicates.
One transaction saves the successful state and one patient outbox event. ACTIVE leaves
endedAt/endedBy null; REJECTED leaves acceptedAt null. No payout or session reactivation.

FCM reuses channel `consultation_requests`, type `CONSULTATION_STATE`, string fields
`session_id,event_id,status,recipient_role=PATIENT,route_id`. ACTIVE uses new semantic
route `patient.consultationChat`; REJECTED retains `patient.consultationRequest`. Later
236/240 must fetch current state before mapping ACTIVE to chat (CONS_005) and REJECTED
to selection (CONS_006); a stale ACTIVE push cannot reactivate a completed session.
No new mobile route is claimed implemented. Push text is generic, without note/health content.
Unique `(session_id,recipient_id,status)` enforces one **logical** event per transition.
Existing lease/ack/retry gives at-least-once provider attempts; send-before-ack crashes can
duplicate physical push. Consumers deduplicate event_id and fetch current state.

## Isolated verification already performed

Inspected test setup before execution: MVC slices inject mock JWT decoder, repository,
eligibility and notification service; adapter HTTP uses MockRestServiceServer against
`unused.invalid`; FCM uses mocks. No configured full application or provider is started.

```powershell
Set-Location 'C:\Users\LEGION\Downloads\drfamilyoi-backend'
.\mvnw.cmd '-Dtest=ConsultationDecisionControllerTest,ConsultationControllerTest,ConsultationJobControllerTest,SupabaseConsultationRepositoryTest,ConsultationNotificationServiceTest,ConsultationConfigTest' test
```

Result: **31 tests passed; zero failures/errors/skips**, including10 added tests. After the updated starting prompt, the five notification tests
were rerun successfully for explicit ACTIVE patient.consultationChat routing.
Checks cover authenticated actor forwarding, DTO/cursor precision, invalid inputs,403/409
mapping, accept/reject save-before-notification order, sanitized failures, fake-clock
before/exact/after expiry and patient ACTIVE/REJECTED routing. These mocks do not execute
or establish SQL authorization, transactions, races, hosted ACLs or real FCM delivery.
Static pglast parsing passed migration and all three064 SQL scripts, including PL/pgSQL
syntax. Static parsing does not resolve hosted objects, types, triggers or permissions.

## Manual SQL execution — Huy only

Do not run draft005 or rerun063.063 is recorded applied in the predecessor ledger.
For another environment establish063 prerequisites first. No storage change is needed.

1. In Supabase SQL Editor, run mobile `scripts/consultations/064_preflight.sql`.
   Expected: successful DO, matching normalized checked-in063 function bodies, service-only
   wrapper grant and original outbox CHECK. An unknown/missing function or ACL fails loudly:
   stop, share sanitized failure, review the hosted change; do not bypass the fingerprint.
2. Review and run mobile `migrations/064_consultation_pharmacist_decisions.sql` **once**.
   It repeats preflight in the same transaction, adds oldest-first index, extends outbox
   status CHECK, adds private decision function/shared expiry predicate and replaces the
   existing wrapper dispatch/Session DTO expiry predicate. The063 request function is replaced
   only to add ACTIVE patient chat routing in claim_events; all other operation logic is retained.
   All client restrictions remain.
   Expected: COMMIT. Failure: run ROLLBACK in that editor session; do not continue.
3. Run `scripts/consultations/064_verify.sql`. Expected output comments are inline:
   five outbox statuses; pending oldest-first index; RPC/decision grants false,false,true;
   expiry helper grants false for all three; RLS true; empty search paths; wrapper invoker,
   private decision definer; expiry false,true,true. Keep `dfoi_consultation` unexposed in
   PostgREST. Recheck063 verification ACL outputs as regression evidence.
4. In disposable staging only, review fixture auth/profile/application triggers and run
   `scripts/consultations/064_verify_actions.sql`. Synthetic non-login identities and
   fixture writes are wrapped in BEGIN/ROLLBACK; no storage/provider calls or real PHI.
   Expected: successful DO then ROLLBACK. Assertions cover oldest-first tied-time pages,
   waiting seconds, expired/foreign exclusion, role/suspension/duty, accept/reject/repeat,
   accepted/rejected timestamps, one patient event, failed acceptance no event, cancellation,
   committed expiry/refusal and exact-boundary predicate. On failure manually ROLLBACK.
   This sequential script is not evidence for concurrency or Spring JWT verification.

## Manual backend/API and concurrent checks — Huy only

Use disposable login-capable test accounts: patient, two approved pharmacists, and an
ordinary outsider. Configure existing235 test eligibility only in explicit dev with
`CONSULTATION_ALLOW_IN_DEV=true`; production remains fail-closed unless real provider exists.
Start the backend yourself with the explicit dev configuration below.
This accesses configured Auth/database; the agent must not run it. Each case needs a fresh
targeted request made through POST `/api/v1/consultations` while the assigned pharmacist
is On Duty, with only synthetic topic/note. Obtain test JWTs yourself; do not share them.

In each PowerShell terminal, set base URL and request ID, then privately enter that
terminal's actor JWT. Nothing here should print/store bearer tokens or returned health data.

```powershell
Set-Location 'C:\Users\LEGION\Downloads\drfamilyoi-backend'
$env:CONSULTATION_ALLOW_IN_DEV = 'true'
.\mvnw.cmd '-Dspring-boot.run.profiles=dev' spring-boot:run
# Stop this development process afterward and remove the flag from this shell.
Remove-Item Env:CONSULTATION_ALLOW_IN_DEV
```

```powershell
$base = 'http://localhost:8080'
$requestId = '<fresh disposable request UUID>'
$secretToken = Read-Host 'Test actor JWT' -AsSecureString
$headers = @{ Authorization = 'Bearer ' + [System.Net.NetworkCredential]::new('', $secretToken).Password }
# Terminal A: assigned pharmacist
(Invoke-WebRequest -UseBasicParsing -Method Post -Uri "$base/api/v1/consultations/$requestId/accept" -Headers $headers).StatusCode
# Terminal B: use the required actor JWT and ONE competing operation for this case
(Invoke-WebRequest -UseBasicParsing -Method Post -Uri "$base/api/v1/consultations/$requestId/reject" -Headers $headers).StatusCode
# For cancel use patient's JWT in terminal B and /cancel.
# For double accept use pharmacist JWT in both and /accept.
# Clear token variables after the test in each terminal.
# Remove-Variable headers,secretToken -ErrorAction SilentlyContinue
```

409/403 will throw in Windows PowerShell; inspect the HTTP status and sanitized ApiResponse
code locally. Never paste full exception/provider/token output. To make actual overlap
deterministic, hold the session row in a third SQL session before sending both operations:

```sql
begin;
select id from public.consultation_sessions where id='<fresh request UUID>'::uuid for update;
-- Start both API requests while blocked, then COMMIT here. Requests must still be under15min.
commit;
```

| Competing calls / check | Expected durable result |
| --- | --- |
| accept + accept | One200 ACTIVE, one409/4010; accepted_at once; one ACTIVE patient event |
| accept + reject | One200; loser409/4010; ACTIVE or REJECTED; exactly one matching patient transition event |
| accept + patient cancel | ACTIVE + cancel409/4006, or CANCELLED + accept409/4010; no mixed terminal state |
| wrong approved pharmacist accept/reject |409/4010; target unchanged; no ACTIVE/REJECTED event |
| ordinary account inbox/accept/reject |403/4009; no mutation |
| suspended pharmacist inbox/accept/reject |403/4009; no mutation; restore only fixture suspension afterward |
| switch Off Duty after request creation, then accept |409/4011; remains PENDING; no ACTIVE event |
| same Off-Duty fixture inbox/reject | Inbox200, reject200 REJECTED with one patient event |
| turn On Duty and accept a fresh PENDING request |200 ACTIVE, acceptedAt equals operation serverNow |
| missing/expired/cancelled/already ACTIVE/REJECTED accept or reject |409/4010; no decision event |

For accept crossing expiry **while waiting on the lock**, in the third SQL session:

```sql
begin;
update public.consultation_sessions
 set created_at=clock_timestamp()-interval '15 minutes'+interval '5 seconds'
 where id='<fresh request UUID>'::uuid and status='PENDING';
-- Start accept in terminal A while locked; release within the hosted8second timeout.
select pg_sleep(6);
commit;
```

Expected accept409/4010, durable EXPIRED, ended_at=created_at+15min, accepted_at null,
two EXPIRED recipient events and zero ACTIVE events. Run a fresh expired request with
accept versus POST `/jobs/consultations/expiry` (backend cron secret, kept private) to
verify sweep SKIP LOCKED cooperation. With expired fixture created_at in the past before
both calls, expect EXPIRED and exactly two expiry events, regardless of winner.

For duty/suspension serialization, hold and update the **fixture** profile in a SQL
transaction, send accept while it waits, then commit the profile change. Expect409/4011
for Off Duty or403/4009 for suspension, with PENDING unchanged. Reverse order (accept
locks first) may legitimately commit ACTIVE before the later administrative change.

After each race, run this count-only query manually (no notes/tokens exposed):

```sql
select status,accepted_at,ended_at,ended_by from public.consultation_sessions
 where id='<fixture request UUID>'::uuid;
select status,recipient_role,count(*) from dfoi_consultation.request_events
 where session_id='<fixture request UUID>'::uuid group by status,recipient_role order by status,recipient_role;
```

There will also be the original PENDING pharmacist event. Successful decision adds only
one patient ACTIVE or REJECTED event. Cancelling adds one pharmacist CANCELLED event;
expiry adds one for each participant. Losing decisions add no decision event.
Retest direct anon/authenticated table and forged-actor RPC denial, old create/cancel/list/
detail/job endpoints, and reconnect pagination. Clean only exact fixture session/outbox,
application/profile/Auth IDs using the established235 cleanup order; do not delete real data.

## Integration gates

Migration064 is applied; hosted structure/ACL, rollback behavior and local API/concurrent checks
passed. Real FCM needs backend service credentials, test device token and
device; test ACTIVE/REJECTED payloads, lease retries, event-id deduplication and actual
foreground/background/cold-start routing after236/240. No physical exactly-once guarantee.
The external234 trigger must drain failed/expired events; production51 eligibility and
mobile238 inbox/241 workspace remain external. Measure deployed/device latency; neither
5second fetching nor these mocks proves SRS CR-04 <1second compliance. Parent27/47 and
remote Jira status remain untouched and are not Done.

## Changed-file manifest

Backend paths relative to `C:\Users\LEGION\Downloads\drfamilyoi-backend`:
- `src/main/java/com/dfoi/drfamilyoi/controller/ConsultationController.java`
- `src/main/java/com/dfoi/drfamilyoi/service/ConsultationRequestService.java`
- `src/main/java/com/dfoi/drfamilyoi/service/ConsultationNotificationService.java` (comment only)
- `src/main/java/com/dfoi/drfamilyoi/consultation/SupabaseConsultationRepository.java`
- `src/main/java/com/dfoi/drfamilyoi/dto/response/ConsultationDtos.java`
- `src/test/java/com/dfoi/drfamilyoi/controller/ConsultationDecisionControllerTest.java`
- `src/test/java/com/dfoi/drfamilyoi/consultation/SupabaseConsultationRepositoryTest.java`
- `src/test/java/com/dfoi/drfamilyoi/service/ConsultationNotificationServiceTest.java`
- `scripts/consultations/live-decision-check.py`
- `README.md`; this runbook.

Mobile paths relative to `C:\Users\LEGION\Downloads\drfamilyoi-mobile`:
- `migrations/064_consultation_pharmacist_decisions.sql`
- `scripts/consultations/064_preflight.sql`
- `scripts/consultations/064_verify.sql`
- `scripts/consultations/064_verify_actions.sql`
- `README.md`.

Shared local docs: `DrFamilyOi-Consultation-Handoffs/IMPLEMENTATION-CONTRACT.md`,
`IMPLEMENTATION-STATUS.md`, `DrFamilyOi-Project-Memory.md`, `DrFamilyOi-Jira-Workload.md`.

Sources checked: [Supabase function privileges/security](https://supabase.com/docs/guides/database/functions),
[PostgreSQL row locks](https://www.postgresql.org/docs/current/explicit-locking.html),
[Supabase changelog](https://supabase.com/changelog). Public documentation references; hosted verification evidence is recorded below.


## Historical execution records (superseded by the final PASS entry)

The entries below preserve the authorization and execution sequence. Their earlier pending
checks and uncommitted-state statements are historical; the current summary above and final
PASS record control the present verification state.

### Huy-provided evidence, 2026-10-11

064_preflight.sql reported successful. Huy subsequently reports applying064 and running
064_verify.sql. Screenshot confirms final predicate boundary false/true/true. Migration064
is now recorded APPLIED per Huy; do not rerun it. Earlier structure/index/grant/RLS outputs
are not visible and remain to be reviewed. Fixture behavior, concurrent API/races and real
FCM/device are still pending. Earlier PREPARED/NOT RUN statements describe authoring time.
The shown database is labelled production; rollback-fixture script is for disposable staging.
No agent Supabase execution occurred.


## 2026-10-11 — DFOI-237 authorized read-only hosted verification PASS

- Huy explicitly authorized Supabase plugin checks that do not change the database. This supersedes manual-only
  execution for read-only verification; migrations/schema/grants/writes/fixture setup and live mutating API tests
  remain Huy-only. Plugin confirmed drfamilyoi-db. Two SQL batches ran in READ ONLY transactions.
- All five installed064 function body fingerprints match local migration source. Wrapper SECURITY INVOKER;
  private request/decision SECURITY DEFINER; all five pinned empty search_path and expected owner.
- PASS: validated outbox CHECK supports PENDING/CANCELLED/EXPIRED/ACTIVE/REJECTED; unique(session_id,recipient_id,status)
  retained; pharmacist_id/created_at/id PENDING index present; sessions/chat/outbox RLS enabled, zero policies.
- PASS: anon/authenticated wrapper/private request/private decision execute denied; service_role allowed those
  three; expiry helper/DTO execute denied to all three. Client session/chat/outbox table AND column privileges
  denied. service_role direct outbox table access denied. Exact expiry before/exact/after=false/true/true.
- No application data, tokens, PHI, fixture mutations, transitions, provider calls or migration changes executed.
  This establishes hosted structure/function-source/access checks, not runtime decisions or transaction race results.
- Remaining: disposable staging sequential actions/inbox/outbox, concurrent accept/reject/cancel/expiry/duty/
  suspension and real JWT/API/FCM/device checks. Private schema exposed-schema configuration not independently
  inspected by these SQL batches. Parent27/47 and Jira untouched. Do not rerun063/064.


## 2026-10-11 — Authorized DFOI-237 rollback behavior verification PASS

- Huy explicitly requested that the agent run064 behavior testing and temporary account creation through Supabase.
  This authorizes this rollback-only fixture test on the connected database despite the earlier staging/manual-only
  wording. It does not authorize migration/schema/grant changes, persistent login accounts, configured backend
  startup, external provider/device calls or broader live API tests. Read-only checks remain separately authorized.
- Reviewed relevant hosted trigger definitions before writes: auth profile creation, approval-derived pharmacist
  profiles, updated_at and FCM-token ownership. No external/follow-up candidate detected in those trigger bodies;
  no fixture FCM tokens, login identities/passwords, provider calls, schema changes or disabled triggers.
- Executed the actual064_verify_actions.sql via Supabase plugin against drfamilyoi-db, BEGIN/DO/ROLLBACK.
  All assertions PASS: own oldest-first inbox, stable tied timestamp cursor, server waitingSeconds, expired/foreign
  exclusion, non-pharmacist/suspension403, wrong pharmacist409/no mutation, Off-Duty accept409 and inbox/reject
  availability, accepted/rejected timestamps, repeated decisions409, cancellation/expiry refusal, one logical
  patient ACTIVE/REJECTED event, two expiry events, failed accept no ACTIVE event, exact expiry +/-1microsecond,
  ACTIVE patient.consultationChat event routing.
- Four synthetic non-login Auth identities, approval/profile/session/outbox fixtures existed only in the rolled-back
  transaction. Post-rollback verification: remaining test Auth accounts=0, users/profiles=0, applications=0,
  sessions=0. No persistent fixture data or real user records changed; no secrets/PHI returned.
- This is sequential live SQL/RPC behavior evidence, not concurrent transactions or real Spring JWT/API/FCM/device
  evidence. Concurrent double accept/accept-reject/accept-cancel/lock-crossing expiry/suspension-duty races and real
  API/provider/device tests remain pending. Parent27/47 and remote Jira remain unchanged, not Done.


## 2026-10-11 — Authorized local API and concurrency verification PASS

Huy explicitly authorized starting the local backend, creating disposable login accounts,
and performing the live API/race checks. This supersedes earlier manual-only and rollback-only
restrictions for this test run. No migration, schema, grant, deployment or remote Jira changes.

- Final successful run: 101 passing HTTP assertions including fixture setup and cleanup, using
  real hosted Supabase Auth JWTs/PostgREST and local Spring on port18080 with real FCM disabled.
  Four disposable login accounts included two approved pharmacists. No secrets saved in evidence.
- Verified own inbox/pagination/server waiting time, auth/ownership/approval/suspension/duty,
  accepted/rejected timestamps, repeat decisions, direct client table/RPC denial and persistence
  across backend restart. Three iterations each of four simultaneous accepts, accept/reject and
  accept/patient-cancel produced exactly one winning transition per race.
- Accept blocked on controlled fixture locks rechecked expiry (409/4010, 5626.2ms), duty
  (409/4011, 5272.0ms) and suspension (403/4009, 6216.1ms) after the locks released.
  Accept versus the expiry job also passed; checked no unrelated due sessions/events before the job.
- Private database verification covered16 sessions: ACTIVE5, REJECTED7, CANCELLED2, EXPIRED2.
  State/timestamp/notification mismatch counts all0. All34 outbox events had NO_DEVICE outcome;
  each winning transition had the expected recipient event(s), with no losing decision events.
  This proves logical event behavior, not real push delivery or device routing.
- Two earlier harness attempts were cleaned completely: the first did not establish the intended
  lock overlap; the second held the lock25seconds and hit the hosted authenticator's8second
  statement/lock timeout, yielding sanitized502/4008. The final controlled6second holds passed.
  Prolonged contention beyond the hosted timeout remains an operational limitation; no timeout changed.
- Exact fixture rows removed, Auth sessions revoked and accounts deleted for all attempts. Final
  hosted check: test Auth/profile/application/session counts0 and all outbox events0; original six
  COMPLETED sessions remain. Local backend stopped and port18080 confirmed closed.
- 31 isolated tests, hosted structure/ACL checks and rollback-only SQL behavior checks remain PASS.
  Real FCM/device/mobile routing, deployed latency, production51 eligibility and external234
  scheduling remain pending. Parent27/47 and Jira remain unchanged; code remains uncommitted.


### Live helper reproduction

`python scripts/consultations/live-decision-check.py` imports existing235 helper configuration
and uses the compiled `LiveConsultationBackend` launcher/classpath in ignored `target`.
Run only with explicit authorization to create login fixtures and start the local backend.
The helper requires an operator to service `target/dfoi237-checkpoint.json` using reviewed
Supabase plugin SQL. Reply via `target/dfoi237-continue.json` with the matching marker and
`ok:true`; never approve a checkpoint before its required guards/checks are satisfied.

For hold_expiry/duty/suspension, schedule the helper API with `delaySeconds:3`, then immediately
start the exact fixture SQL transaction and hold its lock with `pg_sleep(6)` before commit.
For expiry set created_at so the deadline is5seconds after lock acquisition. This creates
real overlap while staying below the hosted8second timeout. Profile updates affect only the
fixture pharmacist; restore them after the assertion. The inbox_times checkpoint sets the two
fixture ages10/5minutes. prepare_sweep must confirm zero unrelated due sessions/undelivered
outbox events before the global job. verify_and_cleanup must compare all expected states,
timestamps and event counts, then delete only guarded fixture IDs in dependency order.
The helper revokes/deletes Auth accounts after SQL cleanup and stops its backend in finally.
Failure cleanup must complete the same exact-ID checks; do not abandon persistent fixtures.

Sanitized local evidence: `target/dfoi237-live-evidence.json` and
`target/dfoi237-db-evidence.json` (ignored). The101 assertion count includes setup/cleanup.
Python syntax checked after the cleanup guard update; no additional live run was necessary.


## Publication review, 2026-10-11

Huy authorized separate commits/pushes to backend/mobile origin on
`codex/dfoi-237-consultation-decisions`. Only237 files are included; mobile pubspec.lock
is excluded. Existing test evidence was reviewed without repeating live tests or Supabase
operations. Publication review checks whitespace, Python syntax and staged contents for
credential literals, saved login accounts and private fixture data. No generated evidence,
.env, account exports, target files or provider credentials belong in these commits.

DFOI-239 must reuse verified JWT subject actors, ApiResponse/Session DTOs, serverNow,
service-only repository/RPC boundaries, locked participant/ACTIVE state checks and existing
FCM transport. Add narrowly scoped message operations and an incremental migration after064;
do not reopen direct client table access or rerun063/064. Text-message UUID retry semantics,
message pagination and message notification persistence are239 work; request_events currently
models request status transitions, not chat messages. Real FCM/device delivery remains pending;
long lock waits can hit the hosted8second timeout and return502/4008. See the shared current
handoff for the full239 reuse checklist and published commits.
