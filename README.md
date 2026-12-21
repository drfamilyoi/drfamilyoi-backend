# drfamilyoi-backend

Backend service for the DrFamilyOi apps. Spring Boot 4 / Java 21, deployed on
Render. A port of the original Node/TypeScript BFF, endpoint for endpoint.

It is a BFF sitting **beside** Supabase Auth, not in front of it: the clients
keep using `supabase_flutter` and talk to PostgREST directly for everything a
signed-in user owns; **RLS is the security boundary**. This service exists only
for what a client physically cannot hold — a provider secret, a public webhook
URL, or a job that runs when the app is closed.

## Two rules that are not negotiable

1. **Anything acting on behalf of a user forwards that user's JWT to PostgREST.**
   Use `SupabaseClients.asUser(jwt)`. Never reach for `service_role` because a
   query came back empty — an empty result is usually RLS telling the truth.
2. **`service_role` is only for operations that act as the system**: payment
   webhooks, the reminder cron, the pharmacist-role flip, and the private
   temporary-report store/cleanup. It is `SupabaseClients.asAdmin()`; never
   return this credential or place it in a client application.

There is deliberately no JPA, no JDBC driver and no datasource. A direct
Postgres connection from here would bypass RLS on every query.

## Auth

JWKS. `config/SecurityConfig` verifies incoming tokens against
`${SUPABASE_URL}/auth/v1/.well-known/jwks.json` — asymmetric keys (the project
currently signs with ES256), so this server holds only public material and
cannot mint a token. There is no `SUPABASE_JWT_SECRET` here and there should
never be one.

Prerequisite, verify before debugging any 401: the Supabase project must be on
JWT signing keys, not the legacy shared HS256 secret. Dashboard → Auth → JWT Keys.

## Endpoints

DFOI-239 prepares authenticated GET/POST `/api/v1/consultations/{id}/messages` through
mobile migration066 (Huy applied2026-10-12; agent read-only structural verification PASS). Participant-only history
uses a per-session sequence cursor `after=0`, not a timestamp; new TEXT sends require ACTIVE.
UUID retries preserve exact content and return the saved message/current session state.
Chat push uses a distinct durable message event/channel after commit, with best-effort
attempts and exact-POST-driven retries, no cron. See the
[DFOI-239 contract and manual SQL/API/race/device steps](docs/dfoi-239-manual-verification.md).
77 isolated checks pass after reusing published237 Firebase fix137a779; hosted structural and
rollback checks PASS. Separately authorized disposable local API run:59 HTTP checks and20
response assertions PASS, exact fixture cleanup verified0 and baseline restored. Concurrency
DEFERRED/PENDING; real phone/mobile routing/deployed latency/actual244 integration pending.
Publication branch: codex/dfoi-239-consultation-chat. Shared handoff records final commit hashes.

DFOI-235 consultation request endpoints are prepared under `/api/v1/consultations`.
They use the authenticated server-only RPC in mobile migration063, as a narrow exception to ordinary JWT-forwarded reads.
Creation fails closed until a real eligibility provider is connected (explicit development opt-in only).
The expiry hook `/jobs/consultations/expiry` needs an external durable trigger; none is provisioned by this implementation.
See [execution and verification results](docs/dfoi-235-manual-verification.md).
DFOI-237 adds authenticated `GET /api/v1/consultations/pending` and
`POST /api/v1/consultations/{id}/{accept|reject}` through incremental mobile migration064.
The pending inbox is oldest first with a createdAt/id cursor and server waiting seconds.
Accept requires current On Duty; all three operations reject suspended/unapproved accounts.
Migration064 is applied per Huy; authorized read-only hosted structure/grant/expiry checks pass.
Hosted structure/ACL, rollback behavior and101 local live API/race checks passed.
Real FCM/device and deployed verification remain pending; see the
[DFOI-237 contract, changed files and manual verification steps](docs/dfoi-237-manual-verification.md).
Hosted SQL verification and local backend integrations with real Supabase Auth/database passed with Huy's explicit authorization.
Production eligibility, real FCM/device delivery and durable external scheduling remain pending.

