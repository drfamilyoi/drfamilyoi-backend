# DFOI-239 — implementation and Huy-run verification

## Final available verification — 2026-10-12

Huy explicitly authorized dummy accounts and agent API verification after deferring concurrency.
Migration066 APPLIED by Huy; structural066/064/063 checks and rollback behavior PASS retained.
Latest authorized sequential local live run: **59 HTTP checks and20 response assertions PASS**.
Created3 disposable Auth accounts,1 synthetic approved pharmacist application/profile,2 request/
accept sessions,3 TEXT messages. Auth/sign-in, approval/duty and all writes used only those new IDs.
Passwords/JWTs stayed in memory. Ignored .env credentials were consumed internally, never changed,
printed or committed. No synthetic file upload, provider call, migration or concurrency operation.

Current production classes ran under the existing test-only LiveConsultationBackend launcher on
localhost18081, dev eligibility opt-in. Unrelated scheduled report cleanup removed only in that
test process; command-line empty FCM configuration overrode ignored credentials. Original
configuration/source unchanged. This tests real hosted Auth/JWT/RPC through local Spring, not
deployed runtime or DFOI-51 production coverage eligibility. Test process stopped afterward.

PASS: authenticated sends from patient and Off-Duty pharmacist in ACTIVE; exact TEXT preservation
including Unicode/whitespace, UUID replay, content/sender/session conflicts, foreign/missing access
denial, auth401, ordered limit1 pages and incremental empty cursor, future/noncanonical/overflow
cursors, invalid limits/nonTEXT/blank/oversize/NUL/UUID input, authenticated/anon direct table and
chat RPC denial. Trusted exact-fixture completion followed by actual HTTP history/replay/new-send
checks PASS; this is NOT the future244 end endpoint. No parallel send/end race was attempted.

Hosted evidence before cleanup:3 saved messages,3 distinct terminal NO_DEVICE events, each
attempts1 and finished, counter3; completed retry kept3/3 and current COMPLETED. This proves
no-device event processing/cardinality, not provider acceptance/phone receipt. RETRY/generic400/404/
UNREGISTERED/ack-loss behavior is covered by isolated and rollback tests, not a live provider run.

Cleanup: stop test backend, guarded exact-ID delete of fixture messages/events/counters/request
events/sessions, revoke each fixture login globally and delete each Auth user. Final read-only
checks:Auth0,profiles0,pharmacist applications0,pharmacist profiles0,login sessions0; global
baseline restored to6 pre-existing consultation sessions and0 chat messages/request events/
message events/counters. No unrelated row targeted. Local ignored evidence:
target/dfoi239-live-evidence.json; it is not a published credential-bearing artifact.

Fresh compile/77 isolated tests PASS,0 failures/errors/skips. SQL65 statements/13 normalized
catalog-free PLpgSQL blocks PASS; concurrency guide21 SQL snippets parse only, NOT executed.
Code/tests/runbooks/manual API helper publish in backend;066 migration/five verification scripts
and README publish in mobile on codex/dfoi-239-consultation-chat. Shared contract/status outside
Git repositories record actual publication hashes. Unrelated pubspec.lock and credentials retained.

**Pending:** concurrency DEFERRED (no PASS claim), real phone delivery, both-role mobile lifecycle
routing/dedup/refetch, deployed configuration/latency, actual244 send/end integration and CR-04
transport/latency deviation.51 eligibility/234 scheduler remain teammates. Ticket4 mobile236
handoff uses current235/237 APIs/auth/duty/15minute expiry and typed routing contracts; no236
implementation here. No merge, deployment or Jira mutation; no parent/story Done claim.

