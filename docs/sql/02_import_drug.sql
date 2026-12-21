-- =============================================================================
-- DFOI-21: RPC Function import_drug_batch
-- Nhập danh sách thuốc và chi tiết (commercial_drugs + commercial_drug_details)
-- Đảm bảo ACID theo từng dòng: thuốc và detail cùng thành công hoặc cùng rollback,
-- không bao giờ có tình trạng ghi dở (AC5).
-- =============================================================================

CREATE OR REPLACE FUNCTION public.import_drug_batch(p_rows jsonb)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_item jsonb;
  v_drug jsonb;
  v_detail jsonb;
  v_sdk text;
  v_drug_id uuid;
  v_row_num int;
  v_is_new boolean;
  v_count int;
  v_results jsonb := '[]'::jsonb;
BEGIN
  FOR v_item IN SELECT * FROM jsonb_array_elements(p_rows) LOOP
    v_row_num := (v_item->>'row_num')::int;
    v_sdk := v_item->>'so_dang_ky';
    v_drug := v_item->'drug';
    v_detail := v_item->'detail';
    v_is_new := false;

    BEGIN
      -- Kiểm tra số đăng ký trong database
      SELECT count(*), min(id) INTO v_count, v_drug_id
      FROM public.commercial_drugs
      WHERE so_dang_ky = v_sdk;

      IF v_count > 1 THEN
        RAISE EXCEPTION 'so_dang_ky đang trùng ở % bản ghi trong cơ sở dữ liệu; cần dọn dữ liệu trùng trước khi cập nhật', v_count;
      END IF;

      IF v_count = 0 THEN
        v_is_new := true;
        INSERT INTO public.commercial_drugs (
          so_dang_ky, ten_thuoc, hoat_chat_chinh, ham_luong, dang_bao_che, duong_dung,
          dong_goi, tieu_chuan, tuoi_tho, ghi_chu, so_dang_ky_cu, so_quyet_dinh,
          ngay_cap_so_dang_ky, dot_cap, cong_ty_dang_ky, nuoc_dang_ky, dia_chi_dang_ky,
          cong_ty_san_xuat, nuoc_san_xuat, dia_chi_san_xuat, phan_loai_thuoc_enum,
          is_active, is_het_han,
          ma_so_ho_so_gia_han, ngay_gia_han_so_dang_ky, ngay_het_han_so_dang_ky,
          ngay_tiep_nhan_hs_gia_han
        ) VALUES (
          v_sdk,
          v_drug->>'ten_thuoc',
          v_drug->>'hoat_chat_chinh',
          v_drug->>'ham_luong',
          v_drug->>'dang_bao_che',
          v_drug->>'duong_dung',
          v_drug->>'dong_goi',
          v_drug->>'tieu_chuan',
          v_drug->>'tuoi_tho',
          v_drug->>'ghi_chu',
          v_drug->>'so_dang_ky_cu',
          v_drug->>'so_quyet_dinh',
          (v_drug->>'ngay_cap_so_dang_ky')::timestamptz,
          v_drug->>'dot_cap',
          v_drug->>'cong_ty_dang_ky',
          v_drug->>'nuoc_dang_ky',
          v_drug->>'dia_chi_dang_ky',
          v_drug->>'cong_ty_san_xuat',
          v_drug->>'nuoc_san_xuat',
          v_drug->>'dia_chi_san_xuat',
          (v_drug->>'phan_loai_thuoc_enum')::int,
          COALESCE((v_drug->>'is_active')::boolean, true),
          COALESCE((v_drug->>'is_het_han')::boolean, false),
          v_drug->>'ma_so_ho_so_gia_han',
          (v_drug->>'ngay_gia_han_so_dang_ky')::timestamptz,
          (v_drug->>'ngay_het_han_so_dang_ky')::timestamptz,
          (v_drug->>'ngay_tiep_nhan_hs_gia_han')::timestamptz
        ) RETURNING id INTO v_drug_id;
      ELSE
        -- UPDATE commercial_drugs (ô trống = giữ cũ)
        UPDATE public.commercial_drugs SET
          ten_thuoc = CASE WHEN v_drug ? 'ten_thuoc' THEN v_drug->>'ten_thuoc' ELSE ten_thuoc END,
          hoat_chat_chinh = CASE WHEN v_drug ? 'hoat_chat_chinh' THEN v_drug->>'hoat_chat_chinh' ELSE hoat_chat_chinh END,
          ham_luong = CASE WHEN v_drug ? 'ham_luong' THEN v_drug->>'ham_luong' ELSE ham_luong END,
          dang_bao_che = CASE WHEN v_drug ? 'dang_bao_che' THEN v_drug->>'dang_bao_che' ELSE dang_bao_che END,
          duong_dung = CASE WHEN v_drug ? 'duong_dung' THEN v_drug->>'duong_dung' ELSE duong_dung END,
          dong_goi = CASE WHEN v_drug ? 'dong_goi' THEN v_drug->>'dong_goi' ELSE dong_goi END,
          tieu_chuan = CASE WHEN v_drug ? 'tieu_chuan' THEN v_drug->>'tieu_chuan' ELSE tieu_chuan END,
          tuoi_tho = CASE WHEN v_drug ? 'tuoi_tho' THEN v_drug->>'tuoi_tho' ELSE tuoi_tho END,
          ghi_chu = CASE WHEN v_drug ? 'ghi_chu' THEN v_drug->>'ghi_chu' ELSE ghi_chu END,
          so_dang_ky_cu = CASE WHEN v_drug ? 'so_dang_ky_cu' THEN v_drug->>'so_dang_ky_cu' ELSE so_dang_ky_cu END,
          so_quyet_dinh = CASE WHEN v_drug ? 'so_quyet_dinh' THEN v_drug->>'so_quyet_dinh' ELSE so_quyet_dinh END,
          ngay_cap_so_dang_ky = CASE WHEN v_drug ? 'ngay_cap_so_dang_ky' THEN (v_drug->>'ngay_cap_so_dang_ky')::timestamptz ELSE ngay_cap_so_dang_ky END,
          dot_cap = CASE WHEN v_drug ? 'dot_cap' THEN v_drug->>'dot_cap' ELSE dot_cap END,
          cong_ty_dang_ky = CASE WHEN v_drug ? 'cong_ty_dang_ky' THEN v_drug->>'cong_ty_dang_ky' ELSE cong_ty_dang_ky END,
          nuoc_dang_ky = CASE WHEN v_drug ? 'nuoc_dang_ky' THEN v_drug->>'nuoc_dang_ky' ELSE nuoc_dang_ky END,
          dia_chi_dang_ky = CASE WHEN v_drug ? 'dia_chi_dang_ky' THEN v_drug->>'dia_chi_dang_ky' ELSE dia_chi_dang_ky END,
          cong_ty_san_xuat = CASE WHEN v_drug ? 'cong_ty_san_xuat' THEN v_drug->>'cong_ty_san_xuat' ELSE cong_ty_san_xuat END,
          nuoc_san_xuat = CASE WHEN v_drug ? 'nuoc_san_xuat' THEN v_drug->>'nuoc_san_xuat' ELSE nuoc_san_xuat END,
          dia_chi_san_xuat = CASE WHEN v_drug ? 'dia_chi_san_xuat' THEN v_drug->>'dia_chi_san_xuat' ELSE dia_chi_san_xuat END,
          phan_loai_thuoc_enum = CASE WHEN v_drug ? 'phan_loai_thuoc_enum' THEN (v_drug->>'phan_loai_thuoc_enum')::int ELSE phan_loai_thuoc_enum END,
          is_active = CASE WHEN v_drug ? 'is_active' THEN (v_drug->>'is_active')::boolean ELSE is_active END,
          is_het_han = CASE WHEN v_drug ? 'is_het_han' THEN (v_drug->>'is_het_han')::boolean ELSE is_het_han END,
          ma_so_ho_so_gia_han = CASE WHEN v_drug ? 'ma_so_ho_so_gia_han' THEN v_drug->>'ma_so_ho_so_gia_han' ELSE ma_so_ho_so_gia_han END,
          ngay_gia_han_so_dang_ky = CASE WHEN v_drug ? 'ngay_gia_han_so_dang_ky' THEN (v_drug->>'ngay_gia_han_so_dang_ky')::timestamptz ELSE ngay_gia_han_so_dang_ky END,
          ngay_het_han_so_dang_ky = CASE WHEN v_drug ? 'ngay_het_han_so_dang_ky' THEN (v_drug->>'ngay_het_han_so_dang_ky')::timestamptz ELSE ngay_het_han_so_dang_ky END,
          ngay_tiep_nhan_hs_gia_han = CASE WHEN v_drug ? 'ngay_tiep_nhan_hs_gia_han' THEN (v_drug->>'ngay_tiep_nhan_hs_gia_han')::timestamptz ELSE ngay_tiep_nhan_hs_gia_han END
        WHERE id = v_drug_id;
      END IF;

      -- Xử lý commercial_drug_details nếu có detail
      IF v_detail IS NOT NULL AND v_detail != '{}'::jsonb THEN
        INSERT INTO public.commercial_drug_details (
          commercial_drug_id, indications, dosage_instructions, administration_instructions,
          contraindications, side_effects, interactions, precautions, source_url, source_name, updated_at
        ) VALUES (
          v_drug_id,
          v_detail->>'indications',
          v_detail->>'dosage_instructions',
          v_detail->>'administration_instructions',
          v_detail->>'contraindications',
          v_detail->>'side_effects',
          v_detail->>'interactions',
          v_detail->>'precautions',
          v_detail->>'source_url',
          COALESCE(v_detail->>'source_name', 'thuocbietduoc.com.vn'),
          now()
        )
        ON CONFLICT (commercial_drug_id) DO UPDATE SET
          indications = CASE WHEN v_detail ? 'indications' THEN v_detail->>'indications' ELSE commercial_drug_details.indications END,
          dosage_instructions = CASE WHEN v_detail ? 'dosage_instructions' THEN v_detail->>'dosage_instructions' ELSE commercial_drug_details.dosage_instructions END,
          administration_instructions = CASE WHEN v_detail ? 'administration_instructions' THEN v_detail->>'administration_instructions' ELSE commercial_drug_details.administration_instructions END,
          contraindications = CASE WHEN v_detail ? 'contraindications' THEN v_detail->>'contraindications' ELSE commercial_drug_details.contraindications END,
          side_effects = CASE WHEN v_detail ? 'side_effects' THEN v_detail->>'side_effects' ELSE commercial_drug_details.side_effects END,
          interactions = CASE WHEN v_detail ? 'interactions' THEN v_detail->>'interactions' ELSE commercial_drug_details.interactions END,
          precautions = CASE WHEN v_detail ? 'precautions' THEN v_detail->>'precautions' ELSE commercial_drug_details.precautions END,
          source_url = CASE WHEN v_detail ? 'source_url' THEN v_detail->>'source_url' ELSE commercial_drug_details.source_url END,
          source_name = CASE WHEN v_detail ? 'source_name' THEN v_detail->>'source_name' ELSE commercial_drug_details.source_name END,
          updated_at = now();
      END IF;

      v_results := v_results || jsonb_build_object(
        'row', v_row_num,
        'so_dang_ky', v_sdk,
        'success', true,
        'is_new', v_is_new
      );

    EXCEPTION WHEN OTHERS THEN
      -- Rollback subtransaction của riêng dòng này nếu có lỗi; không ảnh hưởng các dòng khác
      v_results := v_results || jsonb_build_object(
        'row', v_row_num,
        'so_dang_ky', v_sdk,
        'success', false,
        'error', SQLERRM
      );
    END;
  END LOOP;

  RETURN v_results;
END;
$$;

-- Hàm chạy với quyền của owner (SECURITY DEFINER, bỏ qua RLS) nên chỉ backend được gọi.
-- Mặc định PUBLIC có quyền EXECUTE và Supabase cấp thêm cho anon/authenticated:
-- nếu không thu hồi, ai có publishable key cũng gọi được /rest/v1/rpc/import_drug_batch.
REVOKE ALL ON FUNCTION public.import_drug_batch(jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.import_drug_batch(jsonb) TO service_role;