| | | |
|---|---|---|
| `GET /health` | none | Render's ping. No auth, no database. |
| `GET /me` | bearer | The end-to-end smoke test: JWKS verify → forwarded token → RLS. Your own row and nothing else means it works. |
| `POST /ai/chat` | bearer | S28. A small agent: Gemini function calling with a forced `find_drugs` lookup (migrations 025/026 in the Flutter repo) and `find_foods` (032) under the caller's own token, the answer checked by `Verifier`. Answers `{reply, risk, citations, unverified, actions, trace}` plus `schedule` when the user asked for a reminder (DFOI-46; the app opens S19 with it, nothing is saved here). Stateless; the client sends the transcript. Capped at 30/user/hour in memory. |
| `POST /ai/medication-check` | bearer | S19 → S23 and S24 (DFOI-42, DFOI-60). `{"name": "Augmentin"}`, or `{}` for the active plans alone (omit `name`; a present `name` must be a non-blank string ≤200 chars, else 400 — `null` is a 400). One `find_drugs` call, then the verifier's conflict net against the profile's allergies and chronic conditions and every pair of drugs, including the curated pairs of migration 044; with a `name`, only the conflicts involving that drug come back (the plans' own pairs are S24's) and `risk` follows the kept ones. No Gemini call: works without `GEMINI_API_KEY`, not capped; any failed read is a 502 `check unavailable` (the curated table alone falls back to empty). Answers `{risk, conflicts[{type, risk, drugs, about, evidence, message, source?}], checked, unverified, ingredients, uncheckedProfile, foods}`; `foods` are `FOOD` notes from 044 (Warfarin ↔ foods rich in vitamin K) that never count toward `risk`. `unverified` includes names find_drugs ignored; `uncheckedProfile` is profile allergies/conditions too short to match safely (e.g. "Sữa", "Gan") — nothing was checked for them, the app asks the user to write them more specifically. |
| `POST /ai/prescription-ocr` | bearer | S21 (DFOI-41). Multipart `image` (JPG/PNG/WEBP by content, ≤ 8 MB; else 400/413). Gemini reads the photo of a prescription with structured JSON output and answers `{drugs: [{name, strength, perTime, instructions, durationDays}]}` (`durationDays` 1–365 or null; at most 30 drugs; `[]` when it is not a prescription). The image is never stored or logged. Needs `GEMINI_API_KEY` (else 503), shares the 30/user/hour cap with `/ai/chat`; a provider failure is a 502 `ocr unavailable` and the app falls back to on-device ML Kit. A draft only: the app reviews each drug in S19 before saving. |
| `POST /subscriptions/checkout` | bearer | DFOI-51. `{package: FAMILY\|GOLD, gateway: VNPAY\|MOMO\|PAYOS}` → 201 `{paymentId, reference, package, gateway, amount, checkoutUrl, qrCode}`. The price comes from `create_subscription_payment` (060), never the client; with `PAYOS_TEST_DIVISOR` set, PayOS charges the price divided by it (remainder dropped). A gateway without keys is 503; a gateway that refuses the order leaves the row FAILED and answers 502. |
| `GET /payments/{id}` | bearer | The app's pending screen: `{status: PENDING\|PAID\|FAILED\|CANCELLED, package, gateway, amount, reference, startsAt?, endsAt?}`, the caller's own payments only (404 otherwise). Still PENDING 10 s after checkout → asks the gateway itself (at most every 15 s per payment), so a lost or late callback still activates. |
| `POST /payments/{id}/cancel` | bearer | DFOI-331. The patient left a consultation's payment screen unpaid. It asks the gateway first: if the payment went through it is confirmed as usual, otherwise `fail_payment` CANCELLED (reason `cancelled: patient left the payment screen`) releases the slot hold. A later success is refunded as `LATE_PAYMENT`. Answers like `GET /payments/{id}`; a payment that is no longer PENDING is left alone. Only the caller's own consultation payments (404 for another user's, 400 for a subscription). |
| `GET\|POST /payments/webhook/{vnpay\|momo\|payos}` | signature | The gateways' IPN/webhook. Unauthenticated: the HMAC is checked first, then `activate_subscription` (idempotent, amount-checked) or `fail_payment`. Answers in each gateway's format: VNPay `RspCode` 00/01/02/04/97/99, MoMo 204, PayOS 200. Activation pushes "Gói … đã kích hoạt" (channel `payments`, data `type=SUBSCRIPTION_ACTIVATED`). |
| `GET /payments/return` | none | Where every gateway sends the user back: a static "quay lại ứng dụng" page. Never proof of payment. |
| `GET /admin/payments` | bearer, admin | DFOI-16. Subscription payments (060), newest first: `from`/`to` (YYYY-MM-DD, Vietnam days), `status`, `package`, `gateway`, `q` (reference, or the payer's email/name), `page`/`size` (≤100). `{content[], page, size, total, totalPages}`, paged by PostgREST (`count=exact`). Read-only. |
| `GET /admin/payments/{id}` | bearer, admin | One payment with its payer, gateway transaction id, failure reason and the period it bought (`coveredFrom`/`coveredTo`). |
| `GET /admin/payouts` | bearer, admin | DFOI-17. Monthly pharmacist payouts (062 `pharmacist_payout_status`): `period=YYYY-MM`, `status=PENDING\|OVERDUE\|PAID` (OVERDUE derived from the due date), paged. The payments page's "payouts" tab is this with `status=PAID`. |
| `GET /admin/payouts/{id}` | bearer, admin | The payout, the pharmacist's **verified** bank account to transfer into (a pending change is not used), and the paying calls of that month. |
| `POST /admin/payouts/{id}/paid` | bearer, admin | Record a manual transfer: `record_payout_paid` (062) snapshots the bank account, stamps who and when, and locks the row. 409 when already paid, 422 without a verified account. Pushes "Đã thanh toán kỳ tháng …" to the pharmacist. |
| `POST /jobs/payouts/compute` | `X-Cron-Secret` | `compute_monthly_payouts`: one PENDING payout per pharmacist with payable calls in the month that just ended (Vietnam time), due on the 5th. Idempotent; `?period=YYYY-MM` is the manual/demo trigger; an open month is 400. Daily from `pg_cron` (062's footer). |
| `POST /jobs/payouts/overdue` | `X-Cron-Secret` | Daily: while any payout is OVERDUE, one push to every ADMIN with a device (`{overdue, totalVnd, notified}`). The admin web shows the same as a banner. |
| `GET /api/v1/auth/pharmacist/session` | bearer | DFOI-169. Where a signed-in pharmacist stands: `{user: {id, role, pharmacistStatus: NONE\|PENDING\|REJECTED\|APPROVED\|SUSPENDED, fullName, email, avatarUrl, reason}}`. Always 200 for a valid token; the 403 gate (`PharmacistService.requireApproved`) is for consultation endpoints. |
| `POST /api/v1/pharmacist-applications` | bearer | DFOI-170. Multipart application (013/019 fields + CCHN, CCCD, portrait, extra certificates). Every check, BR-14 included, runs before any upload; files go to `pharmacist-docs/<uid>/` under the caller's token and are removed again if the insert fails. 201 `{applicationId, status}`, 409 if one is already active, 413 over 5 MB a file. |
| `GET /admin/pharmacist-applications?status=` | bearer, admin | Applications for review (default `PENDING`). |
| `POST /admin/pharmacist-applications/{id}/review` | bearer, admin | Admin approve/reject. The only thing that can change `users.role`. ADMIN is checked in the controller from `app_metadata.role` in the token, which a Supabase Custom Access Token Hook copies from `users.role` (set up in the dashboard, not in `migrations/` yet; a changed role reaches the token on its next refresh). |
| `POST /jobs/reminders` | `X-Cron-Secret` | Claims due doses via `claim_due_reminders` and pushes them over FCM v1. Fails closed when `CRON_SECRET` is unset. |
| `POST /family/invites/{id}/notify` | bearer | Pushes "Lời mời vào nhóm gia đình" to the invitee of the caller's own pending email invite (migration 043; the app calls it right after `invite_family_member_by_email`). Ownership is read under the caller's token; the invitee's `fcm_token` with `service_role`. 202 `{sent}` — `false` when they have no device, the same caller pushed them under 10 minutes ago (keyed on caller+invitee, not invite: before mobile migration 045 a caller could insert invite rows directly), or FCM failed; 404 for an invite that is not the caller's pending, unexpired email invite; 400 for an id that is not a canonical uuid. Channel `family_invites`, data `{type: FAMILY_INVITE}`. |
| `POST /health-reports/temporary` | bearer | Stores one validated PDF per user in a private Supabase Storage bucket for 10 minutes and returns a public, unguessable backend download URL. |
| `GET /health-reports/download/{token}` | none | Downloads the temporary PDF with attachment and no-store headers until it expires. |

No money arithmetic happens in Java. Prices, subscription activation and
pharmacist payouts are Postgres tables and functions in the Flutter repo's
`migrations/` (060–062), which is also the source of truth for the schema. The
per-consultation `POST /payments` and `POST /withdrawals` were removed on
2026-10-09 with the old wallet model. There is no schema in this
repo and there should not be one.

Error responses are `{"error": "..."}` with a meaningful status; 401s say only
`missing bearer token` or `invalid token`, never why.

## Run it

Needs JDK 21.

```
cp .env.example .env      # fill in SUPABASE_URL and SUPABASE_PUBLISHABLE_KEY
./mvnw spring-boot:run
./mvnw test
GEMINI_API_KEY=... ./mvnw test -Pevals   # real-Gemini evals for /ai/chat — billed
```

```
curl localhost:8080/health
# {"ok":true}
curl localhost:8080/me -H "Authorization: Bearer <access_token>"
# {"id":"…","full_name":"…","role":"PATIENT"}
```

## Deploy

Render web service, runtime **Docker** (Render has no native Java runtime) —
it builds the `Dockerfile` at the root. Health check path `/health`.

Environment, in the order things break without them:

| | |
|---|---|
| `SUPABASE_URL`, `SUPABASE_PUBLISHABLE_KEY` | Required to boot at all. |
| `SUPABASE_SECRET_KEY` | Backend-only `sb_secret_...` key for temporary report Storage, payments, pharmacist review, and reminders. It authorizes the database `service_role`. |
| `GEMINI_API_KEY` | `/ai/chat` and `/ai/prescription-ocr`, else they answer 503. |
| `CRON_SECRET` | `/jobs/reminders`, else it answers 401 to everyone. |
| `FCM_SERVICE_ACCOUNT_JSON` | Sending the reminders it claims. Whole JSON, one line. |
| `VNPAY_HASH_SECRET`, `MOMO_SECRET_KEY`, `MOMO_ACCESS_KEY` | Each gateway's webhook. |

Secrets go in Render's dashboard, never in a file git can see. Everything
degrades per-endpoint: a missing key breaks its own route and leaves the rest
working, which is why `/health` touches nothing.

The JVM cold-starts slower than Node did (a few seconds on top of Render's
own spin-up). Fine for the cron and the gateways, which retry; not ideal for
`/ai/chat` if a user is waiting on a sleeping free-tier instance.

## Layout

```
config/      Spring configuration and shared beans
supabase/    SupabaseClients — asUser / asAdmin, PostgrestException
controller/  one thin class per endpoint group
service/     application/business orchestration services, incl. AiService, PharmacistService
report/      health-report persistence ports and Supabase adapters
payment/     DFOI-51: PaymentGateway adapters (VNPay, MoMo, PayOS) + their pure verifiers, SubscriptionService
ai/          SpendCap, SystemPrompt, GeminiClient, AgentLoop + Verifier (the harness), ScheduleVerifier, FoodCitations, CurrentPlan
jobs/        ReminderJob, FcmClient (service-account JWT via Nimbus)
exception/   HttpError -> {"error"}; GlobalExceptionHandler
```

Controllers, services, and Spring configuration always go in their matching
top-level package even when they belong to one feature. Feature packages such
as `report/` contain that feature's domain ports, persistence adapters, and
external clients. Tests mirror the production package containing the class
under test.
