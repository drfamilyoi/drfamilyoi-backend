package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * DFOI-309 automatic monthly payouts. Every money decision is in migration 083: {@code claim_due_payouts}
 * (from the 5th, VN time; creates the payout and tags its earnings before any transfer), {@code complete_payout},
 * {@code fail_payout} (retry next day, 3 attempts) and {@code admin_retry_payout}. This class transfers and pushes.
 */
@Service
public class PayoutService {

    private static final Logger log = LoggerFactory.getLogger(PayoutService.class);
    static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern MONTH = Pattern.compile("\\d{4}-\\d{2}");
    private static final List<String> STATUSES = List.of("PENDING_APPROVAL", "PROCESSING", "PAID", "FAILED");
    public static final String PAID_TYPE = "PAYOUT_PAID";
    public static final String FAILED_TYPE = "PAYOUT_FAILED";
    private static final String COLUMNS = "id,pharmacist_id,period,gross_vnd,commission_rate,commission_vnd,net_vnd,status,"
            + "attempts,next_attempt_at,failure_reason,gateway,gateway_ref,bank_snapshot,paid_at,created_at";

    private final SupabaseClients supabase;
    private final ConsultationRpc rpc;
    private final FcmClient fcm;
    private final PayoutGateway gateway;
    private final Inbox inbox;

    public PayoutService(SupabaseClients supabase, ConsultationRpc rpc, FcmClient fcm, PayoutGateway gateway, Inbox inbox) {
        this.supabase = supabase;
        this.rpc = rpc;
        this.fcm = fcm;
        this.gateway = gateway;
        this.inbox = inbox;
    }

    private record Outcome(boolean paid, boolean escalated, boolean unconfirmed) { }

