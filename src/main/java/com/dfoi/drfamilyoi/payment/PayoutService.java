package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
 * DFOI-17 monthly pharmacist payouts. The money is decided in migration 062:
 * {@code compute_monthly_payouts} (idempotent, closed months only),
 * {@code record_payout_paid} (admin-only, snapshots the verified bank account, then the row is
 * locked), and {@code pharmacist_payout_status} (OVERDUE derived from the due date). This class
 * schedules, lists and notifies; it never computes an amount.
 */
@Service
public class PayoutService {

    private static final Logger log = LoggerFactory.getLogger(PayoutService.class);
    static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern MONTH = Pattern.compile("\\d{4}-\\d{2}");
    private static final List<String> STATUSES = List.of("PENDING", "OVERDUE", "PAID");
    public static final String TYPE = "PAYOUT_PAID";
    public static final String OVERDUE_TYPE = "PAYOUTS_OVERDUE";
    private static final String COLUMNS =
            "id,pharmacist_id,period,payable_calls,rate_vnd,amount_vnd,due_date,status,display_status,paid_at,recorded_by,bank_snapshot,created_at";

    private final SupabaseClients supabase;
    private final FcmClient fcm;

    public PayoutService(SupabaseClients supabase, FcmClient fcm) {
        this.supabase = supabase;
        this.fcm = fcm;
    }

    // ---- jobs ------------------------------------------------------------------------------------

    /** {@code POST /jobs/payouts/compute?period=YYYY-MM}; no period = the month that just ended (VN time). */
    public Map<String, Object> compute(String period) {
        LocalDate month = period == null || period.isBlank() ? null : month(period);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("p_period", month == null ? null : month.toString());
        try {
            JsonNode n = rpc("compute_monthly_payouts", args);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("period", month == null ? "previous" : month.toString());
            out.put("created", n == null ? 0 : n.asInt());
            return out;
        } catch (PostgrestException e) {
            if (String.valueOf(e.getMessage()).contains("not closed yet")) throw HttpError.badRequest("period not closed yet");
            throw e;
        }
    }

