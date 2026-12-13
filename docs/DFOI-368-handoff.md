# DFOI-368 backend

5 November 2026. feature/dfoi-368-my-reviews from origin/dev 347d89a. Authenticated optional minRating/maxRating filters use a separate service-only RPC; legacy unfiltered calls retain the original signature. Exact reviewed consultation history uses actor/sub binding, UUID and sequence validation; SQL enforces role/ownership/COMPLETED/rated state.

Huy-manual prerequisite: apply mobile migrations/092_my_reviews.sql before running this backend. See mobile docs/DFOI-368-handoff.md for precise order, rollback and phone checklist. No new config. No shared database writes/startup/fixtures executed. READ ONLY schema inspected; one existing rating-cache discrepancy needs manual investigation. No merge/deploy/Jira changes.

Executed offline: ConsultationWorkspaceControllerTest 19, ConsultationControllerTest 11, ConsultationChatControllerTest 10; all 40 passed. These are mocked PostgREST tests, not hosted database acceptance. Mobile scoped analysis and 20 tests passed; SQL/PLpgSQL syntax parsed only. Full database/phone matrix pending. Local unrelated scripts remain excluded.
