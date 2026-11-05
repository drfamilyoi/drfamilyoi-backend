# DFOI-368 / DFOI-369 live verification — 5 November 2026

Huy authorized minimal disposable accounts, synthetic data and live API/emulator testing. Huy manually applied migrations 092, 093 and 094; the agent verified them without executing schema changes. Work stayed in the three authorized repository folders. Tickets remain independent feature branches; no merge, deployment or Jira change.

## Results

66 live API assertions passed, plus 18 observed Android emulator checks listed below. Ranked snapshots were shared between backend instances on ports 8080 and 18080, survived an isolated backend restart, paged without duplicate IDs, rejected invalid/foreign/expired/version-mismatched cursors, and enforced three snapshots per actor after eight concurrent requests. Synthetic eligibility changes, newly eligible profiles, fees and off-duty booking refusal passed. Client RPC privileges remained restricted.

Reviews passed all/individual-star/≤2 filtering with >20 rows, unchanged canonical summary, pagination, privacy/ownership checks, an exact rated session older than the latest 50 sessions, saved note, ended-call summary and 55-message history. Unauthorized history/edit/EMR/message access was refused. Refresh reflected a newly submitted synthetic rating. Empty reviews and no-filter-match states were separately checked.

## Fixes

- DFOI-368: history timestamps now use readable local dates; review ratings use decimal rounding consistent with the profile. Mobile branch pushed at 145992da3e9a9bdf9d695528dd7d6316c5417a5f.
- DFOI-369: directory uses the same rating formatter. Regression cases include 4.85 → 4.9 and 4.83 → 4.8.
- Existing payment shape constraint from 082 conflicted with negotiated fees introduced in 086: tier/multiplier may be null. Migration 094 repairs only that constraint, retains required consultation references/price and does not rewrite financial history. Huy confirmed applying it; live rollback checks then passed. Offline PGlite test reproduces the old failure and verifies rerunnable repair, legacy/negotiated payments and rejection of missing required fields.
- Correction to earlier audit: the reported cached-rating discrepancy was a false positive comparing numeric(2,1) storage with a two-decimal API average (4.8 vs 4.83). Corrected comparison finds ZERO actual cache/count mismatches after cleanup. No real user rating was changed or backfilled.

## Automated verification

Follow-up: 40 backend review/controller/chat tests passed. Review/date tests: 12 passed; shared formatter plus review tests: 6 passed; formatter plus ranked directory tests: 6 passed. Scoped Flutter analysis found zero issues. Debug builds for each feature succeeded, and the final 369 APK using the original env.json was installed. Earlier independent 369 checks: 72 Flutter tests, 37 backend tests, 43 embedded PostgreSQL assertions. Migration 094 offline test passed. These counts overlap and must not be summed as distinct coverage.

## Observed emulator checks

1. 369 customer login with minimal synthetic account
2. 369 specialty QA and on-duty filters preserve server order
3. 369 unrated card shows Mới and unknown experience honestly
4. 369 negotiated fees and request sheet displayed
5. 369 explicit pull refresh removes newly off-duty profile
6. 368 pharmacist profile rating and menu both open My Reviews
7. 368 histogram and summary remain unfiltered while choosing 5-star and ≤2 filters
8. 368 infinite scroll loads beyond 20 and shows end-of-list
9. 368 review opens exact older session, saved note, call summary and read-only chat
10. 368 historical chat loads messages beyond 50
11. 368 newly submitted rating appears after pull refresh (46→47) and profile matches
12. 368 initial-load skeleton, error and retry recovery
13. 368 failed next page retains loaded cards and offers retry
14. 368 failed review page retry appends subsequent cards after backend recovery
15. 368 rebuilt history shows local readable dates, note/calls/chat remain read-only
16. 368 zero-review account state shows Chưa có đánh giá nào and zero histogram
17. 368 no-filter-matches screen is distinct and retains full 47-review summary
18. 368 reviews layout remains usable at Android font scale 1.3

## Cleanup and remaining limits

Six minimal example.invalid Auth accounts and their synthetic profiles/applications, 66 sessions, 55 messages, saved note, ended-call fixture, one unpaid test payment and actor-owned snapshot metadata were removed. Read-only verification returned zero fixture Auth/public users, profiles, applications, sessions, payments, calls and snapshots. No actual payment, settlement, provider call or uploaded document was created. Test credentials stayed in process memory and were discarded. Logs/ID-only test evidence remain ignored under backend/target.

The isolated QA backend had scheduled jobs and real FCM disabled and is stopped. Huy's backend on port 8080 was left running. The final mobile build uses the original backend configuration, is signed out, and Android font scale is restored to 1.0.

Two external integration checks remain blocked by existing configuration: user backend returns 503/4201 for unavailable payment provider and 503 for unavailable call provider. Dummy local URL signing verified checkout creation/current-fee/off-duty business rules without contacting a gateway. This does not prove provider payment or audio/video integration. Physical phones, actual provider payment/calls, push delivery and real network handoff remain unverified.
