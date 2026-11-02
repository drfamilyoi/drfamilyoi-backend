package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

@Service
public class DashboardService {

    private static final Logger log = LoggerFactory.getLogger(DashboardService.class);
    public static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /** Giá trị thật của payments.status cho giao dịch thành công trong hệ thống (DFOI-51 / AdminPaymentService). */
    public static final String PAYMENT_STATUS_PAID = "PAID";

    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS =
            new ParameterizedTypeReference<>() {};

    private final SupabaseClients supabase;
    private volatile Clock clock;
    private volatile Executor executor;

    @Autowired
    public DashboardService(SupabaseClients supabase) {
        this(supabase, Clock.system(VN_ZONE), Executors.newVirtualThreadPerTaskExecutor());
    }

    public DashboardService(SupabaseClients supabase, Clock clock, Executor executor) {
        this.supabase = supabase;
        this.clock = clock != null ? clock : Clock.system(VN_ZONE);
        this.executor = executor != null ? executor : Executors.newVirtualThreadPerTaskExecutor();
    }

    public void setClock(Clock clock) {
        this.clock = clock != null ? clock : Clock.system(VN_ZONE);
    }

    public void setExecutor(Executor executor) {
        this.executor = executor != null ? executor : Executors.newVirtualThreadPerTaskExecutor();
    }

    // -------------------------------------------------------------------------
    // GET /admin/dashboard — Tổng hợp toàn bộ số liệu Dashboard tại Server
    // -------------------------------------------------------------------------

    public Map<String, Object> getDashboard() {
        LocalDate today = LocalDate.now(clock.withZone(VN_ZONE));
        LocalDate firstDayThisMonth = today.withDayOfMonth(1);
        LocalDate firstDayPrevMonth = firstDayThisMonth.minusMonths(1);

        // Mốc thời gian theo múi giờ Asia/Ho_Chi_Minh, đổi sang UTC ISO-8601 để truyền qua PostgREST an toàn
        String thisMonthStart = vnMidnight(firstDayThisMonth);
        String thisMonthEnd = vnMidnight(today.plusDays(1));
        String prevMonthStart = vnMidnight(firstDayPrevMonth);
        String prevMonthEnd = thisMonthStart; // So sánh với cả tháng trước [ngày 1 tháng trước, ngày 1 tháng này)

        // Chạy song song các truy vấn độc lập; mỗi khối tự cô lập lỗi để không làm hỏng toàn bộ response
        CompletableFuture<Map<String, Object>> patientsFuture = safeAsync("cards.patients",
                () -> fetchPatientsCard(thisMonthStart, thisMonthEnd));

        CompletableFuture<Map<String, Object>> pharmacistsFuture = safeAsync("cards.pharmacists",
                this::fetchPharmacistsCard);

        CompletableFuture<List<Map<String, Object>>> sessionsThisMonthFuture = safeAsync("sessions.thisMonth",
                () -> fetchSessionsInPeriod(thisMonthStart, thisMonthEnd));

        CompletableFuture<Long> sessionsPrevMonthFuture = safeAsync("sessions.prevMonth",
                () -> countRows("consultation_sessions", "id", Map.of(
                        "and", "(created_at.gte." + prevMonthStart + ",created_at.lt." + prevMonthEnd + ")"
                )));

        // Thẻ doanh thu, dailySeries.revenue và paymentMethods dùng CÙNG 1 truy vấn payments tháng này
        CompletableFuture<List<Map<String, Object>>> paidThisMonthFuture = safeAsync("payments.thisMonth",
                () -> fetchPaidPaymentsInPeriod(thisMonthStart, thisMonthEnd, true));

        CompletableFuture<List<Map<String, Object>>> paidPrevMonthFuture = safeAsync("payments.prevMonth",
                () -> fetchPaidPaymentsInPeriod(prevMonthStart, prevMonthEnd, false));

        CompletableFuture<List<Map<String, Object>>> needsAttentionFuture = safeAsync("needsAttention",
                () -> fetchNeedsAttention(today));

        CompletableFuture.allOf(
                patientsFuture, pharmacistsFuture,
                sessionsThisMonthFuture, sessionsPrevMonthFuture,
                paidThisMonthFuture, paidPrevMonthFuture,
                needsAttentionFuture
        ).join();

        List<Map<String, Object>> sessionsThisMonth = sessionsThisMonthFuture.join();
        Long sessionsPrevMonth = sessionsPrevMonthFuture.join();
        List<Map<String, Object>> paidThisMonth = paidThisMonthFuture.join();
        List<Map<String, Object>> paidPrevMonth = paidPrevMonthFuture.join();

        // 1. Xây dựng cards
        Map<String, Object> cards = new LinkedHashMap<>();
        cards.put("patients", patientsFuture.join());
        cards.put("pharmacists", pharmacistsFuture.join());
        cards.put("sessions", buildSessionsCard(sessionsThisMonth, sessionsPrevMonth));
        cards.put("revenue", buildRevenueCard(paidThisMonth, paidPrevMonth));

        // 2. Xây dựng dailySeries (từ ngày 1 đến hôm nay theo giờ VN, điền 0 cho ngày trống)
        List<Map<String, Object>> dailySeries = buildDailySeries(
                firstDayThisMonth, today, sessionsThisMonth, paidThisMonth);

        // 3. Xây dựng paymentMethods (số giao dịch PAID theo payment_method trong tháng)
        List<Map<String, Object>> paymentMethods = buildPaymentMethods(paidThisMonth);

        // 4. Xây dựng sessionsByWeekday (T2 đến CN trong tháng)
        List<Map<String, Object>> sessionsByWeekday = buildSessionsByWeekday(sessionsThisMonth);

        // 5. Danh sách việc cần xử lý (needsAttention)
        List<Map<String, Object>> needsAttention = needsAttentionFuture.join();

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("cards", cards);
        response.put("dailySeries", dailySeries);
        response.put("paymentMethods", paymentMethods);
        response.put("sessionsByWeekday", sessionsByWeekday);
        response.put("needsAttention", needsAttention);
        return response;
    }

