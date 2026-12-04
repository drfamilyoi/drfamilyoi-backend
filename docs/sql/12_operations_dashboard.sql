-- Admin operations dashboard. Apply before deploying the operations chart endpoints.
-- Window boundaries are supplied by DashboardService in Asia/Ho_Chi_Minh.
BEGIN;

CREATE OR REPLACE FUNCTION public.get_operations_completed(
    p_granularity text, p_from timestamptz, p_until timestamptz
)
RETURNS jsonb
LANGUAGE sql STABLE SECURITY INVOKER
SET search_path = public, pg_temp
AS $$
    SELECT coalesce(jsonb_object_agg(bucket, completed), '{}'::jsonb)
    FROM (
        SELECT date_trunc(p_granularity, s.created_at AT TIME ZONE 'Asia/Ho_Chi_Minh')::date AS bucket,
               count(*) AS completed
        FROM public.consultation_sessions s
        WHERE s.status = 'COMPLETED' AND s.created_at >= p_from AND s.created_at < p_until
        GROUP BY 1
    ) totals;
$$;

CREATE OR REPLACE FUNCTION public.get_operations_receipts(
    p_granularity text, p_from timestamptz, p_until timestamptz
)
RETURNS jsonb
LANGUAGE sql STABLE SECURITY INVOKER
SET search_path = public, pg_temp
AS $$
    WITH receipts AS (
        SELECT date_trunc(p_granularity, p.paid_at AT TIME ZONE 'Asia/Ho_Chi_Minh')::date AS bucket,
               nullif(upper(regexp_replace(p.gateway::text, '^\s+|\s+$', '', 'g')), '') AS gateway,
               coalesce(p.amount, 0) AS amount
        FROM public.payments p
        WHERE p.paid_at >= p_from AND p.paid_at < p_until
          AND (
              ((p.purpose = 'SUBSCRIPTION' OR p.package IS NOT NULL) AND p.status = 'PAID')
              OR (p.purpose = 'CONSULTATION' AND p.status = 'SETTLED')
          )
    ), grouped AS (
        SELECT bucket, gateway, grouping(bucket) AS by_gateway, sum(amount) AS amount
        FROM receipts
        GROUP BY GROUPING SETS ((bucket), (gateway))
    )
    SELECT jsonb_build_object(
        'buckets', coalesce((
            SELECT jsonb_object_agg(bucket, amount) FROM grouped WHERE by_gateway = 0
        ), '{}'::jsonb),
        'gateways', coalesce((
            SELECT jsonb_agg(jsonb_build_object('gateway', gateway, 'amount', amount)
                             ORDER BY amount DESC, gateway NULLS LAST)
            FROM grouped WHERE by_gateway = 1
        ), '[]'::jsonb)
    );
$$;

REVOKE ALL ON FUNCTION public.get_operations_completed(text,timestamptz,timestamptz) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.get_operations_receipts(text,timestamptz,timestamptz) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.get_operations_completed(text,timestamptz,timestamptz) TO service_role;
GRANT EXECUTE ON FUNCTION public.get_operations_receipts(text,timestamptz,timestamptz) TO service_role;
COMMIT;
