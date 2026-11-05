> Current status: Huy applied 092/093/094; live API/emulator/snapshot verification passed and fixtures were cleaned. The earlier cached-rating warning was a false positive. See DFOI-368-369-Live-QA-2026-11-05.md for the superseding acceptance record and remaining provider/physical-phone limits. Older pending statements below describe the original handoff.

# DFOI-369 backend handoff

5 November2026. Independent feature/dfoi-369-pharmacist-ranking from origin/dev347d89a. Earlier368 pushed and verified before369: backendf187265/mobile1847034. No368 code dependency.

GET /api/v1/consultations/pharmacists?ranking=ranked-v1&cursor=... uses dedicated service-only consultation_ranked_directory_api, actor from verified JWT. Legacy calls without ranking retain original UUID afterId. Sessions/pending UUID validation unchanged. Ranked DTO exposes nextCursor,snapshotCursor,expiresAt. Fees hydrate from current negotiated consultation_fees; no ranking-derived prices. Existing payment RPCs retain current eligibility/availability/fee checks.

Huy-manual setup: apply mobile migrations/093_ranked_directory.sql before starting this backend; then matching mobile. Independent of092. See mobile docs/DFOI-369-handoff.md for exact setup/rollback/manual SQL/phone matrix and SRS supplement. No shared DB writes/startup/fixtures/jobs executed. Prepared write-capable snapshot/cleanup/manual scripts remain for Huy. No new env config. Legacy backend rollback requires client rollback first.

Executed: Controller13,Repository6,Decision8,Checkout10 =37 mocked backend tests passed. Mobile scoped analysis zero issues,72 scoped Flutter tests. Isolated PGlite actual093 migration twice and43 PostgreSQL assertions passed (not hosted or concurrent multi-instance acceptance). Manual hosted setup and phone checks PENDING; one existing cached-rating discrepancy found read-only during368 remains for manual investigation. No merge/deploy/Jira changes. Unrelated scripts preserved.