Implemented11 October; refreshed12 October 2026. Owner: Trần Minh Huy.
Code ready;066 APPLIED by Huy2026-10-12; structural read-only verification PASS.
Rollback action verification PASS; race/live API/device verification PENDING.
Latest instruction: concurrency deferred, NOT PASSED. Guide Huy through minimal manual API
checks ONE STEP AT A TIME, then exact fixture cleanup. Do not execute any Supabase operation
or configured live API/startup on Huy's behalf in this phase, including read-only checks.
After available manual API checks and cleanup pass, publish only239 backend/mobile changes;
concurrency/device/routing/deployed latency remain explicitly pending, not publication blockers
that silently expand scope. Preserve the applied/structural/rollback evidence above.
Huy separately authorized agent066_verify_actions.sql on12 October. Reviewed installed fixture
trigger metadata (Auth profile creation and token ownership; no flagged external/dynamic call).
Executed the synthetic non-login behavior script, reached PASS and ROLLBACK; no provider call.
Covered participant/outsider access, UUID cardinality/conflicts, sequence pagination, lease/ack/
backoff/NO_DEVICE, expired lease recovery, rotated/dead-token cleanup, completed history/replay,
all inactive send states and immutable content. Follow-up READ ONLY counts: rollback Auth0,
profiles0,sessions0; race Auth0,profiles0,sessions0. No persistent fixtures left by this test.
This proves hosted single-transaction behavior, not concurrent races/JWT HTTP/phone delivery.
Update12 October: Huy reserved065 for a teammate and authorized agent read-only preflight.
DFOI-239 migration/scripts are now066; older handoff065 references are historical.
Agent ran066_preflight.sql and a read-only summary on drfamilyoi-db: PASS, incompatible_count0,
no custom chat triggers, no installed chat RPC/message_events, matching064 fingerprints/client
privilege guards. Query isolation READ COMMITTED; relevant role isolation overrides empty.
Existing columns and primary/foreign/TEXT constraints returned; no content/token data output.
That was preflight evidence only. Huy subsequently reported066 migration successful.
Under standing authorization for non-mutating checks, agent ran066_verify.sql plus064/063
verification in READ ONLY transactions: PASS. Additional metadata summary confirms both
wrappers INVOKER/private implementations DEFINER with empty search_path; RLS on all five
consultation tables; positive UNIQUE bigint sequence; both expected chat triggers; no unexpected
private client EXECUTE. All four064 predecessor body fingerprints match; request status constraint,
pending index and RPC ACLs intact; expiry boundary false/true/true; invalid session rows0.
No exception from066 sequence/counter/permission checks. This verifies installed structure and
current data invariants, not behavioral fixture races or JWT HTTP/provider/device integration.
Teammate065 source is absent locally and was not reviewed. Recheck after any teammate changes;
Dashboard exposed schemas and effective Data API request isolation remain operator checks.
Current backend HEAD137a77984ae4b518aba5b1db2ea2898dbd3a8fbd includes the published237
Firebase follow-up and original9afe2428c89e5060ad534c850387fe425e68d622 prerequisite;
mobile4e3040c327c3904fcc7b44566162525c087f8459, on codex/dfoi-237-consultation-decisions.
Earlier239 work was uncommitted here; see final verification/publication record above.
Preserve unrelated mobile pubspec.lock. No deployment/Jira change.
The working FcmClient reuses the published UNREGISTERED parser unchanged.239 adds retry
timing/OAuth error sanitization only; predecessor request-state notifications remain unchanged.
Latest shared handoff records local Firebase credential/OAuth/validate-only evidence. No
credential inspection or live provider call was performed by239 in this refresh. Read-only
Supabase checks are listed above.
That predecessor evidence establishes neither message-preview validation nor phone delivery.
Standing authorization now permits agent checks that do not change data/schema. Migration,
fixture writes including rollback-only tests, write-capable RPC/API checks, cleanup and jobs
remain Huy-manual unless separately authorized. The specifically authorized rollback action
test above made temporary writes only; no persistent agent fixtures/live API/provider execution.

## Actual API

Both endpoints use the existing authenticated Spring JWT gate and ApiResponse envelope.
POST `/api/v1/consultations/{id}/messages` body:

```json
{"id":"<client UUID retained across retries>","content":"exact text","messageType":"TEXT"}
```

messageType may be omitted; only TEXT is accepted. Content is nonblank, at most4000 Unicode
code points, contains no NUL, and is preserved exactly (no trimming). Server fills senderId
from JWT subject, sessionId from path, timestamp and sequence from the database.
200 success data is `{message,duplicate,session,serverNow}` on both creation and exact retry.
`message={id,sessionId,senderId,messageType,content,sequence,createdAt}`. Session is the existing
Session DTO; no token/outbox/private-note/EMR fields are returned.

GET `/api/v1/consultations/{id}/messages?after=0&limit=50` reads oldest-to-newest TEXT history,
including COMPLETED. limit1–100; omitted after starts at0. Empty/negative/timestamp/noncanonical
decimal cursors are invalid. An after greater than the session counter is invalid.
Data: `{items,nextAfter,hasMore,highWater,session,serverNow}`. sequence/nextAfter/highWater
are decimal strings (signed bigint range, precision safe for JavaScript).

