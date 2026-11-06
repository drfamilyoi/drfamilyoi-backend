-- =============================================================================
-- [Admin] Dashboard time filters (DFOI-224 / DFOI-288)
-- 2 hàm RPC gộp dữ liệu trực tiếp trên Postgres theo múi giờ Asia/Ho_Chi_Minh:
--   1. public.get_dashboard_sessions(p_granularity text, p_anchor date)
--   2. public.get_dashboard_revenue(p_granularity text, p_anchor date)
-- Dùng date_trunc(granularity, ts AT TIME ZONE 'Asia/Ho_Chi_Minh') + generate_series
-- để điền 0 cho bucket trống.
-- =============================================================================

CREATE INDEX IF NOT EXISTS idx_consultation_sessions_created_status
    ON public.consultation_sessions (created_at, status);

CREATE INDEX IF NOT EXISTS idx_payments_paid_at_status_purpose
    ON public.payments (paid_at, status, purpose)
    WHERE paid_at IS NOT NULL;

-- -----------------------------------------------------------------------------
-- 1. RPC thống kê phiên tư vấn theo kỳ: day (30), week (12), month (12), year (5)
-- -----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.get_dashboard_sessions(
    p_granularity text,
    p_anchor date DEFAULT ((now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date)
)
RETURNS jsonb
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_granularity text := lower(trim(coalesce(p_granularity, '')));
    v_today date := (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date;
    v_effective_anchor date;
    v_anchor_bucket timestamp;
    v_window_start timestamp;
    v_window_end_excl timestamp;
    v_prev_start timestamp;
    v_prev_end_excl timestamp;
    v_step interval;
    v_from_date date;
    v_to_date date;
    v_buckets jsonb;
    v_total bigint := 0;
    v_prev_total bigint := 0;
    v_growth numeric;
BEGIN
    IF v_granularity NOT IN ('day', 'week', 'month', 'year') THEN
        RAISE EXCEPTION 'invalid: granularity must be day, week, month or year'
            USING ERRCODE = 'P0001';
    END IF;

    v_effective_anchor := LEAST(coalesce(p_anchor, v_today), v_today);
    v_anchor_bucket := date_trunc(v_granularity, v_effective_anchor::timestamp);

    CASE v_granularity
        WHEN 'day' THEN
            v_step := INTERVAL '1 day';
            v_window_start := v_anchor_bucket - INTERVAL '29 days';
            v_window_end_excl := v_anchor_bucket + INTERVAL '1 day';
            v_prev_start := v_window_start - INTERVAL '30 days';
            v_prev_end_excl := v_window_start;
        WHEN 'week' THEN
            v_step := INTERVAL '1 week';
            v_window_start := v_anchor_bucket - INTERVAL '11 weeks';
            v_window_end_excl := v_anchor_bucket + INTERVAL '1 week';
            v_prev_start := v_window_start - INTERVAL '12 weeks';
            v_prev_end_excl := v_window_start;
        WHEN 'month' THEN
            v_step := INTERVAL '1 month';
            v_window_start := v_anchor_bucket - INTERVAL '11 months';
            v_window_end_excl := v_anchor_bucket + INTERVAL '1 month';
            v_prev_start := v_window_start - INTERVAL '12 months';
            v_prev_end_excl := v_window_start;
        WHEN 'year' THEN
            v_step := INTERVAL '1 year';
            v_window_start := v_anchor_bucket - INTERVAL '4 years';
            v_window_end_excl := v_anchor_bucket + INTERVAL '1 year';
            v_prev_start := v_window_start - INTERVAL '5 years';
            v_prev_end_excl := v_window_start;
    END CASE;

    v_from_date := v_window_start::date;
    v_to_date := (v_window_end_excl - INTERVAL '1 day')::date;

    WITH series AS (
        SELECT gs AS bucket_ts
        FROM generate_series(v_window_start, v_anchor_bucket, v_step) AS gs
    ),
    agg AS (
        SELECT
            date_trunc(v_granularity, s.created_at AT TIME ZONE 'Asia/Ho_Chi_Minh') AS bucket_ts,
            count(*) FILTER (WHERE s.status = 'COMPLETED') AS completed,
            count(*) FILTER (WHERE s.status IN ('CANCELLED', 'REJECTED')) AS cancelled,
            count(*) FILTER (WHERE s.status = 'EXPIRED') AS expired,
            count(*) FILTER (WHERE s.status IN ('ACTIVE', 'PENDING', 'WAITING')) AS active,
            count(*) AS total
        FROM public.consultation_sessions s
        WHERE s.created_at >= (v_window_start AT TIME ZONE 'Asia/Ho_Chi_Minh')
          AND s.created_at < (v_window_end_excl AT TIME ZONE 'Asia/Ho_Chi_Minh')
        GROUP BY 1
    )
    SELECT
        coalesce(
            jsonb_agg(
                jsonb_build_object(
                    'start', to_char(sr.bucket_ts::date, 'YYYY-MM-DD'),
                    'label', CASE v_granularity
                        WHEN 'day' THEN to_char(sr.bucket_ts::date, 'DD/MM')
                        WHEN 'week' THEN to_char(sr.bucket_ts::date, 'DD/MM') || ' - ' || to_char((sr.bucket_ts + INTERVAL '6 days')::date, 'DD/MM')
                        WHEN 'month' THEN to_char(sr.bucket_ts::date, 'MM/YYYY')
                        WHEN 'year' THEN to_char(sr.bucket_ts::date, 'YYYY')
                    END,
                    'completed', coalesce(a.completed, 0),
                    'cancelled', coalesce(a.cancelled, 0),
                    'expired', coalesce(a.expired, 0),
                    'active', coalesce(a.active, 0),
                    'total', coalesce(a.total, 0)
                )
                ORDER BY sr.bucket_ts ASC
            ),
            '[]'::jsonb
        ),
        coalesce(sum(a.completed), 0)
    INTO v_buckets, v_total
    FROM series sr
    LEFT JOIN agg a ON a.bucket_ts = sr.bucket_ts;

    SELECT count(*)
    INTO v_prev_total
    FROM public.consultation_sessions s
    WHERE s.status = 'COMPLETED'
      AND s.created_at >= (v_prev_start AT TIME ZONE 'Asia/Ho_Chi_Minh')
      AND s.created_at < (v_prev_end_excl AT TIME ZONE 'Asia/Ho_Chi_Minh');

    IF v_prev_total > 0 THEN
        v_growth := round(((v_total - v_prev_total)::numeric / v_prev_total::numeric) * 100, 1);
    ELSE
        v_growth := NULL;
    END IF;

    RETURN jsonb_build_object(
        'granularity', v_granularity,
        'from', to_char(v_from_date, 'YYYY-MM-DD'),
        'to', to_char(v_to_date, 'YYYY-MM-DD'),
        'buckets', v_buckets,
        'total', v_total,
        'previousTotal', v_prev_total,
        'growthPercent', v_growth
    );
END;
$$;

REVOKE ALL ON FUNCTION public.get_dashboard_sessions(text, date) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.get_dashboard_sessions(text, date) TO service_role;

-- -----------------------------------------------------------------------------
-- 2. RPC thống kê doanh thu theo kỳ: month (12), year (5)
--    - Gói đăng ký: (purpose = 'SUBSCRIPTION' OR package IS NOT NULL) AND status = 'PAID'
--    - Tư vấn: purpose = 'CONSULTATION' AND status = 'SETTLED'
--    - Hoa hồng đọc từ platform_settings.commission_rate
-- -----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.get_dashboard_revenue(
    p_granularity text,
    p_anchor date DEFAULT ((now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date)
)
RETURNS jsonb
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_granularity text := lower(trim(coalesce(p_granularity, '')));
    v_today date := (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date;
    v_effective_anchor date;
    v_anchor_bucket timestamp;
    v_window_start timestamp;
    v_window_end_excl timestamp;
    v_prev_start timestamp;
    v_prev_end_excl timestamp;
    v_step interval;
    v_from_date date;
    v_to_date date;
    v_commission_rate numeric := 0;
    v_buckets jsonb;
    v_total numeric := 0;
    v_prev_total numeric := 0;
    v_growth numeric;
BEGIN
    IF v_granularity NOT IN ('month', 'year') THEN
        RAISE EXCEPTION 'invalid: granularity must be month or year'
            USING ERRCODE = 'P0001';
    END IF;

    SELECT coalesce(commission_rate, 0)
    INTO v_commission_rate
    FROM public.platform_settings
    LIMIT 1;
    v_commission_rate := coalesce(v_commission_rate, 0);

    v_effective_anchor := LEAST(coalesce(p_anchor, v_today), v_today);
    v_anchor_bucket := date_trunc(v_granularity, v_effective_anchor::timestamp);

    CASE v_granularity
        WHEN 'month' THEN
            v_step := INTERVAL '1 month';
            v_window_start := v_anchor_bucket - INTERVAL '11 months';
            v_window_end_excl := v_anchor_bucket + INTERVAL '1 month';
            v_prev_start := v_window_start - INTERVAL '12 months';
            v_prev_end_excl := v_window_start;
        WHEN 'year' THEN
            v_step := INTERVAL '1 year';
            v_window_start := v_anchor_bucket - INTERVAL '4 years';
            v_window_end_excl := v_anchor_bucket + INTERVAL '1 year';
            v_prev_start := v_window_start - INTERVAL '5 years';
            v_prev_end_excl := v_window_start;
    END CASE;

    v_from_date := v_window_start::date;
    v_to_date := (v_window_end_excl - INTERVAL '1 day')::date;

    WITH series AS (
        SELECT gs AS bucket_ts
        FROM generate_series(v_window_start, v_anchor_bucket, v_step) AS gs
    ),
    agg AS (
        SELECT
            date_trunc(v_granularity, p.paid_at AT TIME ZONE 'Asia/Ho_Chi_Minh') AS bucket_ts,
            coalesce(sum(p.amount) FILTER (
                WHERE (p.purpose = 'SUBSCRIPTION' OR p.package IS NOT NULL)
                  AND p.status = 'PAID'
            ), 0) AS subscription,
            coalesce(sum(p.amount) FILTER (
                WHERE p.purpose = 'CONSULTATION'
                  AND p.status = 'SETTLED'
            ), 0) AS consultation_gross
        FROM public.payments p
        WHERE p.paid_at IS NOT NULL
          AND p.paid_at >= (v_window_start AT TIME ZONE 'Asia/Ho_Chi_Minh')
          AND p.paid_at < (v_window_end_excl AT TIME ZONE 'Asia/Ho_Chi_Minh')
          AND (
              ((p.purpose = 'SUBSCRIPTION' OR p.package IS NOT NULL) AND p.status = 'PAID')
              OR (p.purpose = 'CONSULTATION' AND p.status = 'SETTLED')
          )
        GROUP BY 1
    ),
    computed AS (
        SELECT
            sr.bucket_ts,
            coalesce(a.subscription, 0) AS sub_amt,
            coalesce(a.consultation_gross, 0) AS gross_amt,
            round(coalesce(a.consultation_gross, 0) * v_commission_rate) AS comm_amt,
            coalesce(a.subscription, 0) + coalesce(a.consultation_gross, 0) AS total_amt,
            coalesce(a.subscription, 0) + round(coalesce(a.consultation_gross, 0) * v_commission_rate) AS platform_amt
        FROM series sr
        LEFT JOIN agg a ON a.bucket_ts = sr.bucket_ts
    )
    SELECT
        coalesce(
            jsonb_agg(
                jsonb_build_object(
                    'start', to_char(c.bucket_ts::date, 'YYYY-MM-DD'),
                    'label', CASE v_granularity
                        WHEN 'month' THEN to_char(c.bucket_ts::date, 'MM/YYYY')
                        WHEN 'year' THEN to_char(c.bucket_ts::date, 'YYYY')
                    END,
                    'subscription', c.sub_amt,
                    'consultationGross', c.gross_amt,
                    'consultationCommission', c.comm_amt,
                    'total', c.total_amt,
                    'platform', c.platform_amt
                )
                ORDER BY c.bucket_ts ASC
            ),
            '[]'::jsonb
        ),
        coalesce(sum(c.total_amt), 0)
    INTO v_buckets, v_total
    FROM computed c;

    SELECT coalesce(sum(p.amount), 0)
    INTO v_prev_total
    FROM public.payments p
    WHERE p.paid_at IS NOT NULL
      AND p.paid_at >= (v_prev_start AT TIME ZONE 'Asia/Ho_Chi_Minh')
      AND p.paid_at < (v_prev_end_excl AT TIME ZONE 'Asia/Ho_Chi_Minh')
      AND (
          ((p.purpose = 'SUBSCRIPTION' OR p.package IS NOT NULL) AND p.status = 'PAID')
          OR (p.purpose = 'CONSULTATION' AND p.status = 'SETTLED')
      );

    IF v_prev_total > 0 THEN
        v_growth := round(((v_total - v_prev_total)::numeric / v_prev_total::numeric) * 100, 1);
    ELSE
        v_growth := NULL;
    END IF;

    RETURN jsonb_build_object(
        'granularity', v_granularity,
        'from', to_char(v_from_date, 'YYYY-MM-DD'),
        'to', to_char(v_to_date, 'YYYY-MM-DD'),
        'commissionRate', v_commission_rate,
        'buckets', v_buckets,
        'total', v_total,
        'previousTotal', v_prev_total,
        'growthPercent', v_growth
    );
END;
$$;

REVOKE ALL ON FUNCTION public.get_dashboard_revenue(text, date) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.get_dashboard_revenue(text, date) TO service_role;
