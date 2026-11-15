-- =============================================================================
-- Migration 11: Admin assign / unassign Clinical Reviewer for reports
-- =============================================================================
-- MỤC ĐÍCH
--   1. Mở rộng constraint `report_events_type_check` trên public.report_events để hỗ trợ
--      các sự kiện REVIEWER_ASSIGNED và REVIEWER_UNASSIGNED.
--   2. Bổ sung cột assigned_at, assigned_by trên public.report_assessments (lưu vết Admin
--      chỉ định kiểm duyệt viên chuyên môn).
--
-- THỨ TỰ CHẠY
--   1. Chạy sau 05_clinical_review.sql và 09_report_routing.sql.
--   2. Idempotent: có thể chạy lại nhiều lần không lỗi.
-- =============================================================================

-- 1. Mở rộng kiểu và CHECK constraint cho public.report_events.type
ALTER TABLE public.report_events
    ALTER COLUMN type TYPE varchar(30);

ALTER TABLE public.report_events
    DROP CONSTRAINT IF EXISTS report_events_type_check;

ALTER TABLE public.report_events
    ADD CONSTRAINT report_events_type_check
    CHECK (type IN (
        'ROUTED',
        'CLAIMED',
        'UNASSIGNED',
        'REASSIGNED',
        'RECLASSIFIED',
        'REVIEWER_ASSIGNED',
        'REVIEWER_UNASSIGNED'
    ));

-- 2. Bổ sung metadata phân công trên public.report_assessments
ALTER TABLE public.report_assessments
    ADD COLUMN IF NOT EXISTS assigned_at timestamptz NULL,
    ADD COLUMN IF NOT EXISTS assigned_by uuid NULL REFERENCES public.users(id) ON DELETE SET NULL;

UPDATE public.report_assessments
SET assigned_at = created_at
WHERE assigned_at IS NULL;

-- Post-check queries:
-- SELECT conname, pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'report_events_type_check';
-- SELECT column_name, data_type FROM information_schema.columns
--  WHERE table_schema = 'public' AND table_name = 'report_assessments'
--    AND column_name IN ('assigned_at', 'assigned_by');
