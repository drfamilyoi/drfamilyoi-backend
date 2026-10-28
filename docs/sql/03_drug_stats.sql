-- =============================================================================
-- DFOI-21: RPC Function get_drug_stats
-- Đếm tổng hợp dữ liệu thuốc thương mại (commercial_drugs) trong 1 lần quét SQL:
--   - total: Tổng số thuốc trong hệ thống
--   - active: Số thuốc đang lưu hành (is_active = true)
--   - inactive: Số thuốc ngừng lưu hành (is_active = false)
--   - expired / expired_or_withdrawn: Số thuốc hết hạn số đăng ký (is_het_han = true)
-- =============================================================================

CREATE OR REPLACE FUNCTION public.get_drug_stats()
RETURNS jsonb
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT jsonb_build_object(
    'total', count(*),
    'active', count(*) FILTER (WHERE is_active = true),
    'inactive', count(*) FILTER (WHERE is_active = false),
    'expired', count(*) FILTER (WHERE is_het_han = true),
    'expired_or_withdrawn', count(*) FILTER (WHERE is_het_han = true)
  )
  FROM public.commercial_drugs;
$$;

-- Phân quyền: chỉ service_role (backend) được gọi qua RPC
REVOKE ALL ON FUNCTION public.get_drug_stats() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.get_drug_stats() TO service_role;
