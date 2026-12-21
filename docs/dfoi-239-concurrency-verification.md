# DFOI-239 — manual concurrency stage

**DEFERRED by Huy; concurrency PENDING, not passed.** Latest instruction permits moving to
manual API checks without these races. Preserve this guide for later; do not execute it now.
The earlier wait-for-concurrency gate below is historical and superseded. After available
manual API checks/cleanup, publish scoped239 work while retaining this pending verification.

Prepared12 October2026. Huy runs every operation in this guide. Agent prepared SQL only.
Migration066 APPLIED by Huy; authorized structural066/064/063 verification and rollback action
assertions PASS. This stage tests concurrent hosted SQL, not live JWT HTTP or later244 endpoints.
All fixture setup, sends, state changes and cleanup below WRITE synthetic test data.
No passwords/device tokens/real accounts/provider calls are required in these fixtures.
Phone delivery/mobile routing/deployed latency remain PENDING. Do not reapply066.

## Maintain two independent connections

Use two persistent database-client connections to the SAME project/database, as the trusted
operator that can create/clean these fixtures. Get actual host/port/database/user from Supabase
Dashboard > Connect. Choose Direct connection or Session pooler (IPv4-compatible), not Transaction
pooler for this guide. Do not guess the pooler host/username. Use SSL.

With psql installed, open TWO PowerShell windows. In EACH window, replace HOST/PORT/USER with
Dashboard connection fields and run (do not put the password in this command):

```powershell
psql "host=HOST port=PORT dbname=postgres user=USER sslmode=require" -W -X
```

Enter the database password only at the hidden prompt; never send it to the agent. Keep both
psql processes open. Label windows A and B. In EACH psql window:

```text
\set ON_ERROR_STOP on
\timing on
\pset pager off
```

Then run in EACH:

```sql
select pg_backend_pid() as connection_id,
       current_database() as database_name,
       current_setting('transaction_isolation') as isolation;
```

The IDs must differ, database must match and isolation must be read committed. Repeat the query
in each: each connection should retain its own ID. In a GUI client, explicitly create two
separate connection sessions and enable automatic commit for statements outside BEGIN/COMMIT;
do not assume two SQL tabs mean separate connections. Verify with the same query.
Dashboard SQL Editor tabs are not a reliable way to demonstrate persistent independent sessions;
use a database client for this stage. If psql is missing, use an installed GUI client configured
with those same Dashboard fields, or install the PostgreSQL command-line client before proceeding.
Do not change server isolation/statement/lock timeout settings to make a test pass.

## Fixture setup and execution rhythm

Run the complete file ONCE in connection A:

```text
C:\Users\LEGION\Downloads\drfamilyoi-mobile\scripts\consultations\066_race_setup.sql
```

psql users can execute it using:

```text
\i 'C:/Users/LEGION/Downloads/drfamilyoi-mobile/scripts/consultations/066_race_setup.sql'
```

Expected COMMIT, two non-login Auth users/profiles, four ACTIVE sessions11–14, no device tokens,
no initial chat messages/events/counters. ID collision or token-safety errors mean STOP; do not
remove the guards. Setup is not idempotent and must not be rerun over existing fixtures.

Preload the A/B blocks for a test in their respective windows. Run A's WHOLE block, then run B's
WHOLE block immediately while A is sleeping. A holds the relevant lock for3seconds. B should
remain running until A finishes. Do not run A to completion before starting B. Record B elapsed
time and observed overlap; exact milliseconds are not fixed. Without overlap a result is
inconclusive. Return only status/sequence/count/timing results, no credentials or response bodies.

For stronger evidence with these TWO connections: after A's SQL finishes and B returns, the
observed B wait is useful but not by itself proof of the lock type. If you can safely use a THIRD
read-only connection during overlap, pg_blocking_pids(B_PID) should include A_PID. This third
observer is optional and must not delay the races beyond existing timeouts.

