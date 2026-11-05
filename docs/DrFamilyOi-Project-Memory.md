# Project memory — repository continuation

5 November 2026: DFOI-342 local notification guard committed as
`8e26a973381cd55e5f55bece84159168e5e09f1a`, branch
`feature/dfoi-342-single-family-group` from fresh origin/dev347d89a. No unmerged
368/369 code imported; their branches and untracked user scripts preserved.
70 focused mocked backend tests pass. Family membership SQL and mobile changes are
in the original mobile repository; require Huy's manual atomic cleanup+095 before
deploying this backend. No shared write/startup/job/push/merge/deploy/Jira mutation.
Actual DB concurrency/device checks pending;374 quota acceptance blocked.

Index: [DFOI-342 handoff](DFOI-342-handoff.md),
[workload continuation](DrFamilyOi-Jira-Workload.md). Global Downloads notes were
read but not modified under the user's repository-only write restriction.


6 November 2026 — Huy authorized live fixtures/API/emulator tests and publication. Completed69 live API/preservation/cleanup assertions (48 before cleanup) and15 emulator observations, including actual concurrent create/join/last-seat races, invite security, immediate leave/access revocation, disband and account switch. All11 dummy Auth identities/profiles and related data/sessions removed; original protected fingerprints unchanged and final read-only DB has50users/6groups/4links, zero conflicts/overcapacity. Emulator signed out; no migration/schema/config/job/deploy changes. Management30s polling resets scroll/confirmation (observed UX follow-up; product code unchanged in this test-only phase). AC7 quota blocked by374; physical provider/push untested. Evidence: docs/DFOI-342-LIVE-QA-2026-11-06.md and mobile scripts/family/dfoi342_live_qa_receipt.json.
