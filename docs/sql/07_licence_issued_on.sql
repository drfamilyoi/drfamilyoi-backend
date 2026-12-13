-- =============================================================================
-- Migration 07: Lưu đầy đủ ngày cấp CCHN (licence_issued_on), CCHN không có hạn
-- =============================================================================
-- MỤC ĐÍCH
--   CCHN dược không có ngày hết hạn, chỉ có ngày cấp và số quyết định cấp (có thể
--   bị thu hồi). Schema cũ chỉ lưu năm cấp (licence_year) và có licence_expires_on
--   mô hình hoá một hạn không có thật.
--   - Thêm licence_issued_on (date) vào pharmacist_applications và pharmacist_profiles.
--   - licence_year giữ lại, đánh dấu deprecated (backend suy ra từ licence_issued_on).
--   - Trigger/RPC duyệt đơn chép licence_issued_on sang profile và credential CCHN.
--   - pharmacist_credentials: dòng CCHN không được có expires_on.
--   - KHÔNG drop licence_expires_on ở đây (drop ở migration sau, khi không còn code dùng).
--   - KHÔNG backfill: 5 đơn và 5 profile hiện có giữ licence_issued_on = null.
--
-- THỨ TỰ CHẠY
--   0. Chạy câu PRE-CHECK ngay dưới đây (riêng, trước). Nếu ra dòng nào, đó là CCHN
--      đang có expires_on: file này KHÔNG sửa dữ liệu, chỉ thêm constraint ở chế độ
--      NOT VALID kèm WARNING. Báo lại để quyết định xử lý dữ liệu, rồi VALIDATE.
--   1. Chạy toàn bộ file này một lần trong Supabase SQL Editor. Chạy lại nhiều lần
--      không lỗi (idempotent).
--   2. Chạy các câu POST-CHECK ở cuối file.
--   3. SAU KHI file này chạy xong mới deploy backend (backend select/insert
--      licence_issued_on; nếu deploy trước, PostgREST trả lỗi cột không tồn tại).
--
-- PRE-CHECK (chạy trước, riêng):
--   select id, user_id, reference, issued_on, expires_on
--   from public.pharmacist_credentials
--   where kind = 'CCHN' and expires_on is not null;
--
-- GHI CHÚ VỀ "HÔM NAY"
--   Ticket ghi current_date. Supabase chạy session ở UTC, nên từ 00:00 đến 07:00 giờ VN
--   current_date vẫn là "hôm qua" và sẽ từ chối một ngày cấp = hôm nay (giờ VN) mà
--   backend đã cho qua. Vì vậy CHECK dùng ngày theo giờ VN:
--   (now() at time zone 'Asia/Ho_Chi_Minh')::date. Postgres chỉ kiểm tra CHECK khi
--   insert/update nên dùng hàm theo thời gian ở đây là an toàn cho dữ liệu đã có.
-- =============================================================================


-- -----------------------------------------------------------------------------
-- 1. Cột licence_issued_on
-- -----------------------------------------------------------------------------
ALTER TABLE public.pharmacist_applications
    ADD COLUMN IF NOT EXISTS licence_issued_on date;

ALTER TABLE public.pharmacist_profiles
    ADD COLUMN IF NOT EXISTS licence_issued_on date;

COMMENT ON COLUMN public.pharmacist_applications.licence_issued_on IS
    'Ngày cấp CCHN (đầy đủ). Bắt buộc cho đơn mới (backend kiểm tra). Null cho đơn cũ trước migration 07.';
COMMENT ON COLUMN public.pharmacist_profiles.licence_issued_on IS
    'Ngày cấp CCHN, chép từ pharmacist_applications khi duyệt. CCHN không có ngày hết hạn.';


-- -----------------------------------------------------------------------------
-- 2. CHECK ngày cấp: 1990-01-01 <= licence_issued_on <= hôm nay (giờ VN). Null được phép.
-- -----------------------------------------------------------------------------
ALTER TABLE public.pharmacist_applications
    DROP CONSTRAINT IF EXISTS pharmacist_applications_licence_issued_on_check;
