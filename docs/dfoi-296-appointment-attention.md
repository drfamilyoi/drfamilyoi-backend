# Appointment reminders and consultation tab alerts

This branch contains the implementation; deployment and device acceptance remain pending. The initial074 referenced a nonexistent expires_at column on consultation_sessions. The current074 uses the existing created_at/request_expired helper. If you applied the initial074, rerun the current file; it safely replaces the function without deleting data. The offline fixture now matches the actual session schema.

## Behavior

- At the scheduled appointment **start time** (not the five-minute early join time), both participants receive `BOOKING_DUE` through the existing `bookings` FCM channel. It is a notification payload, so an app background handler is not required for the OS tray. Tap routing preserves the recipient role: patient S51, pharmacist p47. Cold-launch booking taps wait up to60s for navigation/auth restoration; due reminders carry the recipient ID and are discarded for a different signed-in account.
- A protected external job runs every minute; normal reminder dispatch is within that scheduler interval plus server/provider latency. This is not an exact-second alarm. The backend must be reachable, the accounts must have current push tokens, and OS notification permission must be granted.
- Patient **Dược sĩ** shows a red `!` for due confirmed appointments. Pharmacist **Ca trực** and **Hàng đợi** show it for due appointments, pending text requests and active text consultations needing attention.
- Navigating to a tab never clears an alert. A visible chat room acknowledges only a successfully loaded message cursor. Both participants must have entered the actual appointment room to clear its alert. Both must have loaded a new patient message to clear the pharmacist message alert. Subsequent messages raise it again. Hidden rooms and failed history requests do not acknowledge messages.
- State is stored server-side and restored after relaunch; there is no client-only dismissal flag. Account switches clear cached badges; failed reads preserve the current account's badge. Closed/expired/cancelled consultations are not actionable alerts.
- Reminder delivery uses independent per-recipient leases and retry backoff. A provider failure does not permanently consume the notification. Provider success followed by a crash before acknowledgement can produce another delivery: no exactly-once FCM claim.

## Manual activation

Workspace `AGENTS.md` requires Huy to execute schema/function/cron changes. The agent has **not** applied these files to Supabase.

1. In Supabase SQL Editor run [074_consultation_attention.sql](https://github.com/drfamilyoi/drfamilyoi-mobile/blob/overhaul-fix-dfoi-296/migrations/074_consultation_attention.sql). This adds two private tables and one service-role-only RPC; existing booking/chat RPCs are unchanged. Restart the local backend and rebuild the mobile app for local testing.
2. After deploying the backend containing `/jobs/bookings/due`, run [075_consultation_attention_cron.sql](https://github.com/drfamilyoi/drfamilyoi-mobile/blob/overhaul-fix-dfoi-296/migrations/075_consultation_attention_cron.sql). It clones the existing booking expiry job's protected URL/header, changes only the endpoint, and schedules a separate minute job without displaying the secret. If the existing job uses a wrapper rather than a literal endpoint, the script fails closed; configure a protected minute job manually instead. Do not change the existing expiry schedule.
3. Verify the deployment without printing cron command bodies/tokens:

```sql
begin read only;
select to_regclass('dfoi_consultation.room_receipts'),
       to_regclass('dfoi_consultation.booking_due_notifications');
select has_function_privilege('anon','public.consultation_attention_api(text,uuid,jsonb)','execute') as anon_must_be_false,
       has_function_privilege('authenticated','public.consultation_attention_api(text,uuid,jsonb)','execute') as authenticated_must_be_false,
       has_function_privilege('service_role','public.consultation_attention_api(text,uuid,jsonb)','execute') as service_must_be_true;
select jobname,schedule,active from cron.job where jobname='bookings-due';
commit;
```

For a local manual notification check before deployment, use the new endpoint with the same `X-Cron-Secret` used by `/jobs/bookings/expiry`. This sends real pushes to due confirmed bookings; only invoke it when the intended test bookings are ready. Do not paste secrets into chat or documentation. Local tests cannot be driven by the remote cron unless its backend target is reachable and updated.

## Verification performed

- Backend: 27 tests PASS across attention (8), booking (9) and chat (10) controller/service checks. Includes anonymous/outsider refusal, JWT actor binding, cursor overflow, cron authentication, two role-aware notification payloads, independent failure outcomes and empty claims.
- Offline disposable PostgreSQL: 37 assertions PASS, using the exact SQL file against PGlite with minimal dependency tables. Includes idempotent installation, no early dispatch, two recipients, leases/backoff, wrong lease rejection, both-party entry, cursor monotonicity, new-message re-alert, own outgoing-message exclusion, expired pending requests, terminal states and grants/RLS. This is not a claim of live Supabase migration acceptance or concurrent multi-instance verification.
- Mobile: final publication check209 scoped consultation/chat/booking/navigation/cache tests PASS; new tests cover server-relative badge timing, no dismissal on tab taps, outage retention, account fencing, role-specific notification tap routing, and visible-room cursor acknowledgements. Narrow-layout render reviewed at 360px and 1.3 text scale using a local substitute label font; production typography is unchanged.

Offline SQL test: install `@electric-sql/pglite` in an ignored tools directory, then run `node scripts/consultations/attention_sql_test.mjs <file:// path to its dist/index.js>`. It never uses Supabase credentials or live data.

## Phone acceptance still required

1. With a confirmed appointment about to start, background/close both apps normally. Confirm both receive the due notification and tapping opens the correct booking area for each role.
2. Repeat with both apps foregrounded: patient Dược sĩ and pharmacist Ca trực/Hàng đợi show `!` at the scheduled start.
3. Enter the room on one phone: badge remains. Enter on the other: it clears on the next server refresh (normally within five seconds).
4. Send a patient message while the pharmacist is elsewhere: both pharmacist tabs show `!`. Merely switching tabs does not clear it. Both rooms loading that message clears it; another patient message raises it again.
5. Relaunch/sign out/switch accounts: alerts restore only for their owning account. Confirm expired/rejected requests and completed/cancelled bookings do not leave stale badges.

Existing DFOI-296 retry fixtures remain retained for these checks. No real user data was changed and no new live fixture was created by this implementation.