Continue with nextAfter while hasMore. On the final/empty page retain nextAfter for incremental
polling. Restart at0 for full history on reopen. Dedupe by message UUID. **Only advance the
history cursor using GET nextAfter; never use a POST sequence or highWater as a consumed cursor.**
Otherwise a concurrent incoming message could be skipped. Store cursors per session.
Open/resume/reconnect/push refresh and 5second foreground polling are later mobile work.
Every response carries the operation's authoritative state; a state can change after response,
so the server rechecks new sends. 409/4013 requires a state refresh to disable input.

New errors:403/4012 `chat access denied` for foreign OR missing sessions/events;
409/4013 `session is not ACTIVE` for a new message;409/4014 `message UUID conflict`
for different sender/session/exact content. No conflicting row is disclosed.
Existing400/4001 validation,403/4007 account unavailable,502/4008 sanitized persistence errors
and bearer401 behavior remain. Predecessor request/decision errors are unchanged.
An exact retry after COMPLETED returns the existing message and current COMPLETED state;
it neither inserts a new message nor reactivates anything.

## Transaction and pagination contract

The existing ConsultationRepository routes four allowlisted chat operations to the new
service_role-only `public.consultation_chat_api(p_operation,p_actor,p_arguments)`;
all predecessor operations still use consultation_request_api unchanged.
Private chat_api is a DEFINER with empty search_path; public wrapper is INVOKER.
Anon/authenticated cannot invoke chat routines or read/write chat tables. Even service_role
has no direct chat/event/counter table privileges; access is through narrowly authorized RPC.
The dfoi_consultation schema must remain unexposed in API settings.

One send RPC transaction locks the participant session row, then a UUID advisory transaction
lock, checks idempotency/ACTIVE, inserts TEXT and its event. Exact duplicates do not allocate
a sequence/event. The UUID lock also serializes same UUID sent into different sessions.
Hash collisions only serialize unrelated work; full UUID/content equality decides identity.

A BEFORE INSERT trigger re-locks the same session and allocates a transactional per-session
counter; rollback rolls back the counter too. The next sender cannot allocate/commit a later
sequence before the previous sender commits. GET takes that same lock, then reads its counter
and history in later READ COMMITTED statements, so in-flight older allocations cannot fall
behind an observed cursor. This relies on the current PostgREST READ COMMITTED isolation;
Huy must verify the configured transaction isolation and races. Immutable fields cannot be
updated. Direct runtime deletion is revoked; trusted maintenance must preserve history/order.
Existing valid legacy TEXT rows are numbered once by(created_at,id), preserving tied history.
Unknown/null/foreign/non-TEXT/oversize/blank legacy messages abort migration; no conversion.
Existing custom chat triggers require review. Migration takes table locks during backfill.

DFOI-244 must change state under the same session row lock/transaction; an ordinary UPDATE
also takes that lock. This ticket provides simulated SQL state-race fixtures, no end endpoint.
No On-Duty gate is added to ACTIVE chat, no concurrency cap, payout, media or EMR access.

## Push and retry contract

Each newly saved message has one private message_events row keyed by message UUID, distinct
from request_events. After commit, the POST attempts to lease its own sender-owned event and
calls existing FcmClient/Notification. Sender name is capped100 characters, whitespace-normalized
preview120 characters; preview is sent to the recipient's device notification and may appear
on their lock screen. Event storage holds no preview/content; content is read from the message
only at authorized claim time. One token/account is the current external device contract.

Channel `consultation_messages`, string data:
`{type:CONSULTATION_MESSAGE,session_id,message_id,event_id:message_id,sequence,sender_id,
recipient_role:PATIENT|PHARMACIST,route_id:patient.consultationChat|pharmacist.consultationChat}`.
Clients create this Android channel, route all app lifecycle states, dedupe message_id/event_id
and fetch authorized state/history. This ticket does not implement the mobile dispatcher.

Claim records attempts/time, a random lease and token snapshot for2minutes. A matching,
unexpired lease may ack. SENT means provider accepted, not proof of device delivery.
NO_DEVICE and DEAD_TOKEN are terminal outcomes. Dead-token cleanup is compare-and-clear,
so a freshly rotated token is retained. UNREGISTERED FCM detail alone establishes a dead
token; generic400/404/invalid payload/project/config/unknown error remains retryable.
Shared FcmClient also sanitizes send/OAuth exceptions, preserving no provider body.

