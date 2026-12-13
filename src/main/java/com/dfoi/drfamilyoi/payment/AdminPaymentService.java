package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.args;

/**
 * DFOI-16 subscription payments (read-only) and, DFOI-308, consultation payments, refunds, pricing and invoices.
 * The recorded pharmacist payouts tab reuses {@link PayoutService#list}.
 */
@Service
public class AdminPaymentService {

    private static final Set<String> STATUSES =
            Set.of("PENDING", "PAID", "FAILED", "CANCELLED", "SETTLED", "REFUND_PENDING", "REFUNDED");
    private static final String TRANSACTION_COLUMNS = "id,patient_id,pharmacist_id,reference,gateway,amount,list_price_vnd,"
            + "status,purpose,order_id,session_id,booking_id,gateway_txn_id,created_at,paid_at,settled_at,"
            + "refund_reason,refund_attempts,refund_failure,refund_escalated_at,refunded_at,refund_gateway_ref";
    private static final Set<String> PACKAGES = Set.of("FAMILY", "GOLD");
    private static final Set<String> GATEWAYS = Set.of("VNPAY", "MOMO", "PAYOS");
    private static final String COLUMNS =
            "id,patient_id,reference,package,gateway,amount,list_price_vnd,status,gateway_txn_id,failure_reason,created_at,paid_at";

    private final SupabaseClients supabase;
    private final PayoutService payouts;
    private final ConsultationRpc rpc;

    public AdminPaymentService(SupabaseClients supabase, PayoutService payouts, ConsultationRpc rpc) {
        this.supabase = supabase;
        this.payouts = payouts;
        this.rpc = rpc;
    }

    /**
     * {@code GET /admin/payments}: newest first. {@code from}/{@code to} are dates (VN), inclusive;
     * {@code q} matches the reference, or a user's email or name.
     */
    public Map<String, Object> list(String from, String to, String status, String pkg, String gateway, String q,
                                    int page, int size) {
        LocalDate fromDay = day(from), toDay = day(to);
        if (fromDay != null && toDay != null && toDay.isBefore(fromDay)) throw HttpError.badRequest("to is before from");
        check(status, STATUSES, "status");
        check(pkg, PACKAGES, "package");
        check(gateway, GATEWAYS, "gateway");
        String term = q == null ? "" : q.trim().replaceAll("[,()*%]", " ").trim();   // PostgREST filter syntax
        List<String> matchingUsers = term.isEmpty() ? List.of() : usersMatching(term);
        PayoutService.Paging p = PayoutService.Paging.of(page, size);

        ResponseEntity<JsonNode> res = supabase.asAdmin().get()
                .uri(u -> {
                    u.path("/rest/v1/payments").queryParam("select", COLUMNS)
                            .queryParam("package", "not.is.null")      // the old per-consultation rows are not subscriptions
                            .queryParam("order", "created_at.desc")
                            .queryParam("limit", p.size()).queryParam("offset", p.offset());
                    List<String> and = new ArrayList<>();
                    if (fromDay != null) and.add("created_at.gte." + PayoutService.vnMidnight(fromDay));
                    if (toDay != null) and.add("created_at.lt." + PayoutService.vnMidnight(toDay.plusDays(1)));
                    if (!and.isEmpty()) u.queryParam("and", "(" + String.join(",", and) + ")");
                    if (status != null && !status.isBlank()) u.queryParam("status", "eq." + status);
                    if (pkg != null && !pkg.isBlank()) u.queryParam("package", "eq." + pkg);
                    if (gateway != null && !gateway.isBlank()) u.queryParam("gateway", "eq." + gateway);
                    if (!term.isEmpty()) {
                        String or = "reference.ilike.*" + term + "*";
                        if (!matchingUsers.isEmpty()) or += ",patient_id.in.(" + String.join(",", matchingUsers) + ")";
                        u.queryParam("or", "(" + or + ")");
                    }
                    return u.build();
                })
                .header("Prefer", "count=exact")
                .retrieve().toEntity(JsonNode.class);
        JsonNode rows = res.getBody();
        Map<String, JsonNode> people = payouts.users(PayoutService.ids(rows, "patient_id"));
        List<Map<String, Object>> content = new ArrayList<>();
        if (rows != null) for (JsonNode r : rows) content.add(view(r, people));
        return p.page(content, PayoutService.Paging.total(res));
    }

