-- =============================================================================
-- Migration 04: Admin Broadcast Push Notifications (broadcasts & broadcast_deliveries)
-- Chỉ truy cập từ Backend qua Supabase service_role (bật RLS, không mở policy cho anon/authenticated).
-- =============================================================================

CREATE TABLE IF NOT EXISTS public.broadcasts (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    title           varchar(100) NOT NULL,
    body            varchar(500) NOT NULL,
    target_audience varchar(20)  NOT NULL CHECK (target_audience IN ('ALL', 'PATIENT', 'PHARMACIST')),
    created_by      uuid         NOT NULL REFERENCES public.users(id),
    status          varchar(20)  NOT NULL DEFAULT 'SENDING' CHECK (status IN ('SENDING', 'COMPLETED', 'FAILED')),
    total_targets   integer      NOT NULL DEFAULT 0,
    success_count   integer      NOT NULL DEFAULT 0,
    failure_count   integer      NOT NULL DEFAULT 0,
    skipped_count   integer      NOT NULL DEFAULT 0,
    created_at      timestamptz  NOT NULL DEFAULT now(),
    sent_at         timestamptz
);

CREATE TABLE IF NOT EXISTS public.broadcast_deliveries (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    broadcast_id uuid        NOT NULL REFERENCES public.broadcasts(id) ON DELETE CASCADE,
    user_id      uuid        NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
    status       varchar(20) NOT NULL CHECK (status IN ('SUCCESS', 'FAILED', 'SKIPPED')),
    error_code   varchar(100),
    sent_at      timestamptz NOT NULL DEFAULT now()
);

-- Bật Row Level Security cho cả 2 bảng (không tạo policy để chặn truy cập trực tiếp qua anon/authenticated key)
ALTER TABLE public.broadcasts ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.broadcast_deliveries ENABLE ROW LEVEL SECURITY;

-- Indexes phục vụ phân trang lịch sử và tra cứu kết quả gửi theo chiến dịch
CREATE INDEX IF NOT EXISTS idx_broadcasts_created_at
    ON public.broadcasts (created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_broadcasts_status
    ON public.broadcasts (status);

-- Chỉ cho phép tối đa MỘT broadcast ở trạng thái SENDING tại một thời điểm.
-- Đảm bảo nguyên tử việc chặn gửi trùng (kiểm tra rồi insert ở backend không đủ khi có 2 request đồng thời).
-- Backend trả 409 khi insert vi phạm (SQLSTATE 23505).
CREATE UNIQUE INDEX IF NOT EXISTS uq_broadcasts_single_sending
    ON public.broadcasts ((true))
    WHERE status = 'SENDING';

CREATE INDEX IF NOT EXISTS idx_broadcast_deliveries_broadcast_id
    ON public.broadcast_deliveries (broadcast_id, status, sent_at DESC);
