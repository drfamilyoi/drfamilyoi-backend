-- =============================================================================
-- Migration 09: Complaint categories, routing queues, assignment & audit events
-- =============================================================================
-- MỤC ĐÍCH
--   1. Mở rộng bảng public.reports với các cột phân loại và định tuyến:
--      - category (text, nullable cho dữ liệu cũ)
--      - queue (text: CLINICAL, FINANCE, SAFETY, SUPPORT)
--      - priority (text: HIGH, NORMAL, LOW)
--      - assigned_to (uuid FK -> public.users.id)
--      - target_pharmacist_id (uuid FK -> public.users.id)
--   2. Tạo bảng public.report_routing_rules lưu quy tắc định tuyến theo
--      (sender_role, category) -> (queue, default_priority) và seed đủ 11 cặp chuẩn.
--   3. Tạo bảng public.report_events lưu lịch sử định tuyến và phân công
--      (ROUTED, CLAIMED, UNASSIGNED, REASSIGNED, RECLASSIFIED).
--   4. Bật Row Level Security (RLS) cho các bảng mới (chỉ service_role truy cập).
--   5. Tạo các index phục vụ lọc hàng chờ, sắp xếp ổn định và tra cứu theo người phụ trách.
--
-- THỨ TỰ CHẠY
--   1. Chạy toàn bộ file này trong Supabase SQL Editor (idempotent, chạy lại nhiều lần không lỗi).
--   2. Chạy các câu POST-CHECK ở cuối file để kiểm tra.
--   3. (Tuỳ chọn sau khi duyệt bảng ánh xạ) Chạy phần BACKFILL DỮ LIỆU CŨ đang để trong comment.
--   4. Deploy backend.
-- =============================================================================

-- -----------------------------------------------------------------------------
-- 1. Mở rộng bảng public.reports
-- -----------------------------------------------------------------------------
ALTER TABLE public.reports
    ADD COLUMN IF NOT EXISTS category text NULL,
    ADD COLUMN IF NOT EXISTS queue text NULL,
    ADD COLUMN IF NOT EXISTS priority varchar(20) NULL DEFAULT 'NORMAL',
    ADD COLUMN IF NOT EXISTS assigned_to uuid NULL REFERENCES public.users(id) ON DELETE SET NULL,
    ADD COLUMN IF NOT EXISTS target_pharmacist_id uuid NULL REFERENCES public.users(id) ON DELETE SET NULL;

-- Cho phép priority nhận NULL cho dữ liệu cũ nếu cần, đồng thời chuẩn hoá CHECK constraint
ALTER TABLE public.reports
    ALTER COLUMN priority DROP NOT NULL;

ALTER TABLE public.reports
    DROP CONSTRAINT IF EXISTS reports_category_check;
ALTER TABLE public.reports
    ADD CONSTRAINT reports_category_check
    CHECK (category IS NULL OR category IN (
        'CONSULTATION_QUALITY',
        'PHARMACIST_CONDUCT',
        'PATIENT_CONDUCT',
        'SAFETY',
        'PAYMENT',
        'PAYOUT',
        'TECHNICAL',
        'OTHER'
    ));

ALTER TABLE public.reports
    DROP CONSTRAINT IF EXISTS reports_queue_check;
ALTER TABLE public.reports
    ADD CONSTRAINT reports_queue_check
    CHECK (queue IS NULL OR queue IN ('CLINICAL', 'FINANCE', 'SAFETY', 'SUPPORT'));

ALTER TABLE public.reports
    DROP CONSTRAINT IF EXISTS reports_priority_check;
ALTER TABLE public.reports
    ADD CONSTRAINT reports_priority_check
    CHECK (priority IS NULL OR priority IN ('HIGH', 'NORMAL', 'LOW'));

COMMENT ON COLUMN public.reports.category IS
    'Danh mục khiếu nại chuẩn hoá theo vai trò người gửi (PATIENT / PHARMACIST). Null cho dữ liệu cũ trước khi backfill.';
COMMENT ON COLUMN public.reports.queue IS
    'Hàng chờ xử lý nội bộ của Admin: CLINICAL, FINANCE, SAFETY, SUPPORT.';
