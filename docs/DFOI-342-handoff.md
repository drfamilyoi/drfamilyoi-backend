# DFOI-342 backend handoff — 5 November 2026

Local branch `feature/dfoi-342-single-family-group`, base origin/dev347d89a.
Checkpoint `8e26a973381cd55e5f55bece84159168e5e09f1a` rechecks claimed missed-dose
caregiver membership and current token via service-only `family_alert_target`
immediately before delivery. Failed/null checks skip sending; no cached fallback.
Payload binds recipientId explicitly, and visible copy is generic to avoid stale
health disclosure in externally delayed delivery. FCM messages cannot be recalled
transactionally; opening data still uses current authorization.

Requires mobile migration095 **before backend deployment**. Missing RPC fails closed
for that alert; do not deploy before Huy's manual setup. No backend listener or jobs
were started by this task. No broad family CRUD/subscription redesign was added.

70 offline tests pass across MissedDoseJobTest (seven), FamilyControllerTest,
InboxTest, ConsultationCoverageServiceTest, SupabaseConsultationCoverageReaderTest,
SubscriptionServiceTest and SubscriptionLifecycleTest. HTTP/FCM are mocked.

Full atomic cleanup/migration order, exact reviewed preview, race/security matrix,
phone checklist, SRS supplement and per-AC status are in the original mobile repo:
`docs/DFOI-342-VERIFICATION.md`. Its source checkpoints are
`fd4aba584c2e1a8bde53166114f8598aa693224a` (SQL/cleanup) and
`4f61d00d5cd81425947681e9a84b783a2357113a` (mobile flows).

Shared DB/migration/cleanup/device/race acceptance remain unperformed. AC7's actual
quota balance preservation and no-return behavior are blocked by374; no quota table
exists on inspected shared DB. No push/merge/deploy/Jira changes are authorized.
Unrelated untracked scripts/consultations/__pycache__ and scripts/lifecycle preserved.


## 6 November live acceptance update

[Actual live API/emulator results and cleanup](DFOI-342-LIVE-QA-2026-11-06.md) supersede earlier pending live-race/emulator statuses.69 live assertions/15emulator observations passed; all11fixtures removed. AC7 quota remains blocked. Observed30s management scroll/confirmation reset is disclosed for follow-up. No migrations executed in this test-only follow-up.
