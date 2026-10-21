# DFOI-301 — consultation eligibility

19 October 2026. Implementation for Trần Minh Huy under DFOI-296.
Branch: `feature/dfoi-301-consultation-eligibility`, created from freshly fetched
`origin/dev` = `c67f20a8b63354476cf95f0a55def4103b3bbd67`.
Publication authorized in this coding chat. The published commit and PR targeting `dev` are recorded in the shared handoff documents. No merge, deployment or Jira edit.

## API contract

`GET /api/v1/consultations/eligibility` requires the existing verified bearer JWT.
Only its canonical UUID subject selects the actor. No target selector is bound;
extra `patientId`, `userId` or Host query parameters cannot change the actor.
The static route takes precedence over `/{id}`. Existing security configuration
and consultation actor validation apply: missing/invalid auth is 401; a malformed
verified subject is 400/code 4001.

Both successful outcomes are HTTP 200, code 0, message `OK` in the existing
`ApiResponse` envelope, with its UTC `timestamp`:

```json
{"code":0,"message":"OK","data":{"covered":true,"source":"OWN","package":"GOLD","endsAt":"2026-11-19T08:00:00Z"},"timestamp":"2026-10-19T08:00:00Z"}
```

```json
{"code":0,"message":"OK","data":{"covered":false,"source":null,"package":null,"endsAt":null},"timestamp":"2026-10-19T08:00:00Z"}
```

All four data keys are always present. `OWN` means the caller's currently selected
package includes consultation. Otherwise `FAMILY` means a currently linked Host's
selected package includes consultation. OWN wins when both currently apply.
Among covered Hosts, highest catalog sort wins, then UUID order internally.
Host identity is never returned.

`endsAt` is UTC, end-exclusive, and describes the known continuous coverage union,
not just the current attributed payer's subscription. At one injected-clock instant,
windows satisfy `starts_at <= now < ends_at`. Already purchased overlapping or
exactly adjacent renewals and switches between caller/currently linked Hosts extend
coverage. The first actual gap stops it. Future-only purchases cannot grant access
now. No future purchases/relationships are assumed; attribution may change before
the combined coverage expires. No remaining-day field is invented.

Unknown, failed, incomplete, malformed or inconsistent lookup:

```json
{"code":4003,"message":"eligibility unavailable","data":null,"timestamp":"2026-10-19T08:00:00Z"}
```

This is HTTP 503, never a successful uncovered result. Raw dependency errors are
discarded. The endpoint does not use the development allow-in-dev eligibility seam.
Existing POST request denial 403/code 4002 and unavailability 503/code 4003 are unchanged;
booking authorization and all mutation endpoints remain authoritative.

## Metadata and security design

Uses the existing RestClient/PostgREST infrastructure and backend-only admin client:

| Read | Selected fields | Scope/order |
| --- | --- | --- |
| `subscription_packages` | `code,sort,includes_consultation` | catalog only, code ascending |
| `family_relationships` | `caregiver_id` | `patient_id=eq.<verified actor>`, caregiver ascending |
| `subscriptions` | `id,user_id,package,starts_at,ends_at` | one actor/trusted Host per query, `ends_at=gt.<reference instant>`, ID ascending |

No payment, profile, contact or health rows are fetched. Privileged reads are necessary
because the patient's RLS cannot expose Host subscriptions. Returned owner IDs are
validated against the requested owner, and subscription IDs must be unique. The only
public result is the four-field Coverage DTO; internal snapshots never leave the service.
No client grant or RPC permission was widened.

Each collection uses limit 200 with `Prefer: count=exact`. Validate `Content-Range`,
array shape/length/offset, numeric total and total stability; continue from the actual
returned offset even when a provider cap gives fewer than 200 rows. Empty data must
have `*/0` at offset zero. There is no 50-row success cap. A safety budget of 1000 pages
per collection produces unavailability if exhausted, never truncated success. Every
Host is read separately to keep filters bounded and derived solely from trusted links.

The resolver follows migration 060's highest `sort` active-package selection before
checking `includes_consultation`, and migration 067's exact caregiver relationship
predicate. A boundary sweep handles overlapping packages, including a higher-ranked
non-consultation package interrupting coverage. Then qualifying windows are unioned.
An absent FREE fallback, consultation-enabled FREE without finite expiry, ambiguous
catalog ranking, unknown package, malformed period or invalid scalar fails closed.

Consistency sequence: boolean `consultation_covered(p_user)` -> complete metadata
snapshot -> resolve -> second complete snapshot using the same reference instant ->
boolean RPC again. Snapshots must match and both booleans must match computed coverage.
Any observed change returns 503. No retry loop, no reliance on the dev stub, no claim
of database transaction atomicity. Changes between observations or after the response
remain possible. Clock skew or a boundary crossed during reads can safely yield 503.
Backend clock health and provider/deployed latency remain operational checks.

## Changed backend files