Provider failure acknowledges RETRY and releases the lease; database delay is exponential
60,120,240…seconds, capped at3600 plus0–29seconds jitter, and at least Retry-After when supplied.
Claim/ack failure or process crash leaves the2minute lease to expire. Replaying the **exact
sender/session/message/content POST** can retry a pending event after delay/lease expiry.
Finished events and live leases are not resent. No cron/background worker or GET side effect.
**If no exact POST retry occurs, a pending push is not autonomously retried.** Polling still
retrieves the saved message. NO_DEVICE does not replay old messages when a device later registers.
FCM accepted + lost ack can produce a duplicate push: physical exactly-once is not promised.
Unavailable credentials never fail a saved message response. HTTP/provider timeout latency
remains unmeasured and can exceed API/SRS targets; existing hosted8second DB timeouts unchanged.

## Isolated verification performed

12 October command:
`.\mvnw.cmd '-Dtest=Consultation*Test,SupabaseConsultationRepositoryTest,Fcm*Test,ReminderJobTest,FamilyControllerTest' test`:
77 tests PASS,0 failures/errors/skips (25 DFOI-239 checks +38 predecessor checks +14 family/reminder).
Tests use mocked JWT decoders/repositories/FCM,
stateful injected fake storage, and intercepted HTTP. No real Supabase/OAuth/FCM request.
Checks cover auth, unrelated403, inactive/UUID conflicts, exact retry through completion,
stable tied-timestamp sequence/cursor serialization, precision, validation, sanitized failure,
save-before-push, generic400/404 remaining RETRY (never DEAD_TOKEN), explicit UNREGISTERED
classification, provider failure, lease/no-device/dead-token/retry payload behavior and routing.
Chat ack-loss/reclaim can repeat physical push without failing a saved-message request; hosted
lease timing remains manual, not established by simulated reclaim.
Stateful fake behavior is a contract test, NOT evidence that hosted SQL enforces cardinality/locks.
The earlier11 October68-check result is historical; the current77 includes seven newly published
237 regressions and two added239 notification cases. No real provider or Supabase execution.

Migration + five manual SQL scripts now parse as65 top-level PostgreSQL statements and13 PLpgSQL
blocks, syntax only. Custom composite declarations were normalized to `record` only in the
catalog-free PLpgSQL parser input, not in saved SQL. SQL name/type resolution, triggers,
privileges, isolation and races require Huy's execution. No live assertions or coverage claim.

## Manual execution order — Huy only

Exact migration path: `C:\Users\LEGION\Downloads\drfamilyoi-mobile\migrations\066_consultation_chat.sql`.
All SQL files named below are in
`C:\Users\LEGION\Downloads\drfamilyoi-mobile\scripts\consultations`.
Execute each complete file separately as a trusted staging operator, not an app user.
Do not combine the preflight, migration and fixture scripts in one SQL Editor execution.
Preflight and structural verification now explicitly use READ ONLY transactions.
Fixture/action/race scripts WRITE test data even where the final transaction rolls back.

1. Inspect/backup disposable staging. Review auth/users triggers before synthetic fixtures.
   Verify063/064 are already applied; do NOT rerun them. Confirm dfoi_consultation is absent
   from Dashboard API exposed schemas. Check current Data API transaction isolation is
   READ COMMITTED (`show default_transaction_isolation;` and any authenticator/service_role
   role settings affecting it). No database timeout changes.
2. In mobile, run `scripts/consultations/066_preflight.sql`. Expected no exception,
   incompatible_count0, matching064 function fingerprints, no competing chat changes/triggers,
   no client privileges. Stop and share only sanitized metadata/count failures if different.
3. Optional tie-backfill verification on a separate staging copy BEFORE066: create two
   synthetic valid TEXT messages with the same created_at in a synthetic ACTIVE session,
   different UUIDs/senders. After066, GET must order those rows by their allocated1/2 sequence
   matching old(created_at,id). Track/clean the exact fixture identities/session manually.
   Do not edit real history or disable the installed066 immutable trigger to manufacture ties.
4. Apply `migrations/066_consultation_chat.sql` ONCE. Expected COMMIT; preserve063/064,
   AI tables and request outbox. Migration abort is transactional: ROLLBACK, inspect, no rerun
   over an already installed066. It requests PostgREST schema reload.
5. Run `066_verify.sql`, then predecessor `064_verify.sql`/`063_verify.sql`.
   Expected no exception, wrapper INVOKER/private DEFINER/empty search paths, expected grants,
   unique sequence constraints and counters. Retest client table/column/RPC denial.
6. Run `066_verify_actions.sql` on disposable staging. Expected PASS notice then ROLLBACK.
   It checks both participants/history, outsider403, UUID content/sender/session conflict,
   message/event cardinality, pagination/highWater/empty/future cursors, lease/ack/backoff,
   NO_DEVICE terminal behavior, expired lease reclaim/stale ack, dead-token rotation/cleanup,
   completion history/retry and every inactive send state. Unique invalid token strings exist
   only in synthetic rollback SQL; no provider is called and no real token is printed.
   On failure explicitly ROLLBACK. Verify no Auth/profile/session fixture remains using
   counts of the `dfoi239-rollback-` synthetic email marker (do not output account data).
