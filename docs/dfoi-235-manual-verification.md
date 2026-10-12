# DFOI-235 manual deployment and verification

Prepared 2026-10-11. Initial execution was Huy-only. Huy subsequently explicitly authorized SQL verification,
temporary accounts, and local backend/live integration tests. Authorized results are recorded below.
Deployment, schema changes and external schedule provisioning were not part of that follow-up.
Use disposable accounts/test environment. Do not paste tokens, notes, FCM tokens or health data into evidence/chat.

## Changed files

Backend source:
- `config/ConsultationConfig.java`: single eligibility seam with default fail closed and explicit development-only opt-in.
- `consultation/ConsultationRepository.java`, `SupabaseConsultationRepository.java`, `ConsultationEligibility.java`, `ConsultationFailure.java`.
- `controller/ConsultationController.java`, `ConsultationExceptionHandler.java`, `ConsultationJobController.java`.
- `service/ConsultationRequestService.java`, `ConsultationNotificationService.java`.
- `dto/request/ConsultationRequest.java`, `dto/response/ConsultationDtos.java`.
- `src/main/resources/application.yaml`: `consultations.allow-in-dev` default false.
- Five matching test files under config/consultation/controller/service; backend README link.

Mobile:
- `migrations/063_consultation_request_api.sql` (number 063 explicitly requested by Huy).
- `scripts/consultations/063_preflight.sql`, `063_verify.sql`, `063_verify_actions.sql`.
- README migration status/link only; no Flutter/generated-model changes. Existing pubspec.lock preserved.

Shared actual contract/status, project memory and Jira workload updated; no remote Jira mutation/commit/push/deploy.

## Isolated checks already run