    /** {@code GET /admin/payments/{id}}: one payment with its payer and the period it bought. */
    public Map<String, Object> detail(String id) {
        if (!PayoutService.UUID_TEXT.matcher(id).matches()) throw HttpError.badRequest("invalid payment id");
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/payments").queryParam("select", COLUMNS)
                        .queryParam("id", "eq." + id).queryParam("package", "not.is.null").build())
                .retrieve().body(JsonNode.class);
        if (rows == null || rows.size() != 1) throw new HttpError(HttpStatus.NOT_FOUND, "payment not found");
        JsonNode row = rows.get(0);
        Map<String, Object> out = view(row, payouts.users(PayoutService.ids(List.of(row), "patient_id")));
        JsonNode sub = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/subscriptions").queryParam("select", "starts_at,ends_at")
                        .queryParam("payment_id", "eq." + id).build())
                .retrieve().body(JsonNode.class);
        out.put("coveredFrom", sub != null && sub.size() == 1 ? sub.get(0).get("starts_at") : null);
        out.put("coveredTo", sub != null && sub.size() == 1 ? sub.get(0).get("ends_at") : null);
        return out;
    }

    private List<String> usersMatching(String term) {
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/users").queryParam("select", "id")
                        .queryParam("or", "(email.ilike.*" + term + "*,full_name.ilike.*" + term + "*)")
                        .queryParam("limit", 50).build())
                .retrieve().body(JsonNode.class);
        List<String> out = new ArrayList<>();
        if (rows != null) for (JsonNode r : rows) out.add(r.path("id").asString(""));
        return out;
    }

    private static Map<String, Object> view(JsonNode r, Map<String, JsonNode> people) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : COLUMNS.split(",")) out.put(k, r.get(k));
        JsonNode user = people.get(r.path("patient_id").asString(""));
        Map<String, Object> who = new LinkedHashMap<>();
        who.put("id", r.path("patient_id").asString(null));
        who.put("full_name", user == null ? null : user.path("full_name").asString(null));
        who.put("email", user == null ? null : user.path("email").asString(null));
        out.put("user", who);
        return out;
    }

    /** {@code GET /admin/payments?purpose=CONSULTATION}: held, settled and refunded consultations; {@code escalated} = 3 failed refunds. */
    public Map<String, Object> transactions(String purpose, String status, boolean escalated, int page, int size) {
        check(status, STATUSES, "status");
        PayoutService.Paging p = PayoutService.Paging.of(page, size);
        ResponseEntity<JsonNode> res = supabase.asAdmin().get()
                .uri(u -> {
                    u.path("/rest/v1/payments").queryParam("select", TRANSACTION_COLUMNS)
                            .queryParam("purpose", "eq." + purpose)
                            .queryParam("order", "created_at.desc")
                            .queryParam("limit", p.size()).queryParam("offset", p.offset());
                    if (status != null && !status.isBlank()) u.queryParam("status", "eq." + status);
                    if (escalated) u.queryParam("refund_escalated_at", "not.is.null");
                    return u.build();
                })
                .header("Prefer", "count=exact")
                .retrieve().toEntity(JsonNode.class);
        JsonNode rows = res.getBody();
        Map<String, JsonNode> people = payouts.users(PayoutService.ids(rows, "patient_id", "pharmacist_id"));
        List<Map<String, Object>> content = new ArrayList<>();
        if (rows != null) for (JsonNode r : rows) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (String k : TRANSACTION_COLUMNS.split(",")) out.put(k, r.get(k));
            out.put("patient", people.get(r.path("patient_id").asString("")));
            out.put("pharmacist", people.get(r.path("pharmacist_id").asString("")));
            content.add(out);
        }
        return p.page(content, PayoutService.Paging.total(res));
    }

    public JsonNode retryRefund(String admin, String payment) {
        return rpc.call("admin_retry_refund", args("p_admin", admin, "p_payment", ConsultationRpc.uuid(payment, "payment id")));
    }

    public JsonNode orderCommission() {
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/platform_settings").queryParam("select", "order_commission_rate")
                        .queryParam("id", "eq.true").build()).retrieve().body(JsonNode.class);
        if (rows == null || rows.isEmpty()) throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy cấu hình phí");
        return tools.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                .put("commissionRate", rows.get(0).path("order_commission_rate").decimalValue());
    }

    public JsonNode updateOrderCommission(String admin, Map<String, Object> body) {
        if (body == null || !(body.get("commissionRate") instanceof Number)) {
            throw HttpError.badRequest("commissionRate must be a number");
        }
        return rpc.call("admin_update_order_commission", args("p_admin", admin, "p_rate", body.get("commissionRate")));
    }

    /** DFOI-341: commission and minimum fee only; per-pharmacist fees replaced the tiers (086). */
    public Map<String, Object> pricing() {
        JsonNode s = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/platform_settings").queryParam("select", "commission_rate,min_consultation_fee_vnd").build())
                .retrieve().body(JsonNode.class);
        JsonNode row = s != null && s.size() == 1 ? s.get(0) : null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("commissionRate", row == null ? null : row.path("commission_rate").decimalValue());
        out.put("minConsultationFeeVnd", row == null ? null : row.path("min_consultation_fee_vnd").asInt());
        return out;
    }

    /** {@code {commissionRate, minConsultationFeeVnd}}; rules in 086 admin_update_platform_pricing. */
    public JsonNode updatePricing(String admin, Map<String, Object> body) {
        if (body == null) throw HttpError.badRequest("body required");
        if (!(body.get("commissionRate") instanceof Number)) throw HttpError.badRequest("commissionRate must be a number");
        if (!(body.get("minConsultationFeeVnd") instanceof Integer)) throw HttpError.badRequest("minConsultationFeeVnd must be an integer");
        return rpc.call("admin_update_platform_pricing", args("p_admin", admin,
                "p_commission_rate", body.get("commissionRate"), "p_min_fee_vnd", body.get("minConsultationFeeVnd")));
    }

    /** Years are shown on the profile only since 086; they never set a price. */
    public JsonNode setYearsExperience(String admin, String pharmacist, Object years) {
        if (!(years instanceof Integer)) throw HttpError.badRequest("years must be an integer");
        JsonNode out = rpc.call("admin_set_years_experience", args("p_admin", admin,
                "p_pharmacist", ConsultationRpc.uuid(pharmacist, "pharmacist id"), "p_years", years));
        if (out instanceof tools.jackson.databind.node.ObjectNode o) { o.remove("tier"); o.remove("feeVnd"); }
        return out;
    }

    public Map<String, Object> invoices(int page, int size) {
        PayoutService.Paging p = PayoutService.Paging.of(page, size);
        ResponseEntity<JsonNode> res = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/consultation_invoices").queryParam("select", "*")
                        .queryParam("order", "issued_at.desc")
                        .queryParam("limit", p.size()).queryParam("offset", p.offset()).build())
                .header("Prefer", "count=exact")
                .retrieve().toEntity(JsonNode.class);
        List<Map<String, Object>> content = new ArrayList<>();
        if (res.getBody() != null) for (JsonNode r : res.getBody()) {
            Map<String, Object> m = new LinkedHashMap<>();
            r.properties().forEach(e -> m.put(e.getKey(), e.getValue()));
            content.add(m);
        }
        return p.page(content, PayoutService.Paging.total(res));
    }

    private static void check(String value, Set<String> allowed, String name) {
        if (value != null && !value.isBlank() && !allowed.contains(value)) {
            throw HttpError.badRequest(name + " must be one of " + allowed);
        }
    }

    private static LocalDate day(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException e) {
            throw HttpError.badRequest("dates must be YYYY-MM-DD");
        }
    }
}