    /** {@code POST /jobs/payouts/run}, pg_cron daily 02:00 UTC (09:00 VN). */
    public Map<String, Object> run() {
        JsonNode claims = rpc("claim_due_payouts", Map.of()).path("payouts");
        int paid = 0, failed = 0, escalated = 0, unconfirmed = 0;
        for (JsonNode claim : claims) {
            Outcome o = transfer(claim);
            if (o.paid()) paid++;
            else if (o.unconfirmed()) unconfirmed++;
            else {
                failed++;
                if (o.escalated()) escalated++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("claimed", claims.size());
        out.put("paid", paid);
        out.put("failed", failed);
        out.put("escalated", escalated);
        out.put("unconfirmed", unconfirmed);
        return out;
    }

    /**
     * Gateway, then complete or fail, then the push. Never throws: one bad payout must not stop the run.
     * Only a gateway exception is a failed transfer. If the money moved but {@code complete_payout} failed, the row
     * stays PROCESSING: 083's claim returns PROCESSING rows older than 15 minutes, so the next run transfers again
     * with the same payout id (the gateway's idempotency key) and completes it.
     */
    private Outcome transfer(JsonNode claim) {
        String id = claim.path("payoutId").asString("");
        JsonNode bank = claim.path("bank");
        PayoutGateway.Transfer t;
        try {
            t = gateway.transfer(new PayoutGateway.Request(id, claim.path("netVnd").asLong(),
                    bank.path("bankBin").asString(""), bank.path("accountNumber").asString(""),
                    bank.path("accountHolderName").asString("")));
        } catch (RuntimeException e) {
            if (!(e instanceof PayoutFailedException)) {
                // Outcome unknown (e.g. a timeout): the money may have moved, so do not fail the payout. The row stays
                // PROCESSING; the next run re-claims it after 15 minutes with the same payout id and the same
                // bank_snapshot (the idempotency key) and transfers or completes it.
                log.error("[payouts] transfer {} has an unknown outcome: {}", id, e.toString());
                return new Outcome(false, false, true);
            }
            log.warn("[payouts] {} failed: {}", id, e.toString());
            try {
                JsonNode f = rpc("fail_payout", ConsultationRpc.args("p_payout", id, "p_reason", String.valueOf(e.getMessage())));
                boolean escalated = f.path("escalated").asBoolean(false);
                push(f.path("token").asString(""), "Chưa chuyển được thu nhập",
                        escalated ? "Admin sẽ xử lý." : "Hệ thống sẽ thử lại vào ngày mai.", FAILED_TYPE, id);
                return new Outcome(false, escalated, false);
            } catch (RuntimeException f) {
                log.error("[payouts] fail_payout {}: {}", id, f.toString());
                return new Outcome(false, false, false);
            }
        }
        try {
            JsonNode done = rpc("complete_payout", ConsultationRpc.args("p_payout", id, "p_gateway_ref", t.reference()));
            if (done.path("changed").asBoolean(false)) {
                boolean simulated = t.reference().startsWith("SBPO-");
                String amount = vnd(done.path("netVnd").asLong());
                String month = monthLabel(done.path("period").asString(""));
                push(done.path("token").asString(""), simulated ? "Chi trả mô phỏng " + amount : "Đã chuyển " + amount,
                        simulated ? "Đã ghi nhận chi trả mô phỏng cho thu nhập tháng " + month + "."
                                : "Thu nhập tháng " + month + " đã về tài khoản "
                                        + masked(done.path("accountNumber").asString("")) + ".", PAID_TYPE, id);
            }
            return new Outcome(true, false, false);
        } catch (RuntimeException e) {
            log.error("[payouts] complete_payout {} after a successful transfer: {}", id, e.toString());
            return new Outcome(false, false, true);
        }
    }

    private JsonNode rpc(String function, Map<String, Object> args) {
        JsonNode out = rpc.call(function, args);
        return out == null ? tools.jackson.databind.node.MissingNode.getInstance() : out;
    }

    private void push(String token, String title, String body, String type, String payoutId) {
        if (token == null || token.isBlank()) {
            inbox.record(null, null, title, body, Map.of("type", type, "payoutId", payoutId));
            return;
        }
        try {
            fcm.send(new Notification(token, title, body, Map.of("type", type, "payoutId", payoutId), SubscriptionService.CHANNEL));
        } catch (RuntimeException e) {
            log.warn("[payouts/push] {}", e.getClass().getSimpleName());
        }
    }

    static String masked(String account) {
        return "•••• " + (account.length() <= 4 ? account : account.substring(account.length() - 4));
    }

    /** "2026-09-01" → "09/2026". */
    static String monthLabel(String period) {
        return period.length() >= 7 ? period.substring(5, 7) + "/" + period.substring(0, 4) : period;
    }

    // ---- admin -----------------------------------------------------------------------------------

    /** {@code GET /admin/payouts?period=YYYY-MM&status=PROCESSING|PAID|FAILED}; {@code needsAttention} = 3 failed attempts. */
    public Map<String, Object> list(String period, String status, int page, int size) {
        LocalDate m = period == null || period.isBlank() ? null : month(period);
        if (status != null && !status.isBlank() && !STATUSES.contains(status)) {
            throw HttpError.badRequest("status must be PROCESSING, PAID or FAILED");
        }
        Paging p = Paging.of(page, size);
        ResponseEntity<JsonNode> res = supabase.asAdmin().get()
                .uri(u -> {
                    u.path("/rest/v1/pharmacist_payouts").queryParam("select", COLUMNS)
                            .queryParam("order", "period.desc,net_vnd.desc")
                            .queryParam("limit", p.size()).queryParam("offset", p.offset());
                    if (m != null) u.queryParam("period", "eq." + m);
                    if (status != null && !status.isBlank()) u.queryParam("status", "eq." + status);
                    return u.build();
                })
                .header("Prefer", "count=exact")
                .retrieve().toEntity(JsonNode.class);
        JsonNode rows = res.getBody();
        Map<String, JsonNode> people = users(ids(rows, "pharmacist_id"));
        List<Map<String, Object>> content = new ArrayList<>();
        if (rows != null) for (JsonNode r : rows) content.add(view(r, people));
        return p.page(content, Paging.total(res));
    }

    /** {@code GET /admin/payouts/{id}}: the row plus the earnings it paid (309 AC8: they sum to gross). */
    public Map<String, Object> detail(String id) {
        if (!UUID_TEXT.matcher(id).matches()) throw HttpError.badRequest("invalid payout id");
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/pharmacist_payouts").queryParam("select", COLUMNS).queryParam("id", "eq." + id).build())
                .retrieve().body(JsonNode.class);
        if (rows == null || rows.size() != 1) throw new HttpError(HttpStatus.NOT_FOUND, "payout not found");
        JsonNode row = rows.get(0);
        Map<String, Object> out = view(row, users(ids(List.of(row), "pharmacist_id")));
        out.put("earnings", supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/pharmacist_earnings")
                        .queryParam("select", "id,kind,amount_vnd,earned_month,session_id,payment_id,reason,created_at")
                        .queryParam("payout_id", "eq." + id).queryParam("order", "created_at.asc").build())
                .retrieve().body(JsonNode.class));
        return out;
    }

    /** {@code POST /admin/payouts/{id}/retry}: synchronous transfer inside the admin request. */
    public Map<String, Object> retry(String adminId, String id) {
        JsonNode claim = rpc("admin_retry_payout", ConsultationRpc.args("p_admin", adminId,
                "p_payout", ConsultationRpc.uuid(id, "payout id")));
        transfer(claim);
        return detail(id);
    }

    /** {@code POST /admin/payouts/{id}/approve} (DFOI-379): a PENDING_APPROVAL statement is approved and transferred now. */
    public Map<String, Object> approve(String adminId, String id) {
        JsonNode claim = rpc("admin_approve_payout", ConsultationRpc.args("p_admin", adminId,
                "p_payout", ConsultationRpc.uuid(id, "payout id")));
        transfer(claim);
        return detail(id);
    }

    public JsonNode adjust(String adminId, String pharmacistId, Object amountVnd, Object reason) {
        if (!(amountVnd instanceof Integer || amountVnd instanceof Long)) throw HttpError.badRequest("amountVnd must be an integer");
        if (!(reason instanceof String)) throw HttpError.badRequest("reason must be a string");
        return rpc("admin_add_adjustment", ConsultationRpc.args("p_admin", adminId,
                "p_pharmacist", ConsultationRpc.uuid(pharmacistId, "pharmacist id"), "p_amount_vnd", amountVnd, "p_reason", reason));
    }

    /** DFOI-374 AC7: one owner's call quota ledger, newest first (migration 098). */
    public JsonNode callQuota(String adminId, String ownerId) {
        return rpc("admin_call_quota_ledger", ConsultationRpc.args("p_admin", adminId,
                "p_owner", ConsultationRpc.uuid(ownerId, "owner id")));
    }

    /** {@code GET /admin/finance/summary?month=YYYY-MM}. */
    public JsonNode summary(String adminId, String month) {
        return rpc("admin_finance_summary", ConsultationRpc.args("p_admin", adminId, "p_month", month(month).toString()));
    }

    private static Map<String, Object> view(JsonNode r, Map<String, JsonNode> people) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : COLUMNS.split(",")) out.put(k, r.get(k));
        out.put("pharmacist", people.get(r.path("pharmacist_id").asString("")));
        out.put("needsAttention", "FAILED".equals(r.path("status").asString("")) && r.path("attempts").asInt() >= 3);
        return out;
    }

    /** id → {id, full_name, email}; {@code service_role} — these are other users' rows. */
    Map<String, JsonNode> users(List<String> ids) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        if (ids.isEmpty()) return out;
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/users").queryParam("select", "id,full_name,email")
                        .queryParam("id", "in.(" + String.join(",", ids) + ")").build())
                .retrieve().body(JsonNode.class);
        if (rows != null) for (JsonNode u : rows) out.put(u.path("id").asString(""), u);
        return out;
    }

    static List<String> ids(Iterable<JsonNode> rows, String... fields) {
        List<String> out = new ArrayList<>();
        if (rows == null) return out;
        for (JsonNode r : rows) {
            for (String f : fields) {
                String v = r.path(f).asString("");
                if (UUID_TEXT.matcher(v).matches() && !out.contains(v)) out.add(v);
            }
        }
        return out;
    }

    private static LocalDate month(String period) {
        if (!MONTH.matcher(period).matches()) throw HttpError.badRequest("must be YYYY-MM");
        try {
            return LocalDate.parse(period + "-01");
        } catch (RuntimeException e) {
            throw HttpError.badRequest("must be YYYY-MM");
        }
    }

    /** Midnight in Vietnam as a UTC instant ("…T17:00:00Z"): a '+07:00' offset would arrive as a space. */
    static String vnMidnight(LocalDate day) {
        return day.atStartOfDay(VnpayGateway.VN).toInstant().toString();
    }

    static String vnd(long amount) {
        String s = Long.toString(amount);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (s.length() - i) % 3 == 0) b.append('.');
            b.append(s.charAt(i));
        }
        return b + "₫";
    }

    /** Server-side paging over PostgREST: {@code limit}/{@code offset} plus {@code Prefer: count=exact}. */
    record Paging(int page, int size) {
        static Paging of(int page, int size) {
            if (page < 0) throw HttpError.badRequest("page must be >= 0");
            if (size < 1 || size > 100) throw HttpError.badRequest("size must be 1..100");
            return new Paging(page, size);
        }

        int offset() {
            return page * size;
        }

        /** PostgREST's {@code Content-Range: 0-19/57} (or {@code * /0} when empty). */
        static long total(ResponseEntity<?> res) {
            String range = res.getHeaders().getFirst("Content-Range");
            if (range == null || !range.contains("/")) return -1;
            try {
                return Long.parseLong(range.substring(range.indexOf('/') + 1));
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        Map<String, Object> page(List<Map<String, Object>> content, long total) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("content", content);
            out.put("page", page);
            out.put("size", size);
            out.put("total", total);
            out.put("totalPages", total < 0 ? -1 : (total + size - 1) / size);
            return out;
        }
    }
}