Follow-up manual helper: `scripts/consultations/manual-api-check.ps1` (PowerShell7).
Huy starts the local dev backend, then runs it in a second terminal. It prompts for public project URL/publishable key,
approved On-Duty test pharmacist UUID, test patient email and hidden password; obtains its own patient JWT without displaying it.
It performs basic auth/validation/directory/create/own-read/cancel/repeat-cancel checks and prints status-only evidence.
It creates ONE persistent consultation fixture and cancels it; notifications may be sent. It does not delete the fixture.
Not executed by the agent; only offline PowerShell syntax parsed. This helper does not replace later ownership/ACL/race/expiry/device tests.
Password auth interface: [official Supabase Auth OpenAPI](https://github.com/supabase/auth/blob/master/openapi.yaml).

Huy local startup (PowerShell7, terminal1; use disposable test accounts/project):

```powershell
cd C:\Users\LEGION\Downloads\drfamilyoi-backend
$env:SUPABASE_URL = Read-Host 'Supabase project URL'
$env:SUPABASE_PUBLISHABLE_KEY = Read-Host 'Supabase publishable/anon key'
$env:SUPABASE_SECRET_KEY = [System.Net.NetworkCredential]::new('', (Read-Host 'Backend Supabase secret key (hidden)' -AsSecureString)).Password
$env:PORT = '8080'
$env:SPRING_PROFILES_ACTIVE = 'dev'
$env:CONSULTATION_ALLOW_IN_DEV = 'true'
.\mvnw.cmd spring-boot:run
```

After the server reports Started, leave terminal1 open. In a second PowerShell7 terminal:

```powershell
cd C:\Users\LEGION\Downloads\drfamilyoi-backend
pwsh -File .\scripts\consultations\manual-api-check.ps1
```

This explicitly enables the temporary eligibility stub only for local dev testing; do not use these profile/allow flags in production.
Use an existing email/password test patient. Google-only or MFA-required accounts need a valid test JWT flow instead and are not handled by this helper.
FCM credentials are optional for these basic API tests: creation must still succeed without them, but physical push is then unverified.
Provide only PASS lines/HTTP status/feature error code as results, never passwords, keys, JWTs or raw response bodies.

From backend: `./mvnw.cmd -q -DskipTests compile` passed.
`./mvnw.cmd -q '-Dtest=*Consultation*Test' test` passed: 21 tests, zero failures/errors.
MVC slice replaces JWT decoder, RPC repository, eligibility and notifications. Adapter test intercepts HTTP with MockRestServiceServer.
Notification tests replace FCM. No whole-app startup, real Auth/JWKS, Supabase or provider call.
Fake-time test verifies PENDING one nanosecond before / EXPIRED at deadline API contract; actual SQL microsecond boundary is manual below.
Static parser accepted53 SQL statements/four PL/pgSQL blocks; it does not execute/resolve relations or certify grants.
No coverage/throughput/live latency claim. Git whitespace checks pass.

## Required execution order and expected evidence

1. Huy opens mobile `scripts/consultations/063_preflight.sql` in Supabase SQL Editor and runs it.
   Expected incompatible_rows=0; inspect actual schema, columns, CHECKs, role values, linked approval profiles, policy/routine ACLs.
   New `accepted_at/ended_by/request_note` and `dfoi_consultation` schema/RPC should be absent on first apply.
   WAITING/null/unassigned/equal-participant/missing-timestamp rows cause a mandatory stop.
   Do not delete/map/archive these rows by assumption: supply aggregate findings and decide an explicit remediation plan.
   Also stop on already-installed063 objects or conflicting hosted constraints; do not replay the file blindly.
   Review client-callable definer functions/indirect wrappers, views and hosted exposed schemas; no bypass to consultation data is acceptable.
   Creation assumes role names PATIENT/USER/HOST/MEMBER and actual approval linkage; report conflicting foundations rather than inventing schema.

2. After clean/reviewed preflight, Huy runs **only** `migrations/063_consultation_request_api.sql` as the normal migration owner
   (SQL Editor postgres), retaining its BEGIN/COMMIT. Never draft005. Expected COMMIT and its structural verification results.
   On any exception, ROLLBACK and report sanitized schema/error code; do not partially apply or bypass assertions.
   The migration revokes all direct client session/pharmacist-chat access, removes their policies, preserves related-user profile visibility
   through a boolean predicate and leaves AI chat alone. Verify related profile/family screens after this change.
   No Storage/bucket operation is required by235.

3. Huy runs `scripts/consultations/063_verify.sql`.
   Expected six-state constraint/defaultPENDING/required participants; new columns; RLS=true; client table AND column access=false.
   Wrapper execute: anon=false, authenticated=false, service_role=true. Only authenticated related-user predicate has a private helper grant.
   Keep `dfoi_consultation` outside configured exposed PostgREST schemas. If unknown legacy privileged routes exist, pause rollout until reviewed.

4. Huy replaces three UUID placeholders in `063_verify_actions.sql` with disposable existing patient, approved on-duty pharmacist,
   and outsider; runs the file as migration owner on staging. Expected NOTICE + ROLLBACK, zero persisted fixtures.
   It checks durable-create event, foreign404, pharmacist cancel403, patient cancel/idempotence, actual DTO exact expiry at15min,
   pending-filter expiry, expired-cancel conflict with persisted expiry and two state events within the test transaction.
   Failure requires ROLLBACK. No FCM sent by SQL alone. Script does not implement/test accept/reject (237).

5. Only Huy starts the configured backend or sends live API requests. Configure server-only Supabase secret and existing FCM service account,
   CRON_SECRET. Do not copy secrets into mobile/docs. Real eligibility bean still needs DFOI-51.
   For staging development testing only: `SPRING_PROFILES_ACTIVE=dev`, `CONSULTATION_ALLOW_IN_DEV=true`.
   Default/prod profile with no real eligibility must return503/4003 even if the allow flag is true. Never use dev profile in production.

   Example Huy commands using tokens/base supplied in the local terminal only (not checked-in or returned as evidence):

   ```powershell
   # Huy sets $consultationBase and $patientAccessToken privately first.
   $patientHeaders = @{ Authorization = "Bearer $patientAccessToken" }
   Invoke-RestMethod "$consultationBase/api/v1/consultations/pharmacists?limit=20" -Headers $patientHeaders
   $requestBody = @{ pharmacistId = $testPharmacistId; topic = 'Manual test'; requestNote = 'Test only' } | ConvertTo-Json
   $createdRequest = Invoke-RestMethod "$consultationBase/api/v1/consultations" -Method Post -Headers $patientHeaders -ContentType 'application/json' -Body $requestBody
   $testSessionId = $createdRequest.data.session.id
   Invoke-RestMethod "$consultationBase/api/v1/consultations/$testSessionId" -Headers $patientHeaders
   Invoke-RestMethod "$consultationBase/api/v1/consultations?status=PENDING&limit=20" -Headers $patientHeaders
   Invoke-RestMethod "$consultationBase/api/v1/consultations/$testSessionId/cancel" -Method Post -Headers $patientHeaders
   # External job contract, after privately setting $consultationCronSecret:
   Invoke-RestMethod "$consultationBase/jobs/consultations/expiry" -Method Post -Headers @{ 'X-Cron-Secret' = $consultationCronSecret }
   ```

   Expected: explicit directory fields, Off-Duty entries retained;201 PENDING targeted to selected pharmacist with server timestamps;
   list/detail ownership; cancelCANCELLED with cancelledBy/endedBy=patient; repeat cancel200 without duplicated event.
   Use an outsider token for detail/cancel:404. Pharmacist cancel:403. No token/invalid token:401.
   Off-Duty/suspended/not-approved target:409/4004/CONS_009; no session/outbox created.
   Real eligibility-denied fixture (once provider exists):403/4002; provider outage:503/4003; no insert/push.
   Invalid UUID/text/limit/status:400/4001. A simulated staging provider failure still returns201 after save with retryable outbox event.
   No concurrency cap: two valid requests may both persist. Do not infer failed-create retries are idempotent.

6. Huy verifies direct Data API requests using authenticated AND anon credentials:
   GET/POST/PATCH session and chat tables, including single-column SELECT, must fail permission checks; client call to wrapper denied.
   Example paths: `/rest/v1/consultation_sessions?select=id`, `/rest/v1/chat_messages?select=id`,
   `/rest/v1/rpc/consultation_request_api` with a forged actor body. Never test using the backend secret as a mobile credential.
   Ordinary own/related user profile reads with explicit columns and existing family/reminder functions should still work.
   Evidence should be status/error codes and aggregate ACL checks, not returned tokens/profile data.

7. Huy verifies expiry while the scheduler is absent: leave a new request for15min, list PENDING excludes it and detail showsEXPIRED.
   Before boundary it remainsPENDING; at/after boundary it isEXPIRED. Cancel after expiry409 and cannot reactivate it.
   On staging, run concurrent cancel/detail/sweep requests: one terminal transition, no duplicate per-recipient event.
   Race a duty/suspension toggle with create: creation must be serialized with the current foundation row updates.
   DFOI-237 separately tests accept/reject races/exact expiry after it implements those operations.

8. External DFOI-234 owner/Huy provisions a durable trigger (proposed once/minute, confirm infrastructure cadence), authenticates with
   X-Cron-Secret, retries failures, handles backlog batches when expired=100 and monitors outbox outcomes/attempts.
   This task supplies endpoint/outbox only. Verify requests expire/notify after Render sleep/restart and without app reads.
   FCM string data/channel/event IDs are in the shared contract. Check server FCM acceptance separately from physical device receipt.
   Duplicate delivery after a send/ack crash is expected; later mobile dispatcher must deduplicate/refetch.
   Dead/no-device outcomes are not delivery successes. Delayed creation pushes may be stale; recipient fetches actual state.

9. Device evidence after mobile236/240: pharmacist request notification, cancellation/expiry state invalidation, correct channel,
   foreground/background/terminated routing after auth readiness, immediate fetch + foreground5s refresh.
   Measure actual request/API/delivery latency; synchronous provider calls and cold starts can exceed SRS timing.
   There is currently no claim of CR-04 <1s, API<2s, or real FCM/device routing completion.

## Remaining gates

2026-10-11 authorized SQL verification follow-up: Huy explicitly allowed plugin execution of read-only verification,
rollback behavior tests, and temporary fixture account creation. Step1 structural/RLS/grant checks and step2 sequential
behavior assertions passed on hosted Supabase using mobile `scripts/consultations/063_verify_temporary_accounts.sql`.
Three non-login identities and all approval/consultation/outbox fixtures were rolled back. Post-checks showed zero fixture
auth/profile/application/credential rows; original six completed sessions and zero outbox events remained.
Earlier statements about unexecuted SQL describe the original implementation stage; these authorized checks supersede them.
No migration/schema alteration, permanent account, password, external API/FCM/device call or job provision was performed.
Test-account UUIDs are no longer needed for the completed SQL fixture check. Parallel race tests and the integrations below remain pending.

- Broader load and create-versus-duty-toggle race evidence; concurrent cancel and cancel-versus-expiry passed live.
- DFOI-51 real production eligibility provider, including family coverage and unavailable/denied paths.
- DFOI-234 durable schedule/monitoring, FCM credentials, outbox retry and sleeping-host tests.
- Mobile request/push handling236/240; pharmacist accept/reject237 and later completion/chat integrations.
- No cap added. Off-Duty pending acceptance and review identity are later tickets' unresolved policies.
- Local backend with real hosted Auth/database is verified; production provider/device/schedule gates remain. Parent47 and remote Jira remain unchanged.

## 2026-10-11 authorized backend integration results

Huy authorized full step3 using local configuration. Backend and mobile point to the same hosted project.
Existing backend Supabase server secret, public key and cron secret supported testing. Secrets/JWTs/passwords
were kept out of output and evidence. Created three disposable real Auth users, signed in using password auth,
and approved the pharmacist through the existing application trigger. Both runs' fixtures were removed.

The successful run recorded 65 passing HTTP assertions, including fixture setup and account cleanup:
- Real signed JWT verification: absent/invalid token401; UUID/limit/status400.
- Approved directory DTO allowlist; Off-Duty retained; suspended hidden; unavailable targets409.
- Targeted create201, server-derived patient identity, own list/detail200, outsider404, pharmacist cancel403.
- Patient cancel/idempotence200; multiple pending requests permitted.
- Aged test request excludes pending list, persists EXPIRED, and cancel returns409.
- Authenticated/anonymous direct session/chat Data API reads and forged-actor RPC denied.
- Four simultaneous cancels200 produced exactly one cancellation event.
- Cancel racing detail after expiry converged on EXPIRED with exactly two expiry recipient events.
- Missing/wrong cron secret401; correct secret200 expired the disposable fixture.
- Failed notification with a synthetic device token still returned201 and left one attempted undelivered event for retry.
- Genuine process restart preserved committed state; prod profile with allow flag still returned503/4003.

The initial restart probe reached an orphaned development JVM behind the Windows Java shim. The helper was
corrected to use the real Java executable and verify actual JVM PID/profile/eligibility readiness. The repeated
production check passed; no production application code change was needed. An EOF in the non-interactive cleanup
checkpoint was handled separately: plugin removed SQL fixtures, Auth Admin API deleted all three users. The helper
now uses a fixture-ID marker file for that checkpoint.

Helpers: scripts/consultations/LiveConsultationBackend.java and live-integration-check.py. The launcher suppresses
unrelated existing scheduled report/storage cleanup in this process. Run against disposable fixtures with explicit
authorization; it writes only status/latency/fixture IDs under ignored target/. Set DFOI235_TEST_JAVA to the real JDK
executable when its path differs. After checkpoint, remove outbox/session/approval/profile fixtures for the listed
users and write target/dfoi235-db-cleaned.json containing {"users":[the three exact fixture IDs]} to permit Auth cleanup.

Post-cleanup hosted checks: zero test Auth/users/applications, original six COMPLETED sessions, zero outbox events.
Local port18080 stopped. Detailed sanitized run evidence: target/dfoi235-live-evidence.json (65 assertions).
These timings cover local backend plus hosted Supabase; they do not establish deployed latency or physical delivery.
Expiry used aged synthetic rows, with exact database-clock boundary verified separately in step2.

Still missing/unverified:
- FCM_SERVICE_ACCOUNT_JSON: mobile google-services.json is client configuration and cannot replace the server credential.
- Real ConsultationEligibility implementation (DFOI-51): dev allows for testing; production correctly fails closed.
- Durable external expiry schedule (DFOI-234): zero matching active Supabase cron jobs found. Other external schedulers
  are not discoverable from this query; sleeping/deployed-host and autonomous retry evidence remain pending.
- Real device token/device and later mobile request/push dispatcher236/240 for delivery/routing evidence.
- Broader load, create-versus-duty toggle races, live provider-denial/outage and send/ack-crash retry scenarios.

## Branch publication and exact Jira dependencies

2026-10-11: Huy requested upload to the corresponding backend/mobile GitHub repositories on branch
codex/dfoi-235-consultation-requests. Targeted backend suite rerun: 21 tests passed. Migration stays in the mobile
repository; the pre-existing mobile pubspec.lock modification is excluded from this ticket's commit.
Firebase credentials and physical-device/mobile checks are deferred by Huy until tomorrow. Production readiness
remains gated; branch publication does not mark Jira Done or deploy the feature.

Exact titles verified from Jira:
- DFOI-235: [BE] Consultation request API, eligibility check & status migration.
- DFOI-51: [User] Purchase/Renew Subscription. Active subscription data is the foundation for the real eligibility check.
- DFOI-234: [BE] Scheduled Jobs Infrastructure. Supplies reliable scheduled execution despite Render sleeping.

All changes in this publication follow-up are confined to drfamilyoi-backend and drfamilyoi-mobile as requested.

## 2026-10-12 Firebase credential and disposable-account follow-up

Finalization: this section adds Firebase evidence to the published235/237 foundation;
it does not replace237 contracts or claim239 live readiness. Published237 backend
`9afe2428c89e5060ad534c850387fe425e68d622`, mobile
`4e3040c327c3904fcc7b44566162525c087f8459` remain valid. Migration064 stays APPLIED.

Huy supplied the private service-account file locally and authorized read-only Supabase checks plus generated dummy
accounts for testing. Configured FCM_SERVICE_ACCOUNT_JSON in ignored backend .env only; project drfamilyoi-fa28.
No credential output, mobile credential copy, migration, deployed environment change or global scheduled sweep.

Actual FcmClient key parsing/OAuth exchange passed. Firebase HTTP v1 validate_only request with the consultation data
fields/channel and a synthetic topic returned200. This establishes service-account send permission and payload validation,
not physical delivery. [Firebase validation-only semantics](https://firebase.google.com/docs/reference/fcm/rest/v1/projects.messages/send).

Created three real disposable Auth accounts; login/approval/duty setup and create/read/foreign404/cancel/repeat-cancel
tests passed:18 HTTP assertions including setup/cleanup. A synthetic invalid device token reached real Firebase;
durable request/cancellation still succeeded. Both logical outbox events had one attempt, null outcome and undelivered
state, preserving retry. Auth/SQL fixtures removed; final read-only verification showed zero fixture Auth/profiles,
original six sessions and zero outbox events. Local backend stopped.

Current branch codex/dfoi-237-consultation-decisions contains later239 edits. They were preserved; no production-source
fix or deployment was made in the testing follow-up. Documentation finalization publishes only this report
on the existing backend codex/dfoi-237-consultation-decisions branch. The resulting hash is recorded in the
shared IMPLEMENTATION-CONTRACT.md/IMPLEMENTATION-STATUS.md. Ignored evidence: target/dfoi235-fcm-fixture-evidence.json.
Real device/token/mobile receipt and routing remain pending. DFOI-51 and234 remain teammate dependencies; parent47
is not Done. General read-only Supabase checks are now allowed; migrations remain Huy-manual and this disposable
fixture permission is not authorization for unrelated production mutations.

### Configuration and notification reuse for subsequent chats

The local configuration method is whole server service-account JSON in ignored backend
`.env`, variable `FCM_SERVICE_ACCOUNT_JSON`, read by the existing FcmClient. Keep the source
service-account JSON outside Git and the mobile repository; do not include its private key,
client email, OAuth token or device token in documentation. Mobile google-services.json is
client configuration and cannot replace this server credential. Deployed credentials were
not configured or verified here. The validation-only call uses a synthetic topic and
`validate_only:true`; it authorizes/validates the payload without delivering it to a phone.

DFOI-237 must reuse existing FcmClient/Notification and ConsultationNotificationService,
the service-only claim_events/ack_event RPCs, request_events lease/unique-key semantics and
save-state-plus-event transaction. Accept requires On Duty; reject/inbox are allowed Off Duty.
One patient ACTIVE event uses patient.consultationChat; one REJECTED event uses
patient.consultationRequest. Reuse channel consultation_requests, type CONSULTATION_STATE,
string session_id/event_id/status/recipient_role/route_id fields. The235 validation proves
neither real delivery of these237 variants nor mobile routing. Verify each payload with
Firebase validation, then real authorized test devices in foreground/background/cold-start,
state refetch/event_id deduplication, provider rejection and leased retry. Preserve durable
success despite send failure and the existing at-least-once physical-delivery limitation.
No237 implementation changes are requested by this follow-up.

DFOI-239 must reuse server-only credential handling, FcmClient/Notification, JWT subject/
participant checks and save-before-send. Its current uncommitted implementation prepares
a separate message_events outbox, channel consultation_messages and CONSULTATION_MESSAGE
data with session_id/message_id/event_id/sequence/sender_id/recipient_role/route_id.
Its patient/pharmacist destinations are patient.consultationChat/pharmacist.consultationChat.
Keep chat event identity distinct from request-state events; message UUID exact retries
must not duplicate message/event writes. Current239 design retries pending pushes via an
exact POST after backoff/lease expiry, not autonomous cron or history GET. Validate these
chat payloads separately and test real two-device delivery, token/error handling, duplicate
refetch behavior and completion races.235 checks do not verify239 migration065/runtime or
phone delivery. Preserve all pending239 source edits; do not publish them in this follow-up.

DFOI-51 production eligibility and DFOI-234 durable scheduled execution/monitoring are
teammate dependencies. Real device delivery, app lifecycle routing, deployed configuration,
deployed latency and the237 hosted8second lock-timeout/502 limitation remain gates.
No migration, merge, deployment, Jira mutation, Supabase operation or repeat live test
was performed merely to finalize this documentation. Changed repository file for this
publication: docs/dfoi-235-manual-verification.md only; shared handoff/memory/workload are
local files outside the repositories. Ignored .env and test helper/evidence files are not staged.