- `src/main/java/com/dfoi/drfamilyoi/controller/ConsultationController.java`: static GET and service wiring.
- `src/main/java/com/dfoi/drfamilyoi/consultation/ConsultationCoverageReader.java`: internal typed read boundary.
- `src/main/java/com/dfoi/drfamilyoi/consultation/SupabaseConsultationCoverageReader.java`: scoped, complete paged reads.
- `src/main/java/com/dfoi/drfamilyoi/service/ConsultationCoverageService.java`: DTO, actor validation, consistency and interval resolution.
- `src/main/java/com/dfoi/drfamilyoi/supabase/SupabaseClients.java`: documents this narrow privileged-read use; runtime unchanged.
- `src/test/java/com/dfoi/drfamilyoi/service/ConsultationCoverageServiceTest.java`: fixed-time resolver/failure checks.
- `src/test/java/com/dfoi/drfamilyoi/consultation/SupabaseConsultationCoverageReaderTest.java`: intercepted HTTP/read completeness/security checks.
- `src/test/java/com/dfoi/drfamilyoi/controller/ConsultationCoverageControllerTest.java`: verified actor, mapping and response envelope checks.
- `src/test/java/com/dfoi/drfamilyoi/config/ConsultationCoverageEnvironmentTest.java`: checks safe dotenv test resource.
- `src/test/java/com/dfoi/drfamilyoi/controller/ConsultationControllerTest.java`: mocks the new controller dependency.
- `src/test/java/com/dfoi/drfamilyoi/controller/ConsultationDecisionControllerTest.java`: same slice dependency update.
- `src/test/resources/.env.properties`: redirects dotenv to the credential-free classpath test fixture.
- `src/test/resources/coverage-test.env`: non-secret test sentinel only.
- `docs/dfoi-301-verification.md`: this verification and consumer handoff.

Shared documentation updated separately: handoff `IMPLEMENTATION-CONTRACT.md`,
`IMPLEMENTATION-STATUS.md`, `DrFamilyOi-Project-Memory.md` (including index), and
`DrFamilyOi-Jira-Workload.md`. Historical six-ticket statuses are not evidence for 301.

## Verification actually performed

Java 21.0.12.1, repository Maven wrapper. Production compilation PASS.

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-21.0.12.1'
.\mvnw.cmd '-Dtest=*Consultation*Test,BookingControllerTest' test
git diff --check
```

Final scoped run: **125 tests, zero failures/errors/skips**: 42 new eligibility/test-isolation
checks and 83 existing consultation/config/request/decision/chat/notification/workspace/
repository/mapping/booking regressions. Test output is local under
`target/dfoi-301-regressions.log` and `target/surefire-reports` (not versioned).
Initial compile/test issues were corrected before the final passing run.

Coverage includes own/family/both/none, multiple Hosts, non-consultation packages,
highest-rank selection, expiry/start boundaries, future-only periods, 151 purchased
renewals, overlaps, adjacency and a one-nanosecond gap; relationship/catalog/period
changes, RPC disagreement/change/null/malformed/failure, metadata failure, foreign
rows, malformed timestamps/Host IDs/scalars/body/ranges, missing totals, changing
counts, provider-capped short-page continuation and truncated empty pages.
MVC checks assert 401/400, immutable actor despite supplied targets, static route,
exact four-field/null serialization, FAMILY privacy and sanitized 503/null envelope.

HTTP readers use MockRestServiceServer; authority/notification/JWT dependencies are
mocked. No application server, scheduler, live provider call, Auth fixture, write-capable
API test or cleanup was run. Test dotenv uses a credential-free fixture; no secret env
values were read or printed by tooling. Whitespace check PASS.

No migration created, reserved or applied. No schema/function/trigger/RLS/grant/config
change. Mobile and Admin source unchanged. Existing backend `__pycache__` and mobile
`pubspec.lock` changes preserved. No deployment or mobile integration is claimed.

## Consumer handoff: 300 -> 297 -> 298 -> 299

DFOI-300 S55: replace its unconditional red expiry warning with actual lookup state.
Covered OWN/FAMILY uses the same coverage end; a selected slot at or after `endsAt`
is outside known coverage (end-exclusive) and warrants a conditional notice. A slot
before that end has known coverage at its start; this is not a booking guarantee.
For uncovered show a coverage-required state. For 503/network/invalid response show
unknown/unavailable with retry, never "no Gold" or fabricated expiry/remaining days.

DFOI-297 hub/pre-form: OWN and FAMILY are eligible states; describe family coverage
without a Host identity. A successful `covered:false` can drive the coverage upsell.
Unavailable is an unknown state with recovery, not a negative entitlement result.
Refresh after relevant subscription/family changes and handle authoritative mutation
refusals even after a successful GET. Do not cache an eligibility success as permission.
Both consumers must parse the ApiResponse `data` wrapper, preserve explicit nulls,
and distinguish loading/unknown from uncovered.

## Pending live/manual checks

Live Supabase/API verification, deployed grants/read visibility, actual production
clock/latency and mobile integration are PENDING. No schema dependency is currently
known. For a separately authorized already-running backend, use existing authorized
accounts to call this GET only: verify own/family/uncovered and no-token responses,
compare with read-only data at the same time, and inspect sanitized outage behavior
in an isolated environment. Never place bearer tokens or personal rows in this report.
Do not start an application with writable jobs or create/alter fixtures just for this check.
Any newly necessary migration/schema/security change is Huy-manual; recheck mobile
origin/dev and reservations before selecting the next numeric migration prefix.

Reference review: [PostgREST pagination/count](https://docs.postgrest.org/en/stable/references/api/pagination_count.html).
Supabase changelog reviewed, including [HTTP TLS deprecation](https://supabase.com/changelog/cbc-tls-ciphers-deprecated)
and [PostgreSQL minor-release changes](https://supabase.com/changelog/postgres-15-19-17-11-breaking-changes);
no change to this endpoint's REST contract was required. No live project inspection performed.
