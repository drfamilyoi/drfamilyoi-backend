package com.dfoi.drfamilyoi.drug;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * DFOI-21: danh sách, chi tiết, sửa và bật/tắt thuốc ({@code commercial_drugs} và {@code commercial_drug_details}).
 * Không có xóa cứng: thuốc bị ẩn bằng {@code is_active=false}. Mọi truy vấn qua {@code service_role}; quyền ADMIN do controller kiểm.
 */
@Service
public class DrugAdminService {

    private static final Logger log = LoggerFactory.getLogger(DrugAdminService.class);

    private static final String TABLE = "/rest/v1/commercial_drugs";
    private static final String DETAILS_TABLE = "/rest/v1/commercial_drug_details";

    /** Chỉ các cột bảng danh sách cần (chỉ 1 bảng commercial_drugs). */
    private static final String LIST_COLUMNS = "id,ten_thuoc,hoat_chat_chinh,ham_luong,dang_bao_che,so_dang_ky,"
            + "cong_ty_dang_ky,cong_ty_san_xuat,nuoc_san_xuat,phan_loai_thuoc_enum,is_active,is_het_han,"
            + "is_da_rut_so_dang_ky,ngay_het_han_so_dang_ky,created_at";

    /** Chi tiết một thuốc: lấy toàn bộ cột của commercial_drugs, kèm details (commercial_drug_details) và monograph (clinical_monographs). */
    private static final String DETAIL_SELECT = "*,details:commercial_drug_details(*),"
            + "monograph:clinical_monographs!commercial_drugs_monograph_id_fkey("
            + "id,active_ingredient_name,pharmacological_class,indications,contraindications,side_effects,interactions,created_at)";

    private static final Set<String> SORTABLE = Set.of("ten_thuoc", "so_dang_ky", "hoat_chat_chinh", "created_at", "is_active");

    /** Gửi lại nguyên object từ GET không được làm PUT hỏng: các trường này bị bỏ qua khi ghi vào commercial_drugs. */
    private static final Set<String> IGNORED_ON_PUT = Set.of("id", "created_at", "monograph");

    /** Các cột được phép cập nhật của commercial_drug_details. */
    private static final Set<String> DETAIL_COLUMNS = Set.of(
            "indications", "dosage_instructions", "administration_instructions",
            "contraindications", "side_effects", "interactions", "precautions",
            "source_url", "source_name"
    );

    /** Các trường bỏ qua bên trong details khi client gửi lại nguyên response GET. */
    private static final Set<String> IGNORED_DETAIL_KEYS = Set.of("commercial_drug_id", "source_retrieved_at", "updated_at");

    private static final Pattern UUID = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    /** Ký tự làm hỏng cú pháp filter PostgREST (, ( ) *), wildcard %, hoặc template URI ({ }) và ký tự điều khiển. */
    private static final Pattern UNSAFE_KEYWORD = Pattern.compile("[,()*%\\\\\"{}:+;\\p{Cntrl}]");
    private static final int MAX_KEYWORD = 100;
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;

    private final SupabaseClients supabase;

    public DrugAdminService(SupabaseClients supabase) {
        this.supabase = supabase;
    }

    /** {@code GET /admin/drugs}: phân trang ở server; {@code page} bắt đầu từ 1. */
    public Map<String, Object> list(String search, Integer page, Integer size, Boolean isActive, String sortBy, String sortDir) {
        int p = page == null || page < 1 ? 1 : page;
        int s = size == null || size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        String column = sortBy == null || sortBy.isBlank() ? "created_at" : sortBy.trim();
        if (!SORTABLE.contains(column)) throw HttpError.badRequest("sortBy phải là một trong: " + String.join(", ", new java.util.TreeSet<>(SORTABLE)));
        String dir = sortDir == null || sortDir.isBlank() ? "desc" : sortDir.trim().toLowerCase();
        if (!dir.equals("asc") && !dir.equals("desc")) throw HttpError.badRequest("sortDir phải là asc hoặc desc");
        String keyword = keyword(search);

        ResponseEntity<JsonNode> res;
        try {
            res = fetchPage(keyword, isActive, column, dir, s, (p - 1) * s);
        } catch (PostgrestException e) {
            if (e.getStatus().value() != 416) throw e;
            res = fetchPage(keyword, isActive, column, dir, 1, 0);   // trang vượt quá cuối: chỉ cần tổng số
            long total = total(res);
            return page(new ArrayList<>(), p, s, total);
        }
        JsonNode body = res.getBody();
        return page(body == null ? new ArrayList<>() : body, p, s, total(res));
    }

