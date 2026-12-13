package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.cache.JsonCache;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.UriBuilder;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.args;

@Service
public class AdminPharmacyService {
    private static final String LOCATIONS = "/rest/v1/pharmacy_locations";
    private static final String ORDERS = "/rest/v1/orders";
    private static final String PHARMACY_FIELDS = "id,name,address,phone,gpp_number,logo_path,is_active,needs_admin_details";
    private static final Set<String> ORDER_STATUSES = Set.of(
            "PENDING", "ACCEPTED", "AWAITING_PAYMENT", "SHIPPING", "DELIVERY_FAILED", "DELIVERED", "CANNOT_FULFIL", "CANCELLED");
    private static final String ORDER_PEOPLE = "customer:users!orders_user_id_fkey(full_name),"
            + "pharmacist:users!orders_pharmacist_id_fkey(full_name)";
    private static final String ORDER_SUMMARY = "id,code,created_at,status,pharmacy_id,pharmacy_name,pharmacy_address,total_vnd,prescription_id,"
            + ORDER_PEOPLE;
    private static final String ORDER_DETAIL = "*," + ORDER_PEOPLE
            + ",beneficiary:users!orders_for_member_id_fkey(full_name)"
            + ",items:order_items(*)"
            + ",payments!payments_order_id_fkey(id,reference,amount,list_price_vnd,payment_method,gateway,gateway_txn_id,status,failure_reason,"
            + "created_at,paid_at,settled_at,updated_at,refund_reason,refund_failure,refund_escalated_at,refunded_at,refund_gateway_ref)"
            + ",payout:order_payouts(*,reversal:order_payout_reversals(created_at))"
            + ",reports!reports_order_id_fkey(id,reference,status)"
            + ",transfers:order_pharmacy_history(*,pharmacist:users!order_pharmacy_history_pharmacist_id_fkey(full_name))";
    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

    private final SupabaseClients supabase;
    private final JsonCache cache;
    private final ConsultationRpc rpc;

    public AdminPharmacyService(SupabaseClients supabase, JsonCache cache, ConsultationRpc rpc) {
        this.supabase = supabase;
        this.cache = cache;
        this.rpc = rpc;
    }

    public Page pharmacies(Boolean active, int page, int size) {
        return list(LOCATIONS, PHARMACY_FIELDS, "name.asc.nullslast,id.asc", page, size, uri -> {
            if (active != null) uri.queryParam("is_active", "eq." + active);
        });
    }

    public JsonNode pharmacySummary() {
        return supabase.asAdmin().get().uri("/rest/v1/rpc/admin_pharmacy_summary").retrieve().body(JsonNode.class);
    }

    public JsonNode pharmacy(UUID id) {
        return one(LOCATIONS, id, PHARMACY_FIELDS
                + ",members:pharmacies(pharmacist_id,profile:pharmacist_profiles(users(full_name)))",
                "Không tìm thấy nhà thuốc");
    }

    public JsonNode update(UUID id, String name, String address, String phone, String gpp, MultipartFile logo) {
        Map<String, Object> changes = new LinkedHashMap<>();
        if (name != null) changes.put("name", required(name, "Tên nhà thuốc", 150));
        if (address != null) changes.put("address", required(address, "Địa chỉ nhà thuốc", 300));
        if (phone != null) {
            if (!phone.strip().matches("\\+?[0-9][0-9 .()-]{6,24}")) {
                throw HttpError.badRequest("Số điện thoại nhà thuốc không hợp lệ");
            }
            changes.put("phone", phone.strip());
        }
        if (gpp != null) changes.put("gpp_number", required(gpp, "Số GPP", 80));
        if (logo != null && !logo.isEmpty()) {
            one(LOCATIONS, id, "id", "Không tìm thấy nhà thuốc");
            changes.put("logo_path", uploadLogo(id, logo));
        }
        if (changes.isEmpty()) return pharmacy(id);
        JsonNode updated = patchPharmacy(id, changes);
        cache.bump(ConsultationRequestService.DIRECTORY_GENERATION);
        return updated;
    }

    public JsonNode deactivate(UUID id) {
        return patchPharmacy(id, Map.of("is_active", false));
    }

    public JsonNode activate(UUID id) {
        return patchPharmacy(id, Map.of("is_active", true));
    }