    private <T> CompletableFuture<T> safeAsync(String blockName, Supplier<T> supplier) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return supplier.get();
            } catch (Exception e) {
                log.error("[dashboard/{}] Lỗi truy vấn khối dữ liệu: {}", blockName, e.getMessage());
                return null;
            }
        }, executor);
    }

    private Map<String, Object> fetchPatientsCard(String thisMonthStart, String thisMonthEnd) {
        long total = countRows("users", "id", Map.of(
                "role", "eq.PATIENT",
                "deleted_at", "is.null"
        ));
        long newThisMonth = countRows("users", "id", Map.of(
                "role", "eq.PATIENT",
                "deleted_at", "is.null",
                "and", "(created_at.gte." + thisMonthStart + ",created_at.lt." + thisMonthEnd + ")"
        ));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("newThisMonth", newThisMonth);
        return out;
    }

    private Map<String, Object> fetchPharmacistsCard() {
        long active = countRows("pharmacist_profiles", "user_id", Map.of(
                "suspended", "eq.false"
        ));
        long onDuty = countRows("pharmacist_profiles", "user_id", Map.of(
                "suspended", "eq.false",
                "on_duty", "eq.true"
        ));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", active);
        out.put("onDuty", onDuty);
        return out;
    }

    private List<Map<String, Object>> fetchSessionsInPeriod(String fromInclusive, String toExclusive) {
        List<Map<String, Object>> rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/consultation_sessions")
                        .queryParam("select", "created_at")
                        .queryParam("and", "(created_at.gte." + fromInclusive + ",created_at.lt." + toExclusive + ")")
                        .build())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(ROWS);
        return rows != null ? rows : Collections.emptyList();
    }

    private List<Map<String, Object>> fetchPaidPaymentsInPeriod(String fromInclusive, String toExclusive, boolean includeMethod) {
        String selectCols = includeMethod ? "amount,paid_at,payment_method,gateway" : "amount,paid_at";
        List<Map<String, Object>> rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/payments")
                        .queryParam("select", selectCols)
                        .queryParam("status", "eq." + PAYMENT_STATUS_PAID)
                        .queryParam("and", "(paid_at.gte." + fromInclusive + ",paid_at.lt." + toExclusive + ")")
                        .build())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(ROWS);
        return rows != null ? rows : Collections.emptyList();
    }

    private Map<String, Object> buildSessionsCard(List<Map<String, Object>> sessionsThisMonth, Long sessionsPrevMonth) {
        if (sessionsThisMonth == null) return null;
        long current = sessionsThisMonth.size();
        Long prev = sessionsPrevMonth;
        Double growth = prev != null ? calcGrowthPct(current, prev) : null;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", current);
        out.put("previousMonth", prev);
        out.put("growthPercent", growth);
        return out;
    }

    private Map<String, Object> buildRevenueCard(List<Map<String, Object>> paidThisMonth, List<Map<String, Object>> paidPrevMonth) {
        if (paidThisMonth == null) return null;
        BigDecimal current = sumAmounts(paidThisMonth);
        BigDecimal prev = paidPrevMonth != null ? sumAmounts(paidPrevMonth) : null;
        Double growth = prev != null ? calcGrowthPct(current, prev) : null;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", current);
        out.put("previousMonth", prev);
        out.put("growthPercent", growth);
        return out;
    }

    private List<Map<String, Object>> buildDailySeries(
            LocalDate startDay,
            LocalDate endDay,
            List<Map<String, Object>> sessionsThisMonth,
            List<Map<String, Object>> paidThisMonth) {
        if (sessionsThisMonth == null || paidThisMonth == null) {
            return null;
        }

        Map<LocalDate, Long> sessionCounts = new HashMap<>();
        for (Map<String, Object> row : sessionsThisMonth) {
            LocalDate date = toVnLocalDate(row.get("created_at"));
            if (date != null && !date.isBefore(startDay) && !date.isAfter(endDay)) {
                sessionCounts.merge(date, 1L, Long::sum);
            }
        }

        Map<LocalDate, BigDecimal> revenueSums = new HashMap<>();
        for (Map<String, Object> row : paidThisMonth) {
            LocalDate date = toVnLocalDate(row.get("paid_at"));
            BigDecimal amt = toBigDecimal(row.get("amount"));
            if (date != null && !date.isBefore(startDay) && !date.isAfter(endDay)) {
                revenueSums.merge(date, amt, BigDecimal::add);
            }
        }

        List<Map<String, Object>> series = new ArrayList<>();
        for (LocalDate d = startDay; !d.isAfter(endDay); d = d.plusDays(1)) {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", d.toString());
            point.put("sessions", sessionCounts.getOrDefault(d, 0L));
            point.put("revenue", revenueSums.getOrDefault(d, BigDecimal.ZERO));
            series.add(point);
        }
        return series;
    }

    private List<Map<String, Object>> buildPaymentMethods(List<Map<String, Object>> paidThisMonth) {
        if (paidThisMonth == null) return null;

        Map<String, Long> counts = new LinkedHashMap<>();
        Map<String, BigDecimal> amounts = new LinkedHashMap<>();

        for (Map<String, Object> row : paidThisMonth) {
            String method = extractPaymentMethod(row);
            counts.merge(method, 1L, Long::sum);
            amounts.merge(method, toBigDecimal(row.get("amount")), BigDecimal::add);
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, Long> entry : counts.entrySet()) {
            String method = entry.getKey();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("method", method);
            item.put("count", entry.getValue());
            item.put("amount", amounts.getOrDefault(method, BigDecimal.ZERO));
            result.add(item);
        }
        result.sort(Comparator.<Map<String, Object>, Long>comparing(m -> (Long) m.get("count")).reversed()
                .thenComparing(m -> (String) m.get("method")));
        return result;
    }

    private List<Map<String, Object>> buildSessionsByWeekday(List<Map<String, Object>> sessionsThisMonth) {
        if (sessionsThisMonth == null) return null;

        EnumMap<DayOfWeek, Long> counts = new EnumMap<>(DayOfWeek.class);
        for (DayOfWeek dow : DayOfWeek.values()) {
            counts.put(dow, 0L);
        }

        for (Map<String, Object> row : sessionsThisMonth) {
            LocalDate date = toVnLocalDate(row.get("created_at"));
            if (date != null) {
                counts.merge(date.getDayOfWeek(), 1L, Long::sum);
            }
        }

        String[] labels = {"T2", "T3", "T4", "T5", "T6", "T7", "CN"};
        DayOfWeek[] order = {
                DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY
        };

        List<Map<String, Object>> out = new ArrayList<>(7);
        for (int i = 0; i < order.length; i++) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("weekday", labels[i]);
            item.put("sessions", counts.getOrDefault(order[i], 0L));
            out.add(item);
        }
        return out;
    }

    private List<Map<String, Object>> fetchNeedsAttention(LocalDate todayVn) {
        List<Map<String, Object>> groups = new ArrayList<>(5);

        // 1. pharmacist_applications trạng thái PENDING
        groups.add(fetchAttentionGroup(
                "PHARMACIST_APPLICATIONS",
                "pharmacist_applications",
                "id,licence_number,workplace,created_at",
                Map.of("status", "eq.PENDING"),
                "created_at.desc",
                row -> {
                    String id = str(row.get("id"));
                    String licence = str(row.get("licence_number"));
                    String label = licence != null ? "Hồ sơ CCHN: " + licence : "Đơn đăng ký dược sĩ";
                    return attentionItem(id, label, str(row.get("created_at")));
                }
        ));

        // DFOI-341: đề nghị đổi giá đang chờ
        groups.add(fetchAttentionGroup(
                "FEE_CHANGE_REQUESTS",
                "pharmacist_fee_change_requests",
                "id,current_fee_vnd,requested_fee_vnd,created_at",
                Map.of("status", "eq.PENDING"),
                "created_at.desc",
                row -> attentionItem(str(row.get("id")),
                        "Đề nghị đổi giá: " + str(row.get("current_fee_vnd")) + " → " + str(row.get("requested_fee_vnd")) + " ₫",
                        str(row.get("created_at")))
        ));

        // 2. withdraw_requests trạng thái PENDING
        groups.add(fetchAttentionGroup(
                "WITHDRAW_REQUESTS",
                "withdraw_requests",
                "id,amount,bank_name,created_at",
                Map.of("status", "eq.PENDING"),
                "created_at.desc",
                row -> {
                    String id = str(row.get("id"));
                    BigDecimal amount = toBigDecimal(row.get("amount"));
                    String bank = str(row.get("bank_name"));
                    String label = "Yêu cầu rút " + amount.toPlainString() + " VND"
                            + (bank != null ? " (" + bank + ")" : "");
                    return attentionItem(id, label, str(row.get("created_at")));
                }
        ));

        // 3. reports trạng thái PENDING
        groups.add(fetchAttentionGroup(
                "REPORTS",
                "reports",
                "id,reference,topic,reason,created_at",
                Map.of("status", "eq.PENDING"),
                "created_at.desc",
                row -> {
                    String id = str(row.get("id"));
                    String ref = str(row.get("reference"));
                    String topic = str(row.get("topic"));
                    String reason = str(row.get("reason"));
                    String label;
                    if (ref != null && topic != null) {
                        label = ref + " - " + topic;
                    } else if (ref != null) {
                        label = ref;
                    } else if (topic != null) {
                        label = "Khiếu nại: " + topic;
                    } else if (reason != null) {
                        label = reason.length() > 40 ? reason.substring(0, 40) + "..." : reason;
                    } else {
                        label = "Khiếu nại chờ xử lý";
                    }
                    return attentionItem(id, label, str(row.get("created_at")));
                }
        ));

        // 4. Dược sĩ có pharmacist_profiles.licence_expires_on < hôm nay (giờ VN), chưa suspended
        groups.add(fetchAttentionGroup(
                "EXPIRED_LICENCES",
                "pharmacist_profiles",
                "user_id,licence_number,licence_expires_on,created_at",
                Map.of(
                        "suspended", "eq.false",
                        "licence_expires_on", "lt." + todayVn
                ),
                "created_at.desc",
                row -> {
                    String id = str(row.get("user_id"));
                    String licence = str(row.get("licence_number"));
                    String expiresOn = str(row.get("licence_expires_on"));
                    String label = (licence != null ? "CCHN " + licence : "Dược sĩ")
                            + (expiresOn != null ? " (hết hạn " + expiresOn + ")" : " (hết hạn CCHN)");
                    return attentionItem(id, label, str(row.get("created_at")));
                }
        ));

        return groups;
    }

    private Map<String, Object> fetchAttentionGroup(
            String type,
            String table,
            String select,
            Map<String, String> filters,
            String order,
            java.util.function.Function<Map<String, Object>, Map<String, Object>> mapper) {
        ResponseEntity<List<Map<String, Object>>> resp = supabase.asAdmin().get()
                .uri(u -> {
                    u.path("/rest/v1/" + table)
                            .queryParam("select", select);
                    filters.forEach(u::queryParam);
                    u.queryParam("order", order)
                            .queryParam("limit", "5");
                    return u.build();
                })
                .accept(MediaType.APPLICATION_JSON)
                .header("Prefer", "count=exact")
                .retrieve()
                .toEntity(ROWS);

        List<Map<String, Object>> rows = resp.getBody() != null ? resp.getBody() : Collections.emptyList();
        String contentRange = resp.getHeaders().getFirst("Content-Range");
        long total = contentRange != null ? parseCount(contentRange) : rows.size();

        List<Map<String, Object>> items = new ArrayList<>(Math.min(rows.size(), 5));
        for (int i = 0; i < Math.min(rows.size(), 5); i++) {
            items.add(mapper.apply(rows.get(i)));
        }

        Map<String, Object> group = new LinkedHashMap<>();
        group.put("type", type);
        group.put("count", total);
        group.put("items", items);
        return group;
    }

    private static Map<String, Object> attentionItem(String id, String label, String createdAt) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id);
        item.put("label", label);
        item.put("createdAt", createdAt);
        return item;
    }

    private long countRows(String table, String pkColumn, Map<String, String> filters) {
        var resp = supabase.asAdmin().head()
                .uri(u -> {
                    u.path("/rest/v1/" + table)
                            .queryParam("select", pkColumn);
                    filters.forEach(u::queryParam);
                    return u.build();
                })
                .header("Prefer", "count=exact")
                .retrieve()
                .toBodilessEntity();
        return parseCount(resp.getHeaders().getFirst("Content-Range"));
    }

    public static long parseCount(String contentRange) {
        if (contentRange == null || contentRange.isEmpty()) return 0;
        int slash = contentRange.trim().lastIndexOf('/');
        if (slash < 0) return 0;
        String sub = contentRange.substring(slash + 1).trim();
        if (sub.equals("*") || sub.isBlank()) return 0;
        try {
            return Long.parseLong(sub);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static String vnMidnight(LocalDate day) {
        return day.atStartOfDay(VN_ZONE).toInstant().toString();
    }

    static LocalDate toVnLocalDate(Object rawTimestamp) {
        if (rawTimestamp == null) return null;
        String s = rawTimestamp.toString().trim();
        if (s.isEmpty()) return null;
        try {
            return OffsetDateTime.parse(s).atZoneSameInstant(VN_ZONE).toLocalDate();
        } catch (Exception e1) {
            try {
                return Instant.parse(s).atZone(VN_ZONE).toLocalDate();
            } catch (Exception e2) {
                if (s.length() >= 10) {
                    try {
                        return LocalDate.parse(s.substring(0, 10));
                    } catch (Exception ignored) {
                    }
                }
                return null;
            }
        }
    }

    private static String extractPaymentMethod(Map<String, Object> row) {
        String method = str(row.get("payment_method"));
        if (method != null) return method.toUpperCase();
        String gateway = str(row.get("gateway"));
        if (gateway != null) return gateway.toUpperCase();
        return "UNKNOWN";
    }

    private static String str(Object o) {
        if (o == null) return null;
        String s = o.toString().trim();
        return s.isEmpty() ? null : s;
    }

    private static BigDecimal toBigDecimal(Object v) {
        if (v instanceof BigDecimal bd) return bd;
        if (v instanceof Long l) return BigDecimal.valueOf(l);
        if (v instanceof Integer i) return BigDecimal.valueOf(i);
        if (v instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        if (v instanceof String s && !s.isBlank()) {
            try {
                return new BigDecimal(s.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return BigDecimal.ZERO;
    }

    private static BigDecimal sumAmounts(List<Map<String, Object>> rows) {
        BigDecimal sum = BigDecimal.ZERO;
        if (rows != null) {
            for (Map<String, Object> r : rows) {
                sum = sum.add(toBigDecimal(r.get("amount")));
            }
        }
        return sum;
    }

    /**
     * Tính % tăng trưởng so với kỳ trước cho GET /admin/dashboard:
     * Nếu kỳ trước <= 0 thì trả null (không chia cho 0).
     */
    static Double calcGrowthPct(long current, long previous) {
        if (previous <= 0) return null;
        return round1((double) (current - previous) / previous * 100.0);
    }

    static Double calcGrowthPct(BigDecimal current, BigDecimal previous) {
        if (previous == null || previous.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        BigDecimal curr = current != null ? current : BigDecimal.ZERO;
        return round1(
                curr.subtract(previous)
                        .divide(previous, 6, RoundingMode.HALF_UP)
                        .multiply(BigDecimal.valueOf(100))
                        .doubleValue()
        );
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