7. Run race setup below, both-connection tests, and exact cleanup. Save only timing/status/
   cardinality summaries, no tokens/content/health data. No service starts from agent work.
8. Huy may start backend for manual real-JWT API checks after migration. For initial checks,
   use synthetic accounts with NO registered device tokens; preserve existing ignored credentials.
   Use synthetic approved pharmacist/patient and outsider accounts created via
   normal auth/approval flow. Create/accept a request through existing235/237 endpoints;
   accept On Duty, then go Off Duty and confirm both ACTIVE participants can still send.
   Never save credentials/JWTs in tracked scripts/docs or print them. With FCM configured later,
   use only backend environment credentials, not Flutter/docs. No Storage steps: TEXT only.

### Read-only cleanup evidence

Run after the rollback action script, and again after race cleanup. All counts must be0
once both fixture groups have been cleaned. During race tests, race counts are intentionally
nonzero; rollback counts must always return0 after ROLLBACK. No account/message contents output.

```sql
begin transaction read only;
select count(*) as rollback_auth from auth.users
  where email like 'dfoi239-rollback-%@example.invalid';
select count(*) as rollback_profiles from public.users
  where email like 'dfoi239-rollback-%@example.invalid';
select count(*) as rollback_sessions from public.consultation_sessions
  where topic in('DFOI239 rollback synthetic','DFOI239 rollback synthetic peer');
select count(*) as race_auth from auth.users
  where id in('23900000-0000-4000-8000-000000000001','23900000-0000-4000-8000-000000000002');
select count(*) as race_profiles from public.users
  where id in('23900000-0000-4000-8000-000000000001','23900000-0000-4000-8000-000000000002');
select count(*) as race_sessions from public.consultation_sessions
  where id in('23900000-0000-4000-8000-000000000011','23900000-0000-4000-8000-000000000012',
    '23900000-0000-4000-8000-000000000013','23900000-0000-4000-8000-000000000014');
commit;
```

### Failure handling and evidence to return

- Any preflight exception, incompatible_count>0, unexpected schema/trigger, or non-READ-COMMITTED
  Data API isolation: STOP before066. Share the exact sanitized error, metadata and counts.
  Do not edit/delete legacy messages, relax grants or rerun063/064 to force a pass.
- Migration error: issue `ROLLBACK;` on the same connection if a transaction remains open.
  Run read-only catalog checks to establish whether066 committed. If the transaction rolled
  back completely, correct the prepared file only after reviewing the failure, then repeat
  preflight. If installation committed or status is uncertain, do not blindly reapply066.
- Post-install verification failure: stop fixtures/API checks. Share the failing check.
  A committed migration needs a reviewed forward correction, not editing/reapplying the
  applied file or dropping its tables. Preserve existing history and predecessor APIs.
- Action fixture failure: explicitly ROLLBACK on that connection, then run cleanup counts.
  Nonzero rollback counts need investigation; do not use a broad delete to clear them.
- Race failure/timeout: ROLLBACK both connections, finish/close them, then use the guarded
  exact race cleanup. Do not increase hosted timeouts. Repeat from fresh setup only after
  identifying the failure; absent overlap is inconclusive, not a pass. Marker/collision
  cleanup errors require review, never removal of the guards.
- Missing RPC/schema-cache error after a committed066: first check wrapper name/grants and
  Data API configuration. Huy may manually issue `NOTIFY pgrst, 'reload schema';` (notification
  write) and retry the failed read. Do not reapply066 or expose the private schema.
- HTTP502, timeout or lost response: refresh history; retry the SAME message UUID/body.
  A failed response can follow a durable save. Never generate a new UUID to retry that send.
  Stop on unexpected auth/conflict/cardinality results and share status/code only.

Return: project/staging confirmation (no keys), preflight outputs,066 commit/result, structural
checks, action PASS/ROLLBACK and cleanup counts, and race overlap/status/sequence/cardinality
summaries. Then return API assertion results and exact fixture cleanup evidence. Never share
JWTs, passwords, service-account JSON, device tokens or health/message contents.

## Two-connection SQL races — Huy only, synthetic staging