    private ResponseEntity<JsonNode> fetchPage(String keyword, Boolean isActive, String column, String dir, int limit, int offset) {
        return supabase.asAdmin().get()
                .uri(u -> {
                    u.path(TABLE).queryParam("select", LIST_COLUMNS)
                            .queryParam("order", column + "." + dir + ",id.asc")
                            .queryParam("limit", limit).queryParam("offset", offset);
                    if (isActive != null) u.queryParam("is_active", "eq." + isActive);
                    if (!keyword.isEmpty()) {
                        u.queryParam("or", "(ten_thuoc.ilike.*" + keyword + "*,hoat_chat_chinh.ilike.*" + keyword
                                + "*,so_dang_ky.ilike.*" + keyword + "*)");
                    }
                    return u.build();
                })
                .header("Prefer", "count=exact")
                .accept(MediaType.APPLICATION_JSON)
                .retrieve().toEntity(JsonNode.class);
    }

    private static Map<String, Object> page(Object items, int page, int size, long total) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("page", page);
        out.put("size", size);
        out.put("total_items", total);
        out.put("total_pages", total == 0 ? 0 : (int) ((total + size - 1) / size));
        return out;
    }

    // Content-Range có dạng "0-19/1234" hoặc "*" + "/0" khi không có dòng nào.
    private static long total(ResponseEntity<JsonNode> res) {
        String range = res.getHeaders().getFirst("Content-Range");
        if (range == null || !range.contains("/")) return 0;
        try {
            return Long.parseLong(range.substring(range.indexOf('/') + 1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Cắt độ dài, bỏ ký tự làm hỏng cú pháp filter, gộp khoảng trắng. */
    static String keyword(String raw) {
        if (raw == null) return "";
        String s = raw.length() > MAX_KEYWORD ? raw.substring(0, MAX_KEYWORD) : raw;
        return UNSAFE_KEYWORD.matcher(s).replaceAll(" ").trim().replaceAll("\\s+", " ");
    }

    /** {@code GET /admin/drugs/{id}}: toàn bộ cột kèm details và monograph lâm sàng (nếu có). */
    public JsonNode detail(String id) {
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path(TABLE).queryParam("id", "eq." + uuid(id)).queryParam("select", DETAIL_SELECT).queryParam("limit", 1).build())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve().body(JsonNode.class);
        if (rows == null || rows.size() != 1) throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy thuốc");
        return normalize(rows.get(0));
    }

    /**
     * {@code PUT /admin/drugs/{id}}: cập nhật các trường được phép của commercial_drugs và commercial_drug_details.
     * Hỗ trợ cập nhật details qua object lồng nhau {"details": {...}} hoặc các trường trực tiếp (indications,...).
     * Trả về chi tiết toàn diện (kèm details và monograph).
     */
    public JsonNode update(String adminId, String id, Map<String, Object> body) {
        String drugId = uuid(id);
        if (body == null || body.isEmpty()) throw HttpError.badRequest("Body rỗng");

        Map<String, Object> drugPatch = new LinkedHashMap<>();
        Map<String, Object> detailPatch = new LinkedHashMap<>();
        List<String> unknown = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        for (Map.Entry<String, Object> e : body.entrySet()) {
            String key = e.getKey();
            if (IGNORED_ON_PUT.contains(key)) continue;

            // Xử lý nested object details
            if (key.equals("details") || key.equals("commercial_drug_details")) {
                Object val = e.getValue();
                if (val instanceof Map<?, ?> map) {
                    for (Map.Entry<?, ?> de : map.entrySet()) {
                        String dKey = String.valueOf(de.getKey());
                        if (IGNORED_DETAIL_KEYS.contains(dKey)) continue;
                        if (!DETAIL_COLUMNS.contains(dKey)) {
                            unknown.add("details." + dKey);
                            continue;
                        }
                        detailPatch.put(dKey, toTextOrNull(de.getValue()));
                    }
                } else if (val != null) {
                    errors.add("details phải là một JSON object");
                }
                continue;
            }

            // Trường trực tiếp của commercial_drug_details
            if (DETAIL_COLUMNS.contains(key)) {
                detailPatch.put(key, toTextOrNull(e.getValue()));
                continue;
            }

            if (key.equals("monograph_id")) {
                Object v = e.getValue();
                if (v == null || (v instanceof String s && s.isBlank())) drugPatch.put(key, null);
                else if (v instanceof String s && UUID.matcher(s.trim()).matches()) drugPatch.put(key, s.trim());
                else errors.add("monograph_id phải là UUID hoặc null");
                continue;
            }

            if (!DrugColumns.TEMPLATE.contains(key)) {
                unknown.add(key.length() > 40 ? key.substring(0, 40) + "…" : key);
                continue;
            }

            try {
                Object v = DrugColumns.convert(key, e.getValue(), false);
                if (v == null && (DrugColumns.REQUIRED.contains(key) || DrugColumns.BOOLEANS.contains(key))) {
                    errors.add(key + " không được để trống");
                } else if (key.equals("so_dang_ky") && v != null) {
                    String err = DrugColumns.checkSoDangKy((String) v);
                    if (err != null) errors.add(err); else drugPatch.put(key, v);
                } else {
                    drugPatch.put(key, v);
                }
            } catch (IllegalArgumentException ex) {
                errors.add(ex.getMessage());
            }
        }

        if (!unknown.isEmpty()) throw HttpError.badRequest("Trường không được phép sửa: " + String.join(", ", unknown));
        if (!errors.isEmpty()) throw HttpError.badRequest(String.join("; ", errors));
        if (drugPatch.isEmpty() && detailPatch.isEmpty()) throw HttpError.badRequest("Không có trường nào để cập nhật");

        // so_dang_ky chưa UNIQUE ở DB nên tự chặn trùng khi đổi số đăng ký.
        if (drugPatch.get("so_dang_ky") instanceof String sdk) {
            JsonNode clash = supabase.asAdmin().get()
                    .uri(u -> u.path(TABLE).queryParam("select", "id").queryParam("so_dang_ky", "eq." + sdk)
                            .queryParam("id", "neq." + drugId).queryParam("limit", 1).build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve().body(JsonNode.class);
            if (clash != null && clash.size() > 0) throw new HttpError(HttpStatus.CONFLICT, "so_dang_ky đã tồn tại ở thuốc khác");
        }

        // Cập nhật commercial_drugs nếu có trường thuộc bảng này
        if (!drugPatch.isEmpty()) {
            log.info("[drugs/update] admin={} drug={} fields={}", adminId, drugId, drugPatch.keySet());
            patchOne(drugId, drugPatch);
        } else {
            // Đảm bảo thuốc tồn tại
            ensureExists(drugId);
        }

        // Upsert commercial_drug_details nếu có trường thuộc details
        if (!detailPatch.isEmpty()) {
            detailPatch.put("commercial_drug_id", drugId);
            detailPatch.put("updated_at", OffsetDateTime.now().toString());
            log.info("[drugs/update-details] admin={} drug={} fields={}", adminId, drugId, detailPatch.keySet());
            upsertDetails(drugId, detailPatch);
        }

        // Trả về view chi tiết đầy đủ (kèm details và monograph)
        return detail(drugId);
    }

    private void upsertDetails(String drugId, Map<String, Object> patch) {
        try {
            supabase.asAdmin().post()
                    .uri(u -> u.path(DETAILS_TABLE).queryParam("on_conflict", "commercial_drug_id").build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Prefer", "resolution=merge-duplicates")
                    .accept(MediaType.APPLICATION_JSON)
                    .body(patch)
                    .retrieve().toBodilessEntity();
        } catch (PostgrestException e) {
            log.error("[drugs/update-details] Lỗi upsert commercial_drug_details cho {}: {}", drugId, e.getMessage());
            throw e;
        }
    }

    private void ensureExists(String id) {
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path(TABLE).queryParam("id", "eq." + id).queryParam("select", "id").queryParam("limit", 1).build())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve().body(JsonNode.class);
        if (rows == null || rows.size() != 1) throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy thuốc");
    }

    private static Object toTextOrNull(Object v) {
        if (v == null) return null;
        if (v instanceof String s) {
            String trimmed = s.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
        return v.toString();
    }

    private static JsonNode normalize(JsonNode row) {
        if (row instanceof ObjectNode obj) {
            JsonNode det = obj.get("details");
            if (det != null && det.isArray()) {
                if (!det.isEmpty()) {
                    obj.set("details", det.get(0));
                } else {
                    obj.putNull("details");
                }
            }
        }
        return row;
    }

    /** {@code PATCH /admin/drugs/{id}/active}: bật/tắt, không xóa cứng. */
    public JsonNode setActive(String adminId, String id, Boolean active) {
        String drugId = uuid(id);
        if (active == null) throw HttpError.badRequest("isActive phải là true hoặc false");
        log.info("[drugs/active] admin={} drug={} active={}", adminId, drugId, active);
        return patchOne(drugId, Map.of("is_active", active));
    }

    private JsonNode patchOne(String id, Map<String, Object> patch) {
        JsonNode rows;
        try {
            rows = supabase.asAdmin().patch()
                    .uri(u -> u.path(TABLE).queryParam("id", "eq." + id).build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Prefer", "return=representation")
                    .accept(MediaType.APPLICATION_JSON)
                    .body(patch)
                    .retrieve().body(JsonNode.class);
        } catch (PostgrestException e) {
            if ("23503".equals(e.getCode())) throw HttpError.badRequest("monograph_id không tồn tại");
            throw e;
        }
        if (rows == null || rows.size() != 1) throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy thuốc");
        return rows.get(0);
    }

    private static String uuid(String id) {
        if (id == null || !UUID.matcher(id).matches()) throw HttpError.badRequest("id phải là UUID hợp lệ");
        return id;
    }
}