    /** {@code POST /jobs/payouts/overdue}, daily: one push to every admin while anything is overdue (UC-90). */
    public Map<String, Object> remindOverdue() {
        JsonNode overdue = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/pharmacist_payout_status").queryParam("select", "amount_vnd")
                        .queryParam("display_status", "eq.OVERDUE").build())
                .retrieve().body(JsonNode.class);
        int count = overdue == null ? 0 : overdue.size();
        long total = 0;
        if (overdue != null) for (JsonNode r : overdue) total += r.path("amount_vnd").asLong();
        int notified = 0;
        if (count > 0) {
            JsonNode admins = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users").queryParam("select", "fcm_token")
                            .queryParam("role", "eq.ADMIN").queryParam("fcm_token", "not.is.null").build())
                    .retrieve().body(JsonNode.class);
            String body = "Tổng " + vnd(total) + ". Mở trang Chi trả dược sĩ để chuyển khoản và ghi nhận.";
            if (admins != null) {
                for (JsonNode a : admins) {
                    String token = a.path("fcm_token").asString("");
                    if (!token.isBlank() && sendQuietly(new Notification(token, count + " khoản chi trả dược sĩ quá hạn", body,
                            Map.of("type", OVERDUE_TYPE), SubscriptionService.CHANNEL))) {
                        notified++;
                    }
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("overdue", count);
        out.put("totalVnd", total);
        out.put("notified", notified);
        return out;
    }

    // ---- admin -----------------------------------------------------------------------------------

    /** {@code GET /admin/payouts}: newest period first, server-side paging. */
    public Map<String, Object> list(String period, String status, int page, int size) {
        LocalDate month = period == null || period.isBlank() ? null : month(period);
        if (status != null && !status.isBlank() && !STATUSES.contains(status)) {
            throw HttpError.badRequest("status must be PENDING, OVERDUE or PAID");
        }
        Paging p = Paging.of(page, size);
        ResponseEntity<JsonNode> res = supabase.asAdmin().get()
                .uri(u -> {
                    u.path("/rest/v1/pharmacist_payout_status").queryParam("select", COLUMNS)
                            .queryParam("order", "period.desc,amount_vnd.desc")
                            .queryParam("limit", p.size()).queryParam("offset", p.offset());
                    if (month != null) u.queryParam("period", "eq." + month);
                    if (status != null && !status.isBlank()) u.queryParam("display_status", "eq." + status);
                    return u.build();
                })
                .header("Prefer", "count=exact")
                .retrieve().toEntity(JsonNode.class);
        JsonNode rows = res.getBody();
        Map<String, JsonNode> people = users(ids(rows, "pharmacist_id", "recorded_by"));
        List<Map<String, Object>> content = new ArrayList<>();
        if (rows != null) for (JsonNode r : rows) content.add(view(r, people));
        return p.page(content, Paging.total(res));
    }

    /** {@code GET /admin/payouts/{id}}: the row, the verified bank account to pay into, and the paying calls. */
    public Map<String, Object> detail(String id) {
        JsonNode row = payout(id);
        Map<String, JsonNode> people = users(ids(List.of(row), "pharmacist_id", "recorded_by"));
        Map<String, Object> out = view(row, people);
        String pharmacist = row.path("pharmacist_id").asString("");

        // The account to transfer into: the latest VERIFIED one. A pending change is not used (UC-84).
        JsonNode bank = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/payout_accounts")
                        .queryParam("select", "id,bank_name,bank_bin,account_number,account_holder_name,verified_at")
                        .queryParam("user_id", "eq." + pharmacist).queryParam("status", "eq.VERIFIED")
                        .queryParam("order", "verified_at.desc.nullslast").queryParam("limit", 1).build())
                .retrieve().body(JsonNode.class);
        out.put("verifiedBank", bank != null && bank.size() == 1 ? bank.get(0) : null);

        LocalDate month = LocalDate.parse(row.path("period").asString());
        String from = vnMidnight(month), to = vnMidnight(month.plusMonths(1));
        JsonNode calls = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/payable_calls")
                        .queryParam("select", "session_id,call_id,type,connected_seconds,connected_at,ended_at")
                        .queryParam("pharmacist_id", "eq." + pharmacist)
                        .queryParam("and", "(ended_at.gte." + from + ",ended_at.lt." + to + ")")
                        .queryParam("order", "ended_at.asc").build())
                .retrieve().body(JsonNode.class);
        out.put("calls", calls);
        return out;
    }

    /**
     * {@code POST /admin/payouts/{id}/paid}: the admin has transferred the money by hand. One-time and
     * audited by 062 (recorded_by, paid_at, bank snapshot; the row is locked afterwards).
     */
    public Map<String, Object> recordPaid(String id, String adminId) {
        if (!UUID_TEXT.matcher(id).matches()) throw HttpError.badRequest("invalid payout id");
        JsonNode row;
        try {
            JsonNode rows = rpc("record_payout_paid", Map.of("p_payout", id, "p_admin", adminId));
            row = rows != null && rows.isArray() ? rows.get(0) : rows;
        } catch (PostgrestException e) {
            String m = String.valueOf(e.getMessage());
            if (m.contains("not an admin")) throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
            if (m.contains("payout not found")) throw new HttpError(HttpStatus.NOT_FOUND, "payout not found");
            if (m.contains("already paid")) throw new HttpError(HttpStatus.CONFLICT, "payout already paid");
            if (m.contains("no verified bank account")) {
                throw new HttpError(HttpStatus.UNPROCESSABLE_ENTITY, "pharmacist has no verified bank account");
            }
            throw e;
        }
        notifyPaid(row);
        return detail(id);
    }

    private void notifyPaid(JsonNode row) {
        try {
            Map<String, JsonNode> people = users(List.of(row.path("pharmacist_id").asString("")));
            JsonNode p = people.get(row.path("pharmacist_id").asString(""));
            String token = p == null ? "" : p.path("fcm_token").asString("");
            if (token.isBlank()) return;
            LocalDate month = LocalDate.parse(row.path("period").asString());
            fcm.send(new Notification(token, "Đã thanh toán kỳ tháng " + String.format("%02d/%d", month.getMonthValue(), month.getYear()),
                    vnd(row.path("amount_vnd").asLong()) + " đã được chuyển vào tài khoản đã xác minh của bạn.",
                    Map.of("type", TYPE, "payoutId", row.path("id").asString("")), SubscriptionService.CHANNEL));
        } catch (RuntimeException e) {
            // Recorded either way; the pharmacist sees it on p30.
            log.warn("[payouts/notify] {}", e.getMessage());
        }
    }

    private boolean sendQuietly(Notification n) {
        try {
            return fcm.send(n);
        } catch (RuntimeException e) {
            log.warn("[payouts/overdue] {}", e.getMessage());
            return false;
        }
    }

    private JsonNode payout(String id) {
        if (!UUID_TEXT.matcher(id).matches()) throw HttpError.badRequest("invalid payout id");
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/pharmacist_payout_status").queryParam("select", COLUMNS)
                        .queryParam("id", "eq." + id).build())
                .retrieve().body(JsonNode.class);
        if (rows == null || rows.size() != 1) throw new HttpError(HttpStatus.NOT_FOUND, "payout not found");
        return rows.get(0);
    }

    private static Map<String, Object> view(JsonNode r, Map<String, JsonNode> people) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : COLUMNS.split(",")) out.put(k, r.get(k));
        out.put("pharmacist", people.get(r.path("pharmacist_id").asString("")));
        JsonNode recorder = people.get(r.path("recorded_by").asString(""));
        out.put("recordedByName", recorder == null ? null : recorder.path("full_name").asString(null));
        return out;
    }

    /** id → {id, full_name, email, fcm_token}; {@code service_role} — these are other users' rows. */
    Map<String, JsonNode> users(List<String> ids) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        if (ids.isEmpty()) return out;
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/users").queryParam("select", "id,full_name,email,fcm_token")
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
        if (!MONTH.matcher(period).matches()) throw HttpError.badRequest("period must be YYYY-MM");
        try {
            return LocalDate.parse(period + "-01");
        } catch (RuntimeException e) {
            throw HttpError.badRequest("period must be YYYY-MM");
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

    private JsonNode rpc(String function, Map<String, Object> args) {
        return supabase.asAdmin().post().uri("/rest/v1/rpc/" + function)
                .contentType(MediaType.APPLICATION_JSON).body(args)
                .retrieve().body(JsonNode.class);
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