    public void move(UUID pharmacistId, UUID pharmacyId) {
        try {
            supabase.asAdmin().post().uri("/rest/v1/rpc/admin_move_pharmacist_pharmacy")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("p_pharmacist", pharmacistId, "p_location", pharmacyId))
                    .retrieve().toBodilessEntity();
        } catch (PostgrestException e) {
            if ("PT404".equals(e.getCode()) || "PT409".equals(e.getCode())) {
                throw new HttpError(HttpStatus.valueOf(e.getStatus().value()), e.getMessage());
            }
            throw e;
        }
        cache.bump(ConsultationRequestService.DIRECTORY_GENERATION);
    }

    public Page orders(String status, UUID pharmacyId, LocalDate from, LocalDate to, int page, int size, Boolean prescription, String attention) {
        if (status != null && !ORDER_STATUSES.contains(status)) throw HttpError.badRequest("Trạng thái đơn không hợp lệ");
        if (attention != null && !Set.of("PAYOUT", "UNFULFILLED", "SHIPPING", "DELIVERY_FAILED").contains(attention)) {
            throw HttpError.badRequest("Bộ lọc cần xử lý không hợp lệ");
        }
        OrderDates dates = OrderDates.of(from, to);
        boolean needsPayout = "PAYOUT".equals(attention);
        return list(ORDERS, ORDER_SUMMARY + (needsPayout ? ",pendingPayout:order_payouts!inner(status,payment:payments!inner(status))" : ""), "created_at.desc,id.desc", page, size, uri -> {
            if (status != null) uri.queryParam("status", "eq." + status);
            if (prescription != null) uri.queryParam("prescription_id", prescription ? "not.is.null" : "is.null");
            if (needsPayout) uri.queryParam("pendingPayout.status", "eq.NO_ACCOUNT")
                    .queryParam("pendingPayout.payment.status", "eq.PAID").queryParam("status", "in.(SHIPPING,DELIVERED)");
            if ("UNFULFILLED".equals(attention)) uri.queryParam("status", "eq.CANNOT_FULFIL");
            if ("DELIVERY_FAILED".equals(attention)) uri.queryParam("status", "eq.DELIVERY_FAILED");
            if ("SHIPPING".equals(attention)) uri.queryParam("status", "eq.SHIPPING").queryParam("updated_at", "lt." + Instant.now().minusSeconds(86400));
            if (pharmacyId != null) uri.queryParam("pharmacy_id", "eq." + pharmacyId);
            if (dates.start() != null) uri.queryParam("created_at", "gte." + dates.start());
            if (dates.end() != null) uri.queryParam("created_at", "lt." + dates.end());
        });
    }

    public JsonNode retryOrderPayout(String admin, UUID orderId) {
        return rpc.call("admin_retry_order_payout", args("p_admin", admin, "p_order", orderId));
    }

    public JsonNode prescriptions(String admin, String status, int page, int size) {
        if (status != null && !Set.of("WAITING", "REVIEWING", "REVIEWED").contains(status)) {
            throw HttpError.badRequest("Trạng thái toa không hợp lệ");
        }
        return rpc.call("admin_prescription_purchase_queue",
                args("p_admin", admin, "p_status", status, "p_page", Math.max(0, page), "p_size", Math.max(1, Math.min(size, 100))));
    }

    public Page consultations(String status, String mode, UUID pharmacist, Integer maxRating, int page, int size) {
        if (mode != null && !Set.of("FREE", "PLAN", "PAID").contains(mode)) {
            throw HttpError.badRequest("Loại tư vấn không hợp lệ");
        }
        if (maxRating != null && (maxRating < 1 || maxRating > 5)) {
            throw HttpError.badRequest("Đánh giá phải từ 1 đến 5");
        }
        return list("/rest/v1/consultation_sessions",
                "id,status,consultation_mode,created_at,ended_at,rating,feedback,pharmacist_id,"
                + "patient:users!consultation_sessions_patient_id_fkey(full_name),"
                + "pharmacist:users!consultation_sessions_pharmacist_id_fkey(full_name),"
                + "payments!payments_session_id_fkey(id,status,reference,amount),reports!reports_session_id_fkey(id,reference,status)",
                "created_at.desc,id.desc", page, size, uri -> {
                    uri.queryParam("order_id", "is.null").queryParam("prescription_purchase_id", "is.null");
                    if (status != null) uri.queryParam("status", "eq." + status);
                    if (mode != null) uri.queryParam("consultation_mode", "eq." + mode);
                    if (pharmacist != null) uri.queryParam("pharmacist_id", "eq." + pharmacist);
                    if (maxRating != null) uri.queryParam("rating", "lte." + maxRating);
                });
    }

    public JsonNode orderSummary(UUID pharmacyId, LocalDate from, LocalDate to) {
        OrderDates dates = OrderDates.of(from, to);
        return supabase.asAdmin().get()
                .uri(u -> {
                    u.path("/rest/v1/rpc/admin_order_summary");
                    if (pharmacyId != null) u.queryParam("p_pharmacy", pharmacyId);
                    if (dates.start() != null) u.queryParam("p_from", dates.start());
                    if (dates.end() != null) u.queryParam("p_until", dates.end());
                    return u.build();
                })
                .retrieve().body(JsonNode.class);
    }

    public JsonNode order(UUID id) {
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path(ORDERS).queryParam("id", "eq." + id).queryParam("select", ORDER_DETAIL)
                        .queryParam("items.order", "drug_name.asc,id.asc")
                        .queryParam("payments.order", "created_at.desc,id.desc")
                        .queryParam("transfers.order", "routed_at.asc,id.asc").build())
                .retrieve().body(JsonNode.class);
        return first(rows, "Không tìm thấy đơn hàng");
    }

    private Page list(String path, String fields, String order, int page, int size, Consumer<UriBuilder> filters) {
        if (page < 0 || size < 1 || size > 100) throw HttpError.badRequest("Trang hoặc số kết quả không hợp lệ");
        ResponseEntity<JsonNode> response = supabase.asAdmin().get()
                .uri(u -> {
                    u.path(path).queryParam("select", fields).queryParam("order", order)
                            .queryParam("limit", size).queryParam("offset", (long) page * size);
                    filters.accept(u);
                    return u.build();
                })
                .header("Prefer", "count=exact").retrieve().toEntity(JsonNode.class);
        String range = response.getHeaders().getFirst("Content-Range");
        long total = range == null || range.endsWith("*") ? -1 : Long.parseLong(range.substring(range.lastIndexOf('/') + 1));
        return new Page(response.getBody(), page, size, total);
    }

    private JsonNode one(String path, UUID id, String fields, String notFound) {
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path(path).queryParam("id", "eq." + id).queryParam("select", fields).build())
                .retrieve().body(JsonNode.class);
        return first(rows, notFound);
    }

    private JsonNode patchPharmacy(UUID id, Map<String, Object> changes) {
        JsonNode rows = supabase.asAdmin().patch()
                .uri(u -> u.path(LOCATIONS).queryParam("id", "eq." + id).queryParam("select", PHARMACY_FIELDS).build())
                .header("Prefer", "return=representation")
                .contentType(MediaType.APPLICATION_JSON).body(changes).retrieve().body(JsonNode.class);
        return first(rows, "Không tìm thấy nhà thuốc");
    }

    private String uploadLogo(UUID id, MultipartFile logo) {
        if (logo.getSize() > 5 * 1024 * 1024) throw HttpError.badRequest("Logo nhà thuốc tối đa 5 MB");
        byte[] bytes;
        try {
            bytes = logo.getBytes();
        } catch (IOException e) {
            throw HttpError.badRequest("Không thể đọc logo nhà thuốc");
        }
        String extension = PharmacistService.sniff(bytes);
        if (extension == null || "pdf".equals(extension)) {
            throw HttpError.badRequest("Logo nhà thuốc phải là ảnh JPG, PNG hoặc WEBP");
        }
        String file = UUID.randomUUID() + "." + extension;
        String mime = "jpg".equals(extension) ? "jpeg" : extension;
        supabase.asAdmin().post()
                .uri(u -> u.pathSegment("storage", "v1", "object", PharmacistService.DOCS_BUCKET,
                        "pharmacy-logos", id.toString(), file).build())
                .contentType(MediaType.parseMediaType("image/" + mime)).body(bytes).retrieve().toBodilessEntity();
        return "pharmacy-logos/" + id + "/" + file;
    }

    private static JsonNode first(JsonNode rows, String notFound) {
        if (rows == null || rows.isEmpty()) throw new HttpError(HttpStatus.NOT_FOUND, notFound);
        return rows.get(0);
    }

    private static String required(String value, String field, int max) {
        String text = value.strip();
        if (text.isBlank() || text.codePointCount(0, text.length()) > max) {
            throw HttpError.badRequest(field + " là bắt buộc và tối đa " + max + " ký tự");
        }
        return text;
    }

    private record OrderDates(Instant start, Instant end) {
        static OrderDates of(LocalDate from, LocalDate to) {
            if (from != null && to != null && to.isBefore(from)) {
                throw HttpError.badRequest("Đến ngày phải từ ngày bắt đầu trở đi");
            }
            if (LocalDate.MAX.equals(to)) throw HttpError.badRequest("Đến ngày không hợp lệ");
            return new OrderDates(from == null ? null : from.atStartOfDay(VIETNAM).toInstant(),
                    to == null ? null : to.plusDays(1).atStartOfDay(VIETNAM).toInstant());
        }
    }

    public record Page(JsonNode content, int page, int size, long total) { }
}