For persistent connection setup, exact additional variants, cleanup evidence and the current
stage boundary, follow [the concurrency-stage guide](dfoi-239-concurrency-verification.md).
Wait for concurrency results and confirmed cleanup before advancing to live API checks.
Update: Huy subsequently deferred this stage and authorized moving to manual API guidance.
No concurrency result has been supplied; it remains pending. Earlier stage gate is superseded.

Run mobile `scripts/consultations/066_race_setup.sql` once. Non-login fixture actor is
`23900000-0000-4000-8000-000000000001`; peer ends in002. Session IDs11–14 below are exact
synthetic fixtures with marker checks. Open two SQL connections as a trusted staging operator.
Start connection B while A's3second sleep runs. The overlap must be observed; start promptly
and repeat with fresh reviewed fixtures if there was no overlap. Do not exceed hosted8second
timeouts or change timeout settings. All data below is synthetic. These direct trusted calls
model serialization, not real JWT authorization or the future244 end endpoint.

**State change wins, session11. Connection A:**

```sql
begin;
select id from public.consultation_sessions where id='23900000-0000-4000-8000-000000000011' for update;
select pg_sleep(3);
update public.consultation_sessions set status='COMPLETED',ended_at=clock_timestamp(),
  ended_by='23900000-0000-4000-8000-000000000001' where id='23900000-0000-4000-8000-000000000011';
commit;
```

**Connection B during sleep:**

```sql
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000001',
  '{"id":"23900000-0000-4000-8000-000000000011","messageId":"23900000-0000-4000-8000-000000000021","content":"Synthetic close-first"}')->>'code' result_code;
select count(*) saved from public.chat_messages where session_id='23900000-0000-4000-8000-000000000011';
```

Expected waits for A, result4013, saved0 and no event.

**Send wins, session12. Connection A:**

```sql
begin;
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000001',
  '{"id":"23900000-0000-4000-8000-000000000012","messageId":"23900000-0000-4000-8000-000000000022","content":"Synthetic send-first"}')->>'code' result_code;
select pg_sleep(3);
commit;
```

**Connection B during sleep:**

```sql
begin;
update public.consultation_sessions set status='COMPLETED',ended_at=clock_timestamp(),
  ended_by='23900000-0000-4000-8000-000000000002' where id='23900000-0000-4000-8000-000000000012';
commit;
select public.consultation_chat_api('message_history','23900000-0000-4000-8000-000000000002',
  '{"id":"23900000-0000-4000-8000-000000000012"}')->'data'->'session'->>'status' session_state;
select count(*) saved from public.chat_messages where session_id='23900000-0000-4000-8000-000000000012';
```

Expected A0, B waits, COMPLETED, saved1/event1. New UUID send now4013; exact old UUID/content
retry0/duplicate true; both participants can read the one preserved message.

**Commit ordering, session13. Connection A:**

```sql
begin;
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000001',
  '{"id":"23900000-0000-4000-8000-000000000013","messageId":"23900000-0000-4000-8000-000000000023","content":"Synthetic sequence one"}')->'data'->'message'->>'sequence' sequence;
select pg_sleep(3);
commit;
```

**Connection B during sleep:**

```sql
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000002',
  '{"id":"23900000-0000-4000-8000-000000000013","messageId":"23900000-0000-4000-8000-000000000024","content":"Synthetic sequence two"}')->'data'->'message'->>'sequence' sequence;
select public.consultation_chat_api('message_history','23900000-0000-4000-8000-000000000001',
  '{"id":"23900000-0000-4000-8000-000000000013","after":"0","limit":1}')->'data'->>'nextAfter' next_after;
select public.consultation_chat_api('message_history','23900000-0000-4000-8000-000000000001',
  '{"id":"23900000-0000-4000-8000-000000000013","after":"1","limit":1}')->'data'->>'nextAfter' next_after;
```

Expected A sequence1; B blocked until A commits then sequence2, pages nextAfter1/2.
Also test A ROLLBACK rather than COMMIT on fresh setup: B gets sequence1, no phantom gap.
A simultaneous GET before A commits must wait then return its committed message; it must not
observe a higher cursor while omitting an earlier commit.

**Concurrent identical retry, session14. Connection A:**

```sql
begin;
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000001',
  '{"id":"23900000-0000-4000-8000-000000000014","messageId":"23900000-0000-4000-8000-000000000025","content":"Synthetic UUID retry"}')->'data'->>'duplicate' duplicate;
select pg_sleep(3);
commit;
```

**Connection B during sleep:**