```sql
select pg_blocking_pids(12345) as blocking_connections;
```

Replace12345 with B's observed connection ID. Do not paste it unchanged.

Run the four core tests below ONCE using their separate sessions; no reset between them.
After test4, run the cleanup/reset instructions before EACH additional variant.

## Four core tests (exact SQL)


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

After both finish, confirm no event in A:

```sql
select count(*) as events from dfoi_consultation.message_events
 where message_id='23900000-0000-4000-8000-000000000021';
```

Expected0.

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

After both finish, run these additional checks in A:

```sql
select count(*) as events from dfoi_consultation.message_events
 where message_id='23900000-0000-4000-8000-000000000022';
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000001',
 '{"id":"23900000-0000-4000-8000-000000000012","messageId":"23900000-0000-4000-8000-000000000026","content":"Synthetic blocked after completion"}')->>'code' as new_send_code;
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000001',
 '{"id":"23900000-0000-4000-8000-000000000012","messageId":"23900000-0000-4000-8000-000000000022","content":"Synthetic send-first"}')->'data'->>'duplicate' as exact_retry;
```

Expected1,4013,true. Exact replay does not create another message/event.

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

## Additional variants — fresh fixture setup before EACH

After finishing the four core tests, run guarded cleanup, confirm all counts0, then setup again.
Repeat that cleanup/setup cycle before every variant below. Keep the same two connections open
but ensure no transaction remains open. This prevents prior messages/states changing expectations.

### Variant5 — rollback must not consume a sequence

**A (complete block):**

```sql
begin;
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000001',
 '{"id":"23900000-0000-4000-8000-000000000013","messageId":"23900000-0000-4000-8000-000000000023","content":"Synthetic sequence one"}')->'data'->'message'->>'sequence' as sequence;
select pg_sleep(3);
rollback;
```

**B during A's sleep (complete block):**

```sql
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000002',
 '{"id":"23900000-0000-4000-8000-000000000013","messageId":"23900000-0000-4000-8000-000000000024","content":"Synthetic sequence two"}')->'data'->'message'->>'sequence' as sequence;
```

Expected A sees temporary sequence1, B waits then receives sequence1, not2.
After B's send:

```sql
select count(*) as saved from public.chat_messages
 where session_id='23900000-0000-4000-8000-000000000013';
select public.consultation_chat_api('message_history','23900000-0000-4000-8000-000000000001',
 '{"id":"23900000-0000-4000-8000-000000000013","after":"0","limit":1}')->'data'->>'nextAfter' as next_after;
```

Expected saved1,nextAfter1; only B's message remains. Cleanup then setup again.

### Variant6 — history waits for the in-flight send

Use session13 A's original COMMIT block. During its sleep, run ONLY this in B (no B send):

```sql
select public.consultation_chat_api('message_history','23900000-0000-4000-8000-000000000002',
 '{"id":"23900000-0000-4000-8000-000000000013","after":"0","limit":1}')->'data' as history;
```

Only synthetic content is returned here. Expected B waits, then one item for message23 with
sequence1,nextAfter1,highWater1,hasMore false. It must not return an empty page with cursor1.
Cleanup then setup again.

### Variants7–9 — concurrent UUID conflicts

For EACH row below, start from fresh setup, run session14 A's original block, and run the
listed B call during A's sleep. Expected B waits then code4014, without conflicting message
content in the error. Afterwards message/event cardinality for A's UUID stays1/1. Cleanup
before the next row. These are THREE independent tests, not sequential calls in one fixture.

**Variant7, changed content — B:**

```sql
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000001',
 '{"id":"23900000-0000-4000-8000-000000000014","messageId":"23900000-0000-4000-8000-000000000025","content":"Synthetic changed UUID text"}')->>'code' as result_code;
```

**Variant8, different sender — B:**

```sql
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000002',
 '{"id":"23900000-0000-4000-8000-000000000014","messageId":"23900000-0000-4000-8000-000000000025","content":"Synthetic UUID retry"}')->>'code' as result_code;
```