ALTER TABLE public.pharmacist_applications
    ADD CONSTRAINT pharmacist_applications_licence_issued_on_check
    CHECK (licence_issued_on IS NULL OR (
        licence_issued_on >= DATE '1990-01-01'
        AND licence_issued_on <= (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date
    ));

ALTER TABLE public.pharmacist_profiles
    DROP CONSTRAINT IF EXISTS pharmacist_profiles_licence_issued_on_check;
ALTER TABLE public.pharmacist_profiles
    ADD CONSTRAINT pharmacist_profiles_licence_issued_on_check
    CHECK (licence_issued_on IS NULL OR (
        licence_issued_on >= DATE '1990-01-01'
        AND licence_issued_on <= (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date
    ));


-- -----------------------------------------------------------------------------
-- 3. licence_year: giữ lại, deprecated. Không backfill.
-- -----------------------------------------------------------------------------
COMMENT ON COLUMN public.pharmacist_applications.licence_year IS
    'DEPRECATED (migration 07): dùng licence_issued_on. Backend ghi năm suy ra từ licence_issued_on cho đơn mới.';

COMMENT ON COLUMN public.pharmacist_profiles.licence_expires_on IS
    'DEPRECATED (migration 07): CCHN không có hạn. Không còn code nào đọc/ghi; sẽ drop ở migration sau.';


-- -----------------------------------------------------------------------------
-- 4. grant_pharmacist_on_approval() và review_pharmacist_application()
-- -----------------------------------------------------------------------------
-- Giữ nguyên mọi hành vi, SECURITY DEFINER, search_path và phân quyền EXECUTE
-- như bản hiện tại; chỉ bổ sung chép licence_issued_on sang
-- pharmacist_profiles.licence_issued_on và gán issued_on cho dòng CCHN trong
-- pharmacist_credentials.
-- LƯU Ý: KHÔNG sửa phần insert vào public.wallets (thuộc phạm vi DFOI-224).

CREATE OR REPLACE FUNCTION public.grant_pharmacist_on_approval()
 RETURNS trigger
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public'
AS $function$
begin
  if new.status = 'APPROVED' and old.status <> 'APPROVED' then
    update public.users set role = 'PHARMACIST', updated_at = now() where id = new.user_id;
    insert into public.pharmacist_profiles (
      user_id, application_id, licence_number, licence_issuer, licence_issued_on,
      workplace, years_experience, specialties, consultation_fee_vnd)
    values (
      new.user_id, new.id, new.licence_number, new.licence_issuer, new.licence_issued_on,
      new.workplace, new.years_experience, new.specialties, new.proposed_fee_vnd)
    on conflict (user_id) do update
      set application_id = excluded.application_id,
          licence_number = excluded.licence_number,
          licence_issued_on = excluded.licence_issued_on,
          consultation_fee_vnd = excluded.consultation_fee_vnd;
    insert into public.payout_accounts (
      user_id, bank_bin, bank_name, account_number, account_holder_name,
      payment_qr_path, status, verified_by, verified_at)
    values (
      new.user_id, new.bank_bin, new.bank_name, new.account_number,
      new.account_holder_name, new.payment_qr_path, 'VERIFIED',
      new.reviewed_by, now());
    insert into public.pharmacist_credentials (
      user_id, kind, title, reference, issuer, issued_on, file_path, verified)
    values (
      new.user_id, 'CCHN', 'Chứng chỉ hành nghề', new.licence_number,
      new.licence_issuer, new.licence_issued_on, new.certificate_path, true);
  end if;
  return new;
end;
$function$;

GRANT EXECUTE ON FUNCTION public.grant_pharmacist_on_approval()
    TO PUBLIC, postgres, anon, authenticated, service_role;


CREATE OR REPLACE FUNCTION public.review_pharmacist_application(
    p_application uuid,
    p_admin uuid,
    p_approve boolean,
    p_notes text DEFAULT NULL::text
)
 RETURNS text
 LANGUAGE plpgsql
 SECURITY DEFINER
AS $function$
declare
  v_app record;
begin
  if (select role from public.users where id = p_admin) is distinct from 'ADMIN' then
    raise exception 'not an admin';
  end if;
  select * into v_app from public.pharmacist_applications where id = p_application;
  if v_app is null then raise exception 'application not found'; end if;
  if v_app.status != 'PENDING' then raise exception 'already reviewed'; end if;
  if p_approve = false then
    update public.pharmacist_applications
       set status = 'REJECTED', rejection_reason = p_notes,
           reviewed_by = p_admin, reviewed_at = now(), updated_at = now()
     where id = p_application;
    return 'REJECTED';
  end if;
  update public.pharmacist_applications
     set status = 'APPROVED', reviewed_by = p_admin, reviewed_at = now(), updated_at = now()
   where id = p_application;
  update public.users set role = 'PHARMACIST' where id = v_app.user_id;
  insert into public.pharmacist_profiles (
    user_id, application_id, licence_number, licence_issuer, licence_issued_on,
    workplace, years_experience, specialties, consultation_fee_vnd, created_at, updated_at
  ) values (
    v_app.user_id, p_application, v_app.licence_number, v_app.licence_issuer, v_app.licence_issued_on,
    v_app.workplace, v_app.years_experience, v_app.specialties, v_app.proposed_fee_vnd, now(), now()
  )
  on conflict (user_id) do update set
    application_id = excluded.application_id,
    licence_number = excluded.licence_number,
    licence_issuer = excluded.licence_issuer,
    licence_issued_on = excluded.licence_issued_on,
    workplace = excluded.workplace,
    years_experience = excluded.years_experience,
    specialties = excluded.specialties,
    consultation_fee_vnd = excluded.consultation_fee_vnd,
    updated_at = now();
  insert into public.payout_accounts (
    user_id, bank_name, account_number, account_holder_name, payment_qr_path, status, bank_bin
  ) values (
    v_app.user_id, v_app.bank_name, v_app.account_number, v_app.account_holder_name,
    v_app.payment_qr_path, 'VERIFIED', v_app.bank_bin
  );
  -- Gán issued_on = v_app.licence_issued_on cho dòng CCHN của dược sĩ:
  -- Nếu trigger grant_pharmacist_on_approval() đã tạo dòng CCHN thì cập nhật issued_on;
  -- nếu không có trigger (sau migration 014) thì tạo dòng CCHN kèm issued_on.
  update public.pharmacist_credentials
     set issued_on = coalesce(v_app.licence_issued_on, issued_on)
   where user_id = v_app.user_id
     and kind = 'CCHN'
     and (reference is not distinct from v_app.licence_number or issued_on is null);
  if not found then
    insert into public.pharmacist_credentials (
      user_id, kind, title, reference, issuer, issued_on, file_path, verified
    ) values (
      v_app.user_id, 'CCHN', 'Chứng chỉ hành nghề', v_app.licence_number,
      v_app.licence_issuer, v_app.licence_issued_on, v_app.certificate_path, true
    );
  end if;
  -- GHI CHÚ: Giữ nguyên phần insert vào public.wallets bên dưới, KHÔNG sửa (thuộc DFOI-224).
  insert into public.wallets (pharmacist_id, balance, total_earned)
  values (v_app.user_id, 0, 0)
  on conflict (pharmacist_id) do nothing;
  return 'APPROVED';
end;
$function$;

REVOKE ALL ON FUNCTION public.review_pharmacist_application(uuid, uuid, boolean, text)
    FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.review_pharmacist_application(uuid, uuid, boolean, text)
    TO postgres, service_role;


-- -----------------------------------------------------------------------------
-- 5. pharmacist_credentials: CCHN không có expires_on
-- -----------------------------------------------------------------------------
-- Không tự sửa dữ liệu. Nếu đang có dòng vi phạm: thêm constraint NOT VALID
-- (chặn dữ liệu mới, không kiểm tra dữ liệu cũ) và RAISE WARNING.
-- Sau khi đã xử lý dữ liệu, chạy:
--   ALTER TABLE public.pharmacist_credentials
--       VALIDATE CONSTRAINT pharmacist_credentials_cchn_no_expiry;
DO $$
DECLARE
    v_bad integer;
BEGIN
    ALTER TABLE public.pharmacist_credentials
        DROP CONSTRAINT IF EXISTS pharmacist_credentials_cchn_no_expiry;

    SELECT count(*) INTO v_bad
    FROM public.pharmacist_credentials
    WHERE kind = 'CCHN' AND expires_on IS NOT NULL;

    IF v_bad > 0 THEN
        RAISE WARNING 'pharmacist_credentials: % dòng CCHN đang có expires_on. Constraint được thêm ở chế độ NOT VALID; xem PRE-CHECK ở đầu file, xử lý dữ liệu rồi VALIDATE.', v_bad;
        ALTER TABLE public.pharmacist_credentials
            ADD CONSTRAINT pharmacist_credentials_cchn_no_expiry
            CHECK (kind <> 'CCHN' OR expires_on IS NULL) NOT VALID;
    ELSE
        ALTER TABLE public.pharmacist_credentials
            ADD CONSTRAINT pharmacist_credentials_cchn_no_expiry
            CHECK (kind <> 'CCHN' OR expires_on IS NULL);
    END IF;
END
$$;


-- =============================================================================
-- POST-CHECK (chạy sau khi chạy file)
-- =============================================================================
-- a) Cột đã có:
--   select table_name, column_name, data_type, is_nullable
--   from information_schema.columns
--   where table_schema = 'public'
--     and column_name = 'licence_issued_on'
--     and table_name in ('pharmacist_applications', 'pharmacist_profiles');
--   -- mong đợi: 2 dòng, data_type = date, is_nullable = YES
--
-- b) Constraint đã có (convalidated = false nghĩa là đang NOT VALID):
--   select conrelid::regclass as table_name, conname, convalidated,
--          pg_get_constraintdef(oid) as definition
--   from pg_constraint
--   where conname in ('pharmacist_applications_licence_issued_on_check',
--                     'pharmacist_profiles_licence_issued_on_check',
--                     'pharmacist_credentials_cchn_no_expiry');
--   -- mong đợi: 3 dòng
--
-- c) Comment deprecated:
--   select col_description('public.pharmacist_applications'::regclass,
--          (select attnum from pg_attribute
--           where attrelid = 'public.pharmacist_applications'::regclass and attname = 'licence_year'));
--
-- d) Duyệt một đơn thử (sau khi phần 4 đã được áp dụng): nộp đơn qua
--    POST /api/v1/pharmacist-applications với licenceIssuedOn, duyệt qua
--    POST /admin/pharmacist-applications/{id}/review {"approve":true}, rồi:
--   select p.user_id, p.licence_issued_on as profile_issued_on,
--          c.issued_on as cchn_issued_on, c.expires_on as cchn_expires_on,
--          a.licence_issued_on as application_issued_on
--   from public.pharmacist_applications a
--   join public.pharmacist_profiles p on p.user_id = a.user_id
--   left join public.pharmacist_credentials c on c.user_id = a.user_id and c.kind = 'CCHN'
--   where a.id = '<application id>';
--   -- mong đợi: profile_issued_on = cchn_issued_on = application_issued_on, cchn_expires_on null
--
-- e) Ràng buộc chặn ngày sai (phải lỗi 23514, chạy trong transaction rồi rollback):
--   begin;
--   update public.pharmacist_profiles set licence_issued_on = date '1989-12-31'
--   where user_id = (select user_id from public.pharmacist_profiles limit 1);
--   rollback;