COMMENT ON COLUMN public.reports.priority IS
    'Độ ưu tiên: HIGH, NORMAL, LOW. Khi sắp xếp hàng chờ: SAFETY được ghim đầu, sau đó HIGH -> NORMAL -> LOW, rồi created_at ASC, id ASC.';
COMMENT ON COLUMN public.reports.assigned_to IS
    'Admin đang nhận xử lý khiếu nại (claim/reassign).';
COMMENT ON COLUMN public.reports.target_pharmacist_id IS
    'Dược sĩ bị phản ánh (suy ra từ consultation_sessions.pharmacist_id khi người gửi là PATIENT; NULL khi dược sĩ là người gửi).';


-- -----------------------------------------------------------------------------
-- 2. Bảng quy tắc định tuyến public.report_routing_rules
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.report_routing_rules (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    sender_role      varchar(20) NOT NULL CHECK (sender_role IN ('PATIENT', 'PHARMACIST')),
    category         varchar(40) NOT NULL CHECK (category IN (
        'CONSULTATION_QUALITY',
        'PHARMACIST_CONDUCT',
        'PATIENT_CONDUCT',
        'SAFETY',
        'PAYMENT',
        'PAYOUT',
        'TECHNICAL',
        'OTHER'
    )),
    queue            varchar(20) NOT NULL CHECK (queue IN ('CLINICAL', 'FINANCE', 'SAFETY', 'SUPPORT')),
    default_priority varchar(20) NOT NULL DEFAULT 'NORMAL' CHECK (default_priority IN ('HIGH', 'NORMAL', 'LOW')),
    updated_by       uuid NULL REFERENCES public.users(id) ON DELETE SET NULL,
    updated_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_report_routing_rules_sender_category UNIQUE (sender_role, category)
);

ALTER TABLE public.report_routing_rules ENABLE ROW LEVEL SECURITY;

COMMENT ON TABLE public.report_routing_rules IS
    'Bảng cấu hình định tuyến khiếu nại theo (sender_role, category) -> (queue, default_priority). Chỉ áp dụng cho khiếu nại mới hoặc khi reclassify.';

-- Seed đầy đủ 11 cặp (sender_role, category)
INSERT INTO public.report_routing_rules (sender_role, category, queue, default_priority)
VALUES
    -- PATIENT (6 categories)
    ('PATIENT', 'CONSULTATION_QUALITY', 'CLINICAL', 'NORMAL'),
    ('PATIENT', 'PHARMACIST_CONDUCT',   'SUPPORT',  'NORMAL'),
    ('PATIENT', 'SAFETY',               'SAFETY',   'HIGH'),
    ('PATIENT', 'PAYMENT',              'FINANCE',  'NORMAL'),
    ('PATIENT', 'TECHNICAL',            'SUPPORT',  'NORMAL'),
    ('PATIENT', 'OTHER',                'SUPPORT',  'NORMAL'),
    -- PHARMACIST (5 categories)
    ('PHARMACIST', 'PAYOUT',            'FINANCE',  'NORMAL'),
    ('PHARMACIST', 'PATIENT_CONDUCT',   'SUPPORT',  'NORMAL'),
    ('PHARMACIST', 'SAFETY',            'SAFETY',   'HIGH'),
    ('PHARMACIST', 'TECHNICAL',         'SUPPORT',  'NORMAL'),
    ('PHARMACIST', 'OTHER',             'SUPPORT',  'NORMAL')
ON CONFLICT (sender_role, category) DO NOTHING;


