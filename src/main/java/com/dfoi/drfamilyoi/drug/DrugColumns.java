package com.dfoi.drfamilyoi.drug;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Cột của {@code commercial_drugs} và {@code commercial_drug_details} mà admin được nhập/sửa (DFOI-21).
 * Thứ tự {@link #TEMPLATE} chính là thứ tự cột của file CSV mẫu (38 cột).
 */
public final class DrugColumns {

    private DrugColumns() { }

    public static final List<String> TEMPLATE = List.of(
            // 29 cột commercial_drugs
            "so_dang_ky", "ten_thuoc", "hoat_chat_chinh", "ham_luong", "dang_bao_che", "duong_dung",
            "dong_goi", "tieu_chuan", "tuoi_tho", "ghi_chu", "so_dang_ky_cu", "so_quyet_dinh",
            "ngay_cap_so_dang_ky", "dot_cap", "cong_ty_dang_ky", "nuoc_dang_ky", "dia_chi_dang_ky",
            "cong_ty_san_xuat", "nuoc_san_xuat", "dia_chi_san_xuat", "phan_loai_thuoc_enum",
            "is_active", "is_da_rut_so_dang_ky", "is_duoc_phep", "is_het_han",
            "ma_so_ho_so_gia_han", "ngay_gia_han_so_dang_ky", "ngay_het_han_so_dang_ky",
            "ngay_tiep_nhan_hs_gia_han",
            // 9 cột commercial_drug_details
            "indications", "dosage_instructions", "administration_instructions",
            "contraindications", "side_effects", "interactions", "precautions",
            "source_url", "source_name"
    );

    public static final Set<String> REQUIRED = Set.of("so_dang_ky", "ten_thuoc");
    public static final Set<String> BOOLEANS = Set.of("is_active", "is_da_rut_so_dang_ky", "is_duoc_phep", "is_het_han");
    public static final Set<String> DATES = Set.of("ngay_cap_so_dang_ky", "ngay_gia_han_so_dang_ky",
            "ngay_het_han_so_dang_ky", "ngay_tiep_nhan_hs_gia_han");
    public static final Set<String> INTEGERS = Set.of("phan_loai_thuoc_enum");

    public static final Set<String> DETAIL_COLUMNS = Set.of(
            "indications", "dosage_instructions", "administration_instructions",
            "contraindications", "side_effects", "interactions", "precautions",
            "source_url", "source_name"
    );

    public static final Set<String> DRUG_COLUMNS;
    static {
        Set<String> s = new HashSet<>(TEMPLATE);
        s.removeAll(DETAIL_COLUMNS);
        DRUG_COLUMNS = Collections.unmodifiableSet(s);
    }

    /** Giá trị mặc định của DB cho commercial_drugs, điền tường minh khi INSERT. */
    public static final Map<String, Object> INSERT_DEFAULTS = Map.of(
            "is_active", true, "is_da_rut_so_dang_ky", false, "is_duoc_phep", false, "is_het_han", false);

    public static final int MAX_DETAIL_TEXT = 20_000;
    public static final int MAX_DRUG_TEXT = 2_000;
    public static final int MAX_SHORT_TEXT = 500;
    public static final int MAX_SO_DANG_KY = 50;

    private static final Set<String> SHORT_COLUMNS = Set.of(
            "ten_thuoc", "dang_bao_che", "duong_dung", "dong_goi", "ham_luong", "tieu_chuan", "tuoi_tho",
            "so_dang_ky_cu", "so_quyet_dinh", "dot_cap", "nuoc_dang_ky", "nuoc_san_xuat", "ma_so_ho_so_gia_han"
    );

    private static final Pattern SCIENTIFIC = Pattern.compile("^[+-]?\\d+(\\.\\d+)?[eE][+-]?\\d+$");
    /** Chữ, số, khoảng trắng và . _ / ( ) - ; không có dấu nháy, \ { } + , an toàn khi đưa vào DB và URI. */
    private static final Pattern SO_DANG_KY = Pattern.compile("^[\\p{L}\\p{N} ._/()-]+$");

    /** Lý do từ chối so_dang_ky, hoặc null nếu hợp lệ. Luôn là chuỗi, không bao giờ ép sang số. */
    public static String checkSoDangKy(String value) {
        if (value == null || value.isBlank()) return "Thiếu so_dang_ky";
        if (SCIENTIFIC.matcher(value).matches()) {
            return "so_dang_ky ở dạng khoa học (Excel đã ép sang số); hãy định dạng cột là Text rồi nhập lại";
        }
        if (value.length() > MAX_SO_DANG_KY) {
            return "so_dang_ky dài quá " + MAX_SO_DANG_KY + " ký tự (thực tế: " + value.length() + ")";
        }
        if (!SO_DANG_KY.matcher(value).matches()) return "so_dang_ky chứa ký tự không hợp lệ";
        return null;
    }

    public static int maxColumnLength(String column) {
        if (DETAIL_COLUMNS.contains(column)) return MAX_DETAIL_TEXT;
        if ("so_dang_ky".equals(column)) return MAX_SO_DANG_KY;
        if (SHORT_COLUMNS.contains(column)) return MAX_SHORT_TEXT;
        return MAX_DRUG_TEXT;
    }

    /**
     * Chuẩn hóa và kiểm tra một giá trị. Trả về null cho ô trống. Ném {@link IllegalArgumentException}
     * với lý do hiển thị được cho người dùng.
     *
     * @param strict true khi import CSV (ngày đúng yyyy-MM-dd, boolean đúng true/false dạng chữ);
     *               false khi PUT (chấp nhận thêm boolean JSON và timestamp ISO-8601 do GET trả về).
     */
    public static Object convert(String column, Object raw, boolean strict) {
        Object value = raw;
        if (value instanceof String s) {
            s = s.trim();
            if (s.isEmpty()) return null;
            value = s;
        }
        if (value == null) return null;

        if (BOOLEANS.contains(column)) {
            if (value instanceof Boolean b && !strict) return b;
            if (value instanceof String s && (s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false"))) {
                return Boolean.parseBoolean(s);
            }
            throw new IllegalArgumentException(column + " phải là true hoặc false");
        }
        if (INTEGERS.contains(column)) {
            try {
                if (value instanceof Number n && !strict && n.doubleValue() == Math.rint(n.doubleValue())) return n.intValue();
                if (value instanceof String s) return Integer.parseInt(s);
            } catch (NumberFormatException ignored) { /* falls through */ }
            throw new IllegalArgumentException(column + " phải là số nguyên");
        }
        if (DATES.contains(column)) {
            if (!(value instanceof String s)) throw new IllegalArgumentException(column + " phải có dạng yyyy-MM-dd");
            try {
                LocalDate d = LocalDate.parse(s);
                if (d.getYear() < 1900 || d.getYear() > 2100) throw new IllegalArgumentException(column + " nằm ngoài khoảng 1900-2100");
                return d + "T00:00:00Z";
            } catch (DateTimeParseException e) {
                if (!strict) {
                    try {
                        return OffsetDateTime.parse(s).toString();
                    } catch (DateTimeParseException ignored) { /* falls through */ }
                }
                throw new IllegalArgumentException(column + " phải có dạng yyyy-MM-dd");
            }
        }
        if (!(value instanceof String s)) throw new IllegalArgumentException(column + " phải là chuỗi");
        int limit = maxColumnLength(column);
        if (s.length() > limit) {
            throw new IllegalArgumentException(column + " dài quá " + limit + " ký tự (thực tế: " + s.length() + ")");
        }
        return s;
    }
}