**Variant9, different session — B:**

```sql
select public.consultation_chat_api('send_message','23900000-0000-4000-8000-000000000001',
 '{"id":"23900000-0000-4000-8000-000000000013","messageId":"23900000-0000-4000-8000-000000000025","content":"Synthetic UUID retry"}')->>'code' as result_code;
```

Check after EACH variant:

```sql
select count(*) as saved from public.chat_messages
 where id='23900000-0000-4000-8000-000000000025';
select count(*) as events from dfoi_consultation.message_events
 where message_id='23900000-0000-4000-8000-000000000025';
select count(*) as cross_session_saved from public.chat_messages
 where session_id='23900000-0000-4000-8000-000000000013';
```

Expected1,1,0. Variant9 exercises the UUID advisory lock across different session row locks.

## Final cleanup and failure recovery

After both connections have finished, explicitly issue ROLLBACK in EACH if its transaction is
open or failed. Outside a transaction the warning is harmless. Keep both connections idle,
then run the entire guarded cleanup file in A. For psql:

```text
\i 'C:/Users/LEGION/Downloads/drfamilyoi-mobile/scripts/consultations/066_race_cleanup.sql'
```

Exact path:
`C:\Users\LEGION\Downloads\drfamilyoi-mobile\scripts\consultations\066_race_cleanup.sql`.
Expected COMMIT and remaining fixture Auth/session counts0. Verify profiles too:

```sql
begin transaction read only;
select count(*) as remaining_profiles from public.users
 where id in('23900000-0000-4000-8000-000000000001','23900000-0000-4000-8000-000000000002');
select count(*) as remaining_messages from public.chat_messages
 where session_id in('23900000-0000-4000-8000-000000000011','23900000-0000-4000-8000-000000000012',
 '23900000-0000-4000-8000-000000000013','23900000-0000-4000-8000-000000000014');
select count(*) as remaining_counters from dfoi_consultation.message_counters
 where session_id in('23900000-0000-4000-8000-000000000011','23900000-0000-4000-8000-000000000012',
 '23900000-0000-4000-8000-000000000013','23900000-0000-4000-8000-000000000014');
select count(*) as remaining_events from dfoi_consultation.message_events
 where message_id in('23900000-0000-4000-8000-000000000021','23900000-0000-4000-8000-000000000022',
 '23900000-0000-4000-8000-000000000023','23900000-0000-4000-8000-000000000024','23900000-0000-4000-8000-000000000025');
commit;
```

ALL counts must be0. Run this cleanup after EVERY reset and at the end, including failed runs.
If there is a timeout/unexpected result, ROLLBACK both connections, cleanup guarded fixtures,
record the error and stop. If collision/identity/session guards fail, preserve those rows and
share the error; never remove guards or use a broad delete. Do not rerun migrations or alter
server timeout settings. If overlap was missed, cleanup/setup fresh before repeating the test.

## Evidence to return before the API stage

- Connection A/B distinct stable IDs, same database, READ COMMITTED.
- Setup successful; tests1–9: A/B scalar results, cardinalities and observed blocking/timing.
- Any missed-overlap, timeout or error, labelled inconclusive/failure rather than PASS.
- Final cleanup COMMIT; Auth/session/profile/message/counter/event counts all0.

Agent will wait for these results and confirmed cleanup before live API instructions. API
fixtures and POSTs can write test data and notification state and will be labelled separately.
After available SQL/API checks pass, publish only239 backend code/tests/docs/scripts and mobile
migration/verification files, preserving unrelated changes and credentials; record actual
branches/commit hashes. No merge/deploy/Jira changes. Phone/routing/deployed latency pending.

References: [Supabase connection modes](https://supabase.com/docs/guides/database/connecting-to-postgres),
[PostgreSQL psql](https://www.postgresql.org/docs/current/app-psql.html).