```sql
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000001',
  '{"id":"23900000-0000-4000-8000-000000000014","messageId":"23900000-0000-4000-8000-000000000025","content":"Synthetic UUID retry"}')->'data'->>'duplicate' duplicate;
select count(*) saved from public.chat_messages where session_id='23900000-0000-4000-8000-000000000014';
select count(*) events from dfoi_consultation.message_events where message_id='23900000-0000-4000-8000-000000000025';
```

Expected false/true, saved1/events1. Repeat on fresh setup with B changed content or peer
sender:4014, original remains. Repeat cross-session same UUID (e.g. B session13 while A
session14): UUID advisory lock must wait, then4014, no foreign content in response.

After both connections finish/rollback, run `066_race_cleanup.sql`; expected fixture Auth/session
counts0 and also verify profile counts0. It refuses identity/session marker mismatch.
Do not run rollback/cleanup against other users or alter database timeouts.

## Manual HTTP reproduction and pending device checklist

With synthetic real JWTs, POST exact same UUID/body twice200 (duplicate false/true), changed
content or sender/session409/4014; outsider GET/POST403/4012; no token in response. Page
limit1 from after0 until hasMore false, then send concurrently and fetch from nextAfter;
verify every UUID exactly once and preserved history on reopen/restart.
Use state fixtures above for inactive rejection and completion history until244 exists;
then rerun actual send/end endpoint races. Direct authenticated chat table/RPC access must fail.

Review `scripts/consultations/manual-chat-check.ps1` BEFORE manually executing it. It performs
live API calls and requires an ACTIVE synthetic session created with topic exactly
`DFOI239 manual HTTP fixture`, both participant JWTs and an outsider JWT. It prompts for them
hidden, retains them in memory only and prints assertion counts rather than response bodies.
From the backend folder, Huy only:

```powershell
.\scripts\consultations\manual-chat-check.ps1 -BaseUrl 'http://localhost:8080' -SessionId '<synthetic ACTIVE session UUID>'
```

Expected PASS count (depends on fixture history size), one new saved TEXT/event and duplicate
retry, conflict/outsider/history assertions passed. It leaves the synthetic session/message
for Huy's exact fixture cleanup; it does not create or delete login accounts. Stop backend,
revoke fixture login sessions, delete exact test accounts/data and verify zero fixture counts
when finished. This script was parsed locally only, never executed by the agent.

HTTP check classifications (all Huy-run, after SQL verification):

| Check | Writes test data? | Expected |
|---|---|---|
| Account creation/login, pharmacist approval/duty, request/create/accept setup | YES: Auth/profile/session/request-event state | ACTIVE session with exact script topic marker; no device token |
| Participant GET history; outsider/missing GET; invalid cursor/limit | NO chat data writes |200 ordered string cursors;403/4012 denied;400/4001 invalid input |
| Missing/invalid JWT | No successful chat writes |401; no private data |
| New participant POST, including pharmacist while Off Duty in ACTIVE | YES: message/counter/event; notification attempt |200,duplicate false, authenticated sender |
| Exact POST replay | YES possible: event lease/outcome/token cleanup; no new message/event |200,duplicate true, same id/sequence |
| Changed content/sender/session for same UUID, outsider POST, invalid TEXT body | Intended rejection; treat POST as a write-capable test |409/4014,403/4012,400/4001 respectively; no extra message/event |
| Synthetic completion/state changes; new POST vs exact replay afterward | YES: fixture session state and possible event retry |New409/4013; replay200/current COMPLETED; history200 |
| Fixture logout/revoke/delete/cleanup | YES: deletes/revokes only exact synthetic fixtures |Fixture counts0; unrelated data retained |

The provided script covers first save/replay/content+sender conflict/outsider/history/empty
cursor. Missing JWT, invalid-body/cursor, cross-session conflict, both-direction sends,
Off-Duty ACTIVE behavior, completion and concurrent HTTP sends require separate manual
checks. SQL action/race fixtures establish database behavior only; they do not replace JWT
HTTP checks. Until244 exists, mark actual end-endpoint integration pending and use explicitly
labelled synthetic state changes. Do not test teammate51/234 by implementing them.

For a manually recorded HTTP message UUID, Huy can run this read-only evidence query. Replace
the placeholder with that exact synthetic UUID; never select content or token snapshots.
Expected saved_messages1/events1 after any number of exact retries. With a recipient having
no registered device, terminal_outcome NO_DEVICE is expected when claim/ack succeeds;
null/RETRY requires failure/lease investigation and is not a delivery pass.

```sql
begin transaction read only;
select count(*) as saved_messages from public.chat_messages
  where id='<synthetic message UUID>'::uuid;
select count(*) as events from dfoi_consultation.message_events
  where message_id='<synthetic message UUID>'::uuid;
select outcome as terminal_outcome,attempts from dfoi_consultation.message_events
  where message_id='<synthetic message UUID>'::uuid;
commit;
```