-- -----------------------------------------------------------------------------
-- 3. Bảng sự kiện kiểm toán định tuyến & phân công public.report_events
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.report_events (
    id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    report_id  uuid NOT NULL REFERENCES public.reports(id) ON DELETE CASCADE,
    type       varchar(20) NOT NULL CHECK (type IN ('ROUTED', 'CLAIMED', 'UNASSIGNED', 'REASSIGNED', 'RECLASSIFIED')),
    actor_id   uuid NULL REFERENCES public.users(id) ON DELETE SET NULL,
    from_value text NULL,
    to_value   text NULL,
    reason     text NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE public.report_events ENABLE ROW LEVEL SECURITY;

COMMENT ON TABLE public.report_events IS
    'Lịch sử sự kiện định tuyến, nhận ca (claim), bỏ nhận (unassign), chuyển giao (reassign) và phân loại lại (reclassify) của khiếu nại.';


-- -----------------------------------------------------------------------------
-- 4. Indexes
-- -----------------------------------------------------------------------------
CREATE INDEX IF NOT EXISTS idx_reports_queue_priority_created_id
    ON public.reports (queue, priority, created_at, id);

CREATE INDEX IF NOT EXISTS idx_reports_assigned_to
    ON public.reports (assigned_to);

CREATE INDEX IF NOT EXISTS idx_reports_target_pharmacist_id
    ON public.reports (target_pharmacist_id);

CREATE INDEX IF NOT EXISTS idx_report_events_report_created
    ON public.report_events (report_id, created_at DESC);


-- =============================================================================
-- 5. BACKFILL DỮ LIỆU CŨ (ĐỂ TRONG COMMENT — CHỈ CHẠY SAU KHI DUYỆT BẢNG ÁNH XẠ)
-- =============================================================================
-- Đề xuất ánh xạ từ cột `topic` cũ + vai trò người gửi (`users.role`):
--   - topic = 'CONSULTATION' (người gửi PATIENT)    -> category = 'CONSULTATION_QUALITY', queue = 'CLINICAL'
--   - topic = 'CONSULTATION' (người gửi PHARMACIST) -> category = 'PATIENT_CONDUCT',      queue = 'SUPPORT'
--   - topic = 'PAYMENT'      (người gửi PATIENT)    -> category = 'PAYMENT',              queue = 'FINANCE'
--   - topic = 'PAYMENT'      (người gửi PHARMACIST) -> category = 'PAYOUT',               queue = 'FINANCE'
--   - topic = 'TECHNICAL'                           -> category = 'TECHNICAL',            queue = 'SUPPORT'
--   - topic = 'OTHER' (hoặc giá trị khác)           -> category = 'OTHER',                queue = 'SUPPORT'
--
-- /*
-- UPDATE public.reports r
-- SET
--     category = CASE
--         WHEN r.topic = 'CONSULTATION' AND u.role = 'PHARMACIST' THEN 'PATIENT_CONDUCT'
--         WHEN r.topic = 'CONSULTATION'                           THEN 'CONSULTATION_QUALITY'
--         WHEN r.topic = 'PAYMENT'      AND u.role = 'PHARMACIST' THEN 'PAYOUT'
--         WHEN r.topic = 'PAYMENT'                                THEN 'PAYMENT'
--         WHEN r.topic = 'TECHNICAL'                              THEN 'TECHNICAL'
--         ELSE 'OTHER'
--     END,
--     queue = CASE
--         WHEN r.topic = 'CONSULTATION' AND coalesce(u.role, 'PATIENT') <> 'PHARMACIST' THEN 'CLINICAL'
--         WHEN r.topic = 'PAYMENT'                                                      THEN 'FINANCE'
--         ELSE 'SUPPORT'
--     END,
--     priority = coalesce(r.priority, 'NORMAL'),
--     target_pharmacist_id = CASE
--         WHEN coalesce(u.role, 'PATIENT') <> 'PHARMACIST' THEN cs.pharmacist_id
--         ELSE NULL
--     END
-- FROM public.users u
-- LEFT JOIN public.consultation_sessions cs ON cs.id = r.session_id
-- WHERE r.reporter_id = u.id
--   AND r.category IS NULL;
-- */


-- =============================================================================
-- POST-CHECK (chạy sau khi chạy migration này)
-- =============================================================================
-- a) Kiểm tra các cột mới trên bảng reports:
--   select column_name, data_type, is_nullable
--   from information_schema.columns
--   where table_schema = 'public' and table_name = 'reports'
--     and column_name in ('category', 'queue', 'priority', 'assigned_to', 'target_pharmacist_id');
--
-- b) Kiểm tra 11 quy tắc định tuyến đã được seed:
--   select sender_role, category, queue, default_priority
--   from public.report_routing_rules
--   order by sender_role, category;
--
-- c) Kiểm tra bảng report_events và RLS:
--   select tablename, rowsecurity
--   from pg_tables
--   where schemaname = 'public' and tablename in ('report_routing_rules', 'report_events');
