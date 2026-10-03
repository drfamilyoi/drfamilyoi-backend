-- ==========================================
-- 1. TẠO HÀM CUSTOM ACCESS TOKEN HOOK
-- ==========================================
-- Hàm này tự động nhúng 'role' từ bảng public.users vào JWT app_metadata mỗi khi user đăng nhập.
CREATE OR REPLACE FUNCTION public.custom_access_token_hook(event jsonb)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
AS $$
  DECLARE
    claims jsonb;
    user_role text;
  BEGIN
    -- Lấy role từ bảng users
    SELECT role INTO user_role FROM public.users WHERE id = (event->>'user_id')::uuid;

    claims := event->'claims';
    
    IF user_role IS NOT NULL THEN
      -- Ghi đè role vào app_metadata
      claims := jsonb_set(claims, '{app_metadata, role}', to_jsonb(user_role));
    ELSE
      -- Nếu không tìm thấy, mặc định là PATIENT
      claims := jsonb_set(claims, '{app_metadata, role}', '"PATIENT"');
    END IF;

    -- Trả về event đã được modify
    event := jsonb_set(event, '{claims}', claims);
    RETURN event;
  END;
$$;

-- Cấp quyền thực thi cho Supabase Auth
GRANT EXECUTE ON FUNCTION public.custom_access_token_hook(jsonb) TO supabase_auth_admin;
REVOKE EXECUTE ON FUNCTION public.custom_access_token_hook(jsonb) FROM authenticated, anon, public;