### Publication and ticket4 handoff gate

After Huy supplies the available database and API evidence, finalize the shared contract/status
with actual migration result, test counts and remaining pending gates. Commit/push only the
listed239 backend source/tests/docs/script and mobile066 files/README in their own repositories,
using verified current branches; exclude unrelated pubspec.lock and all ignored credentials.
Record full new commit hashes and push results afterward, never prospective hashes.
No merge, deploy or Jira change. Shared handoff records live outside these Git repositories.

Ticket4 DFOI-236 consumes235/237 request/directory/cancel/state APIs, server15minute expiry,
On-Duty acceptance and account/duty errors. It implements the patient list/request screen,
shared authenticated DTO/repository and lifecycle notification routing foundation in mobile,
without direct consultation-table access, subscriptions or expiry scheduling. Reuse the
existing CONSULTATION_STATE routing and preserve the distinct239 CONSULTATION_MESSAGE
channel/payload for240/241; dedupe event/message identity and fetch authorized state.
Chat cursor advancement must use GET nextAfter only. Real chat destination depends on240;
expose a typed integration point and keep routing/device verification pending until integrated.
Latest shared contracts supersede old ticket4 prompt assumptions about dev/059 or unresolved
Off-Duty acceptance. Ticket4 must verify published commit/migration evidence before starting.

Verify missing token saves with NO_DEVICE. With mock provider/manual safe staging harness,
verify throw-after-save200 and RETRY; exact retry before backoff produces no new attempt,
after backoff claims again; expired/stale lease cannot ack. DEAD_TOKEN compare-and-clear
must retain a newly rotated token. Do not place a fake FCM token into a live push-enabled account.

When teammate credentials and mobile240/241 are ready, verify actual sender/preview, separate
Android channel, foreground/background/terminated tap routing for both roles and deduplication.
Record timestamps at durable save, FCM accept, receipt, fetch and UI render on both devices,
including fallback polling/reconnect/cold host. Report observed end-to-end latency; a5second
timer proves neither Jira <=5second nor SRS CR-04 <1second. Approved FCM+poll transport
deviates from CR-04 WebSocket/Realtime/<1second requirement; no compliance claim.

External51 eligibility/234 schedule are separate gates, not implemented here. Parent48/49 and
remote Jira remain unchanged. No storage/media verification applies. Code-ready does not mean
live-verified, deployed or parent-Done.

## Changed-file manifest

Backend main source (under src/main/java/com/dfoi/drfamilyoi):

- controller/ConsultationChatController.java, controller/ConsultationExceptionHandler.java
- service/ConsultationChatService.java, service/ConsultationChatNotificationService.java
- dto/request/ConsultationMessageRequest.java, dto/response/ConsultationChatDtos.java
- consultation/SupabaseConsultationRepository.java, jobs/FcmClient.java

Backend isolated tests (under src/test/java/com/dfoi/drfamilyoi):

- controller/ConsultationChatControllerTest.java
- service/ConsultationChatServiceTest.java, service/ConsultationChatNotificationServiceTest.java
- jobs/FcmClientErrorTest.java, consultation/SupabaseConsultationRepositoryTest.java

Backend README.md, this runbook, docs/dfoi-239-concurrency-verification.md,
scripts/consultations/manual-chat-check.ps1.
Mobile README.md, migrations/066_consultation_chat.sql and scripts/consultations/
066_preflight.sql,066_verify.sql,066_verify_actions.sql,066_race_setup.sql,066_race_cleanup.sql.
Shared IMPLEMENTATION-CONTRACT.md,IMPLEMENTATION-STATUS.md, project memory/workload updated.
No Flutter production/model/frontend edits;063/064 and existing mobile pubspec.lock untouched.

## Official references reviewed

- [PostgreSQL row/advisory locking](https://www.postgresql.org/docs/current/explicit-locking.html)
  supports the shared session lock/transaction design; hosted semantics remain manually verified.
- [Supabase database functions](https://supabase.com/docs/guides/database/functions)
  informed pinned search paths and explicit restricted function grants.
- [Firebase HTTP v1 error codes](https://firebase.google.com/docs/cloud-messaging/error-codes)
  distinguishes UNREGISTERED from payload errors and describes Retry-After/backoff handling.
- [Supabase changelog](https://supabase.com/changelog.md) reviewed for relevant API changes;
  this does not inspect or certify the hosted project's schema/configuration.
