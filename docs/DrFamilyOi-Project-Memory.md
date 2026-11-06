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


6 November 2026 — Publication authorized by Huy completed. Opened ready-for-review PRs into dev: mobile https://github.com/drfamilyoi/drfamilyoi-mobile/pull/126 and backend https://github.com/drfamilyoi/drfamilyoi-backend/pull/66. Published implementation/QA checkpoints mobile210bc4285fe15f97301168f3764803b00f7aeb5b and backendb89bfd34a4f8e89d35a9486519e7e2163e6d5e6e; subsequent documentation checkpoint records these links. Connector returned404, so existing Git credential authentication was used for GitHub REST; no token was logged or persisted. No merge/deploy/Jira transition. All11test identities cleaned, emulator signed out, original unrelated files preserved.69live assertions/15emulator observations; management30s scroll/confirmation reset and374quota dependency disclosed in both PRs.
5 November2026: all three original dev folders pulled; all work now confined to them under Huy’s updated instruction. Original unrelated scripts and mobile lockfile preserved; temporary worktrees removed.

368 implemented/verified/pushed before369: backendf1872654737c407d91f95058f59294cbaaa123f1/mobile18470344529593d9a0ebc0dc0698a6447e46dc79, feature/dfoi-368-my-reviews. 40backend/20mobile tests pass. Manual092/device checks and one cached-rating discrepancy investigation pending.

369 independent feature/dfoi-369-pharmacist-ranking from fresh origin/dev347d89a. Dedicated ranked cursor/RPC path, current fee hydration and compatible legacy UUID paging. 37backend tests pass (Controller13,Repository6,Decision8,Checkout10). Mobile72tests/scoped analysis and43 isolated PostgreSQL assertions pass. Handoff: DFOI-369-handoff.md; full setup/SRS supplement in mobile docs. No shared writes/startup, merge,deploy,Jira transitions or lifecycle restoration. Manual093,hosted concurrent-instance/database and phone readiness remain pending. External Downloads documentation unchanged under latest folder restriction.

## Verified publication — 5 November 2026

DFOI-369 implementation commits pushed and remote tips independently verified: backend `2faa81ff8ed7b676013b212369fe77d6c60f78ed`, mobile `dba1d19f667a40aaf1ca7e159a0abf8dc96c96a0` on `feature/dfoi-369-pharmacist-ranking`. Both branches retain their origin/dev merge bases and contain no 368 code. Earlier 368 tips backend `f187265` / mobile `1847034` were verified before 369 began. This documentation checkpoint follows the verified implementation push; hosted/device acceptance remains pending.


## 5 November 2026 — live QA follow-up (supersedes earlier pending status)

Huy manually applied 092/093/094. Authorized live verification: 66 API assertions and 18 emulator observations passed, including multi-instance/restart/concurrent snapshot tests and exact old review history. Fixed readable review-history dates and decimal rating display (368 mobile145992d); 369 adds matching formatter and migration094 payment-constraint compatibility (Huy applied). Earlier cached-rating warning was a precision false positive; corrected audit has zero mismatches, no real-data backfill. Six dummy accounts and all owned fixtures cleaned; zero residual users/profiles/applications/sessions/payments/calls/snapshots verified. Original backend remains running, isolated QA backend stopped, original mobile env restored, final369 debug APK installed signed out. Real payment/call providers are unavailable in current backend config; provider/physical-phone/push/network-handoff acceptance remains pending. No merge/deploy/Jira changes. Detailed evidence: DFOI-092-093-Verification-2026-11-05.md (mobile), DFOI-368-369-Live-QA-2026-11-05.md (backend). Existing unrelated changes preserved.

## 5 November 2026 — PRs opened into dev

Huy authorized PR creation for both tickets. Created separate ready-for-review PRs: mobile DFOI-368 https://github.com/drfamilyoi/drfamilyoi-mobile/pull/124 and DFOI-369 https://github.com/drfamilyoi/drfamilyoi-mobile/pull/125; backend DFOI-368 https://github.com/drfamilyoi/drfamilyoi-backend/pull/64 and DFOI-369 https://github.com/drfamilyoi/drfamilyoi-backend/pull/65. All target dev; no merge or deployment performed. Feature-to-feature merge simulation found only the two shared project documentation files conflict; application code merges cleanly. Combine both documentation histories when merging the second ticket and run combined checks. Provider payments/calls are outside these tickets acceptance scope. Existing unrelated working changes preserved.
# Project memory continuation

5 November 2026: DFOI-368 implemented; 40 backend mocked tests pass. Manual migration/live/device checks pending. See DFOI-368-handoff.md. All three original dev folders pulled; temporary worktrees removed under Huy’s latest folder constraint. No external docs updated.
