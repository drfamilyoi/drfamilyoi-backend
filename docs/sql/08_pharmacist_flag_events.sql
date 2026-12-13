-- =============================================================================
-- Migration 08: Repeat-complaint flag per pharmacist with dismiss
-- =============================================================================
-- MỤC ĐÍCH
--   1. Tạo bảng pharmacist_flag_events để lưu lịch sử gắn cờ (RAISED) và bỏ qua (DISMISSED).
--   2. Bổ sung cấu hình repeat_complaint_threshold (mặc định 3) và
--      repeat_complaint_window_days (mặc định 30) vào platform_settings.
--   3. Bổ sung cột resolved_at vào reports và trigger tự động cập nhật mốc thời gian
--      Admin ra quyết định chuyển khiếu nại sang RESOLVED.
--   4. Cung cấp hàm RPC raise_pharmacist_flag() nguyên tử tránh raise trùng khi hai
--      quyết định khiếu nại đồng thời vượt ngưỡng.
--
-- THỨ TỰ CHẠY
--   1. Chạy file này trên Supabase SQL Editor. Chạy lại nhiều lần không lỗi (idempotent).
--   2. Chạy các câu POST-CHECK ở cuối file để xác nhận.
--   3. Deploy backend.
-- =============================================================================

-- -----------------------------------------------------------------------------
-- 1. Bảng pharmacist_flag_events
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.pharmacist_flag_events (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    pharmacist_id uuid NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
    type          varchar(20) NOT NULL CHECK (type IN ('RAISED', 'DISMISSED')),
    reason        text NULL,
    actor_id      uuid NULL REFERENCES public.users(id) ON DELETE SET NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT chk_pharmacist_flag_events_dismissed_reason
        CHECK (type <> 'DISMISSED' OR (reason IS NOT NULL AND length(btrim(reason)) >= 10 AND length(btrim(reason)) <= 500))
);

-- RLS: chỉ service_role của backend được đọc/ghi
ALTER TABLE public.pharmacist_flag_events ENABLE ROW LEVEL SECURITY;

CREATE INDEX IF NOT EXISTS idx_pharmacist_flag_events_pharmacist_created
    ON public.pharmacist_flag_events (pharmacist_id, created_at DESC);

COMMENT ON TABLE public.pharmacist_flag_events IS
    'Lịch sử gắn cờ cảnh báo khiếu nại lặp lại (RAISED) và quyết định bỏ qua (DISMISSED) của Admin.';
COMMENT ON COLUMN public.pharmacist_flag_events.type IS
    'Loại sự kiện: RAISED (hệ thống gắn cờ), DISMISSED (Admin bỏ qua cờ kèm lý do).';
COMMENT ON COLUMN public.pharmacist_flag_events.reason IS
    'Lý do Admin bỏ qua cờ (bắt buộc từ 10 đến 500 ký tự khi type = DISMISSED).';
COMMENT ON COLUMN public.pharmacist_flag_events.actor_id IS
    'Admin thực hiện bỏ qua cờ (null khi hệ thống raise cờ).';


-- -----------------------------------------------------------------------------
-- 2. Cấu hình ngưỡng & cửa sổ trong platform_settings
-- -----------------------------------------------------------------------------
ALTER TABLE public.platform_settings
    ADD COLUMN IF NOT EXISTS repeat_complaint_threshold integer NOT NULL DEFAULT 3;

ALTER TABLE public.platform_settings
    ADD COLUMN IF NOT EXISTS repeat_complaint_window_days integer NOT NULL DEFAULT 30;

COMMENT ON COLUMN public.platform_settings.repeat_complaint_threshold IS
    'Ngưỡng số khiếu nại upheld trong cửa sổ ngày để gắn cờ dược sĩ (mặc định 3).';
COMMENT ON COLUMN public.platform_settings.repeat_complaint_window_days IS
    'Cửa sổ thời gian (tính theo ngày ra quyết định, múi giờ VN) để đếm khiếu nại upheld (mặc định 30 ngày).';


-- -----------------------------------------------------------------------------
-- 3. Cột resolved_at trên bảng reports và trigger lưu thời điểm Admin quyết định
-- -----------------------------------------------------------------------------
ALTER TABLE public.reports
    ADD COLUMN IF NOT EXISTS resolved_at timestamptz NULL;

COMMENT ON COLUMN public.reports.resolved_at IS
    'Thời điểm Admin ra quyết định giải quyết khiếu nại (chuyển sang RESOLVED). Dùng để tính cửa sổ 30 ngày.';

CREATE OR REPLACE FUNCTION public.set_report_resolved_at()
RETURNS TRIGGER AS $$
BEGIN
    IF NEW.status = 'RESOLVED' AND (TG_OP = 'INSERT' OR OLD.status IS DISTINCT FROM 'RESOLVED') THEN
        IF NEW.resolved_at IS NULL THEN
            NEW.resolved_at = now();
        END IF;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_set_report_resolved_at ON public.reports;
CREATE TRIGGER trg_set_report_resolved_at
    BEFORE INSERT OR UPDATE OF status ON public.reports
    FOR EACH ROW
    EXECUTE FUNCTION public.set_report_resolved_at();

-- Khởi tạo resolved_at cho các ca RESOLVED cũ từ trước (nếu có)
UPDATE public.reports
SET resolved_at = updated_at
WHERE status = 'RESOLVED' AND resolved_at IS NULL;


-- -----------------------------------------------------------------------------
-- 4. RPC raise_pharmacist_flag() nguyên tử
-- -----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.raise_pharmacist_flag(
    p_pharmacist_id uuid,
    p_reason text DEFAULT NULL
)
RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO 'public'
AS $$
DECLARE
    v_latest_type text;
BEGIN
    -- Advisory lock theo hash của pharmacist_id để ngăn chặn raise trùng lặp đồng thời
    PERFORM pg_advisory_xact_lock(hashtext(p_pharmacist_id::text));

    SELECT type INTO v_latest_type
    FROM public.pharmacist_flag_events
    WHERE pharmacist_id = p_pharmacist_id
    ORDER BY created_at DESC, id DESC
    LIMIT 1;

    -- Nếu cờ hiện tại đã là RAISED thì không raise lặp lại
    IF v_latest_type = 'RAISED' THEN
        RETURN false;
    END IF;

    INSERT INTO public.pharmacist_flag_events (pharmacist_id, type, reason, actor_id, created_at)
    VALUES (p_pharmacist_id, 'RAISED', p_reason, NULL, now());

    RETURN true;
END;
$$;

REVOKE ALL ON FUNCTION public.raise_pharmacist_flag(uuid, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.raise_pharmacist_flag(uuid, text) TO postgres, service_role;


-- =============================================================================
-- POST-CHECK (chạy sau khi chạy file trên Supabase)
-- =============================================================================
-- a) Bảng và cột đã có:
--   select table_name, column_name, data_type
--   from information_schema.columns
--   where table_schema = 'public'
--     and (
--       (table_name = 'pharmacist_flag_events' and column_name in ('id','pharmacist_id','type','reason','actor_id','created_at'))
--       or (table_name = 'platform_settings' and column_name in ('repeat_complaint_threshold','repeat_complaint_window_days'))
--       or (table_name = 'reports' and column_name = 'resolved_at')
--     );
--
-- b) Thử gọi RPC raise_pharmacist_flag trong transaction rồi rollback:
--   begin;
--   select public.raise_pharmacist_flag((select user_id from public.pharmacist_profiles limit 1), 'Test raise');
--   select * from public.pharmacist_flag_events where reason = 'Test raise';
--   rollback;
