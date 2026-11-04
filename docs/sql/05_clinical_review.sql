-- =============================================================================
-- Migration 05: Clinical Reviewer for Consultation-Quality Complaints (UC-93, UC-94)
-- =============================================================================

-- 1. Bổ sung cờ is_clinical_reviewer vào bảng pharmacist_profiles
ALTER TABLE public.pharmacist_profiles
    ADD COLUMN IF NOT EXISTS is_clinical_reviewer boolean NOT NULL DEFAULT false;

-- 2. Bổ sung cột priority vào bảng reports (để phân loại ca khẩn cấp UNSAFE)
ALTER TABLE public.reports
    ADD COLUMN IF NOT EXISTS priority varchar(20) NOT NULL DEFAULT 'NORMAL'
    CHECK (priority IN ('LOW', 'NORMAL', 'HIGH'));

-- 3. Tạo bảng report_assessments (Lưu đánh giá chuyên môn của Dược sĩ kiểm duyệt)
CREATE TABLE IF NOT EXISTS public.report_assessments (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    report_id           uuid NOT NULL REFERENCES public.reports(id) ON DELETE CASCADE,
    reviewer_id         uuid NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
    finding             varchar(30) CHECK (finding IN ('APPROPRIATE', 'MINOR_ISSUE', 'INAPPROPRIATE', 'UNSAFE', 'INSUFFICIENT_EVIDENCE')),
    rationale           text,
    status              varchar(20) NOT NULL DEFAULT 'CLAIMED' CHECK (status IN ('CLAIMED', 'COMPLETED')),
    request_info_notes  text,
    created_at          timestamptz NOT NULL DEFAULT now(),
    completed_at        timestamptz,
    locked_at           timestamptz,
    CONSTRAINT uq_report_assessments_report UNIQUE (report_id),
    CONSTRAINT chk_report_assessments_completed
        CHECK (status = 'CLAIMED' OR (finding IS NOT NULL AND rationale IS NOT NULL AND length(btrim(rationale)) > 0))
);

-- 4. Bật Row Level Security cho bảng report_assessments
ALTER TABLE public.report_assessments ENABLE ROW LEVEL SECURITY;

-- 5. Indexes hỗ trợ tra cứu theo reviewer và report
CREATE INDEX IF NOT EXISTS idx_report_assessments_reviewer
    ON public.report_assessments (reviewer_id, status);

CREATE INDEX IF NOT EXISTS idx_report_assessments_report
    ON public.report_assessments (report_id);

-- 6. Tự động khóa bản đánh giá chuyên môn (locked_at) khi Admin ra quyết định đóng khiếu nại (RESOLVED) (AC4)
CREATE OR REPLACE FUNCTION public.lock_report_assessment_on_resolve()
RETURNS TRIGGER AS $$
BEGIN
    IF NEW.status = 'RESOLVED' AND (OLD.status IS DISTINCT FROM 'RESOLVED') THEN
        UPDATE public.report_assessments
        SET locked_at = now()
        WHERE report_id = NEW.id AND locked_at IS NULL;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql SECURITY DEFINER;

DROP TRIGGER IF EXISTS trg_lock_report_assessment ON public.reports;
CREATE TRIGGER trg_lock_report_assessment
    AFTER UPDATE OF status ON public.reports
    FOR EACH ROW
    EXECUTE FUNCTION public.lock_report_assessment_on_resolve();
