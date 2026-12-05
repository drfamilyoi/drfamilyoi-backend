package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriBuilder;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

@Service
public class DashboardService {

    private static final Logger log = LoggerFactory.getLogger(DashboardService.class);
    public static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /** Giá trị thật của payments.status cho giao dịch thành công trong hệ thống (DFOI-51 / AdminPaymentService). */
    public static final String PAYMENT_STATUS_PAID = "PAID";
    public static final String PAYMENT_STATUS_SETTLED = "SETTLED";
    public static final String SESSION_STATUS_COMPLETED = "COMPLETED";

    public static final String RPC_DASHBOARD_SESSIONS = "/rest/v1/rpc/get_dashboard_sessions";
    public static final String RPC_DASHBOARD_REVENUE = "/rest/v1/rpc/get_dashboard_revenue";

    private static final Set<String> SESSION_GRANULARITIES = Set.of("day", "week", "month", "year");
    private static final Set<String> REVENUE_GRANULARITIES = Set.of("month", "year");

    private static final Set<String> OPERATIONS_SESSIONS = Set.of("day", "week", "month", "year", "all");
    private static final Set<String> OPERATIONS_REVENUE = Set.of("month", "year", "all");
    private static final Set<String> CONSULTATION_SUMMARY_PERIODS = Set.of("month", "all");
    private static final int COMPLETED_SESSION_PAGE_SIZE = 500;
    private static final String RECEIPT_FILTER = "(and(purpose.eq.CONSULTATION,status.eq." + PAYMENT_STATUS_SETTLED
            + "),and(package.not.is.null,status.eq." + PAYMENT_STATUS_PAID
            + "),and(purpose.eq.SUBSCRIPTION,status.eq." + PAYMENT_STATUS_PAID + "))";

    private static final Pattern DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern MONTH_PATTERN = Pattern.compile("^\\d{4}-\\d{2}$");
    private static final Pattern YEAR_PATTERN = Pattern.compile("^\\d{4}$");

    private static final DateTimeFormatter LABEL_DAY = DateTimeFormatter.ofPattern("dd/MM");
    private static final DateTimeFormatter LABEL_MONTH = DateTimeFormatter.ofPattern("MM/yyyy");
    private static final DateTimeFormatter LABEL_YEAR = DateTimeFormatter.ofPattern("yyyy");

    private static final Duration CACHE_TTL = Duration.ofMinutes(5);

    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS =
            new ParameterizedTypeReference<>() {};

    /** Khóa cache Caffeine theo (metric, granularity, anchor). */
    public record CacheKey(String metric, String granularity, String anchor) {}

    private final SupabaseClients supabase;
    private volatile Clock clock;
    private volatile Executor executor;
    private volatile Cache<CacheKey, Map<String, Object>> statsCache;

    @Autowired
    public DashboardService(SupabaseClients supabase) {
        this(supabase, Clock.system(VN_ZONE), Executors.newVirtualThreadPerTaskExecutor());
    }

    public DashboardService(SupabaseClients supabase, Clock clock, Executor executor) {
        this.supabase = supabase;
        this.clock = clock != null ? clock : Clock.system(VN_ZONE);
        this.executor = executor != null ? executor : Executors.newVirtualThreadPerTaskExecutor();
        this.statsCache = buildCache();
    }

    public void setClock(Clock clock) {
        this.clock = clock != null ? clock : Clock.system(VN_ZONE);
        this.statsCache = buildCache();
    }

    public void setExecutor(Executor executor) {
        this.executor = executor != null ? executor : Executors.newVirtualThreadPerTaskExecutor();
    }

    public void invalidateCache() {
        this.statsCache.invalidateAll();
    }

    private Cache<CacheKey, Map<String, Object>> buildCache() {
        Ticker ticker = () -> TimeUnit.MILLISECONDS.toNanos(this.clock.millis());
        return Caffeine.newBuilder()
                .expireAfterWrite(CACHE_TTL)
                .maximumSize(500)
                .ticker(ticker)
                .build();
    }

    // -------------------------------------------------------------------------
    // GET /admin/dashboard/sessions & GET /admin/dashboard/revenue
    // -------------------------------------------------------------------------

    /**
     * GET /admin/dashboard/sessions?granularity=day|week|month|year&anchor=YYYY-MM-DD
     * Cửa sổ kết thúc ở kỳ chứa anchor: day=30 ngày, week=12 tuần (Thứ Hai - Chủ Nhật),
     * month=12 tháng, year=5 năm.
     */
    public Map<String, Object> getSessionsStats(String granularity, String anchor) {
        String gran = validateGranularity(granularity, SESSION_GRANULARITIES);
        LocalDate today = LocalDate.now(clock.withZone(VN_ZONE));
        WindowSpec window = computeWindow(gran, parseSessionsAnchor(gran, anchor, today), today);
        return getOrComputeStats("sessions", RPC_DASHBOARD_SESSIONS, gran, window, this::normalizeSessionsResponse);
    }

    /**
     * GET /admin/dashboard/revenue?granularity=month|year&anchor=YYYY-MM|YYYY
     * Cửa sổ: month=12 tháng, year=5 năm.
     */
    public Map<String, Object> getRevenueStats(String granularity, String anchor) {
        String gran = validateGranularity(granularity, REVENUE_GRANULARITIES);
        LocalDate today = LocalDate.now(clock.withZone(VN_ZONE));
        WindowSpec window = computeWindow(gran, parseRevenueAnchor(gran, anchor, today), today);
        return getOrComputeStats("revenue", RPC_DASHBOARD_REVENUE, gran, window, this::normalizeRevenueResponse);
    }

    public Map<String, Object> getOperationsSnapshot() {
        Instant asOf = clock.instant();
        LocalDate today = asOf.atZone(VN_ZONE).toLocalDate();
        LocalDate monthStart = today.withDayOfMonth(1);
        var patients = safeAsync("operations/patients", () -> fetchPatientsCard(vnMidnight(monthStart), asOf.toString(), true));
        var pharmacists = safeAsync("operations/pharmacists", () -> fetchPharmacistsCard(true));

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("asOf", asOf.toString());
        snapshot.put("timeZone", VN_ZONE.getId());
        snapshot.put("registrationFrom", monthStart.toString());
        snapshot.put("registrationTo", today.toString());
        snapshot.put("patients", patients.join());
        snapshot.put("pharmacists", pharmacists.join());
        return snapshot;
    }

    public Map<String, Object> getOperationsSeries(boolean revenue, String granularity, String anchor) {
        String gran = validateGranularity(granularity, revenue ? OPERATIONS_REVENUE : OPERATIONS_SESSIONS);
        OperationsRange range = operationsRange(revenue, gran, anchor);
        WindowSpec window = range.window();
        String bucketGranularity = range.bucketGranularity();
        JsonNode receipts = revenue ? operationsReceipts(range) : null;
        Map<LocalDate, Long> completed = revenue ? Map.of() : operationsCompletedBuckets(range);
        List<Map<String, Object>> buckets = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        List<LocalDate> starts = window.bucketStarts();
        for (int index = 0; index < starts.size(); index++) {
            LocalDate bucketStart = starts.get(index);
            LocalDate start = index == 0 ? window.from() : bucketStart;
            LocalDate end = index + 1 < starts.size() ? starts.get(index + 1).minusDays(1) : range.through();
            BigDecimal value;
            if (receipts != null) {
                JsonNode amount = receipts.path("buckets").path(bucketStart.toString());
                value = amount.isNumber() ? amount.decimalValue() : BigDecimal.ZERO;
            } else {
                value = BigDecimal.valueOf(completed.getOrDefault(bucketStart, 0L));
            }
            total = total.add(value);
            String label = "year".equals(gran) ? "Tháng " + bucketStart.getMonthValue()
                    : formatOperationsLabel(bucketGranularity, bucketStart, end);
            buckets.add(Map.of("from", start.toString(), "to", end.toString(),
                    "label", label, revenue ? "amount" : "completed", value));
        }

        Map<String, Object> response = range.metadata();
        response.put("buckets", buckets);
        response.put("total", total);
        if (receipts != null) response.put("gateways", receipts.path("gateways"));
        return response;
    }

    private JsonNode operationsReceipts(OperationsRange range) {
        try {
            JsonNode result = supabase.asAdmin().post().uri("/rest/v1/rpc/get_operations_receipts")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("p_granularity", range.bucketGranularity(),
                            "p_from", vnMidnight(range.window().from()), "p_until", range.until()))
                    .retrieve().body(JsonNode.class);
            if (result == null || !result.path("buckets").isObject() || !result.path("gateways").isArray()) {
                throw new IllegalStateException("Invalid receipts response");
            }
            return result;
        } catch (RuntimeException e) {
            log.warn("[dashboard/operations/receipts] {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể tải thống kê trong kỳ đã chọn");
        }
    }

    private Map<LocalDate, Long> operationsCompletedBuckets(OperationsRange range) {
        Map<LocalDate, Long> buckets = new HashMap<>();
        readCompletedConsultations(range, false, session -> {
            LocalDate day = toVnLocalDate(session.path("created_at").asText(""));
            if (day == null) throw new IllegalStateException("Invalid consultation date");
            LocalDate start = switch (range.bucketGranularity()) {
                case "week" -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                case "month" -> day.withDayOfMonth(1);
                case "year" -> day.withDayOfYear(1);
                default -> day;
            };
            buckets.merge(start, 1L, Long::sum);
        });
        return buckets;
    }

    public Map<String, Object> getOperationsConsultationTypes(String granularity, String anchor) {
        String gran = validateGranularity(granularity, CONSULTATION_SUMMARY_PERIODS);
        OperationsRange range = operationsRange(false, gran, anchor);
        Map<String, Long> types = new LinkedHashMap<>();
        for (String mode : List.of("FREE", "PLAN", "PAID", "PAYOUT_DEMO", "DEMO", "LEGACY_CALL", "UNKNOWN")) types.put(mode, 0L);
        readCompletedConsultations(range, true, session -> types.merge(operationsConsultationType(session), 1L, Long::sum));
        Map<String, Object> response = range.metadata();
        response.put("types", types);
        response.put("total", types.values().stream().mapToLong(Long::longValue).sum());
        return response;
    }

    private void readCompletedConsultations(OperationsRange range, boolean includeType, Consumer<JsonNode> consume) {
        String select = includeType ? "id,consultation_mode,free,call_source,topic,payments!payments_session_id_fkey(id),"
                + "quota:call_quota_ledger!call_quota_ledger_session_id_fkey(source),"
                + "booking:consultation_bookings!consultation_bookings_session_id_fkey(consultation_mode),"
                + "calls:call_records!call_records_session_id_fkey(id)"
                : "id,created_at";
        String from = vnMidnight(range.window().from());
        try {
            String after = null;
            while (true) {
                String cursor = after;
                JsonNode rows = supabase.asAdmin().get().uri(uri -> {
                    uri.path("/rest/v1/consultation_sessions").queryParam("select", select)
                            .queryParam("and", "(created_at.gte." + from + ",created_at.lt." + range.until() + ")")
                            .queryParam("order", "id.asc").queryParam("limit", COMPLETED_SESSION_PAGE_SIZE);
                    filterCompletedConsultations(uri);
                    if (cursor != null) uri.queryParam("id", "gt." + cursor);
                    if (includeType) {
                        uri.queryParam("payments.purpose", "eq.CONSULTATION")
                                .queryParam("payments.status", "in.(PAID,SETTLED,REFUND_PENDING,REFUNDED)")
                                .queryParam("quota.entry_type", "eq.DEDUCT")
                                .queryParam("calls.connected_at", "not.is.null")
                                .queryParam("calls.limit", 1);
                    }
                    return uri.build();
                }).retrieve().body(JsonNode.class);
                if (rows == null || !rows.isArray()) throw new IllegalStateException("Invalid consultation response");
                rows.forEach(consume);
                if (rows.size() < COMPLETED_SESSION_PAGE_SIZE) break;
                after = rows.get(rows.size() - 1).path("id").asText("");
                if (after.isBlank() || after.equals(cursor)) throw new IllegalStateException("Invalid consultation page cursor");
            }
        } catch (RuntimeException e) {
            log.warn("[dashboard/operations/consultations] {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể tải thống kê tư vấn trong kỳ đã chọn");
        }
    }

    private static void filterCompletedConsultations(UriBuilder uri) {
        uri.queryParam("status", "eq." + SESSION_STATUS_COMPLETED)
                .queryParam("order_id", "is.null").queryParam("prescription_purchase_id", "is.null");
    }

    private static String operationsConsultationType(JsonNode session) {
        String mode = session.path("consultation_mode").asText("");
        if (Set.of("FREE", "PLAN", "PAID").contains(mode)) return mode;

        // Infer only from this session's records. A historical trial is a free consultation.
        JsonNode payments = session.path("payments");
        if (payments.isArray() && !payments.isEmpty()) return "PAID";
        String bookingMode = session.path("booking").path("consultation_mode").asText("");
        if ("FREE".equals(bookingMode) || "PLAN".equals(bookingMode)) return bookingMode;
        String callSource = session.path("call_source").asText("");
        if ("GROUP_QUOTA".equals(callSource)) return "PLAN";
        boolean usedTrial = "TRIAL".equals(callSource);
        for (JsonNode entry : session.path("quota")) {
            String source = entry.path("source").asText("");
            if ("GROUP".equals(source)) return "PLAN";
            if ("TRIAL".equals(source)) usedTrial = true;
        }
        if (usedTrial || session.path("free").asBoolean(false)) return "FREE";

        // The payout demo script and manually named demo sessions use these exact topics.
        String topic = session.path("topic").asText("").strip();
        if ("SEED-PAYOUT".equals(topic)) return "PAYOUT_DEMO";
        if ("demo".equalsIgnoreCase(topic)) return "DEMO";
        JsonNode calls = session.path("calls");
        return calls.isArray() && !calls.isEmpty() ? "LEGACY_CALL" : "UNKNOWN";
    }

    private record OperationsRange(WindowSpec window, String bucketGranularity,
                                   LocalDate through, Instant asOf, boolean partial) {
        String until() {
            return partial ? asOf.toString() : vnMidnight(through.plusDays(1));
        }

        Map<String, Object> metadata() {
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("from", window.from().toString());
            response.put("to", through.toString());
            response.put("plannedTo", window.to().toString());
            response.put("asOf", asOf.toString());
            response.put("partial", partial);
            response.put("timeZone", VN_ZONE.getId());
            return response;
        }
    }

    private OperationsRange operationsRange(boolean revenue, String gran, String anchor) {
        Instant asOf = clock.instant();
        LocalDate today = asOf.atZone(VN_ZONE).toLocalDate();
        if ("all".equals(gran)) {
            LocalDate first = firstOperationsDay(revenue, asOf, today);
            List<LocalDate> starts = first.withDayOfYear(1)
                    .datesUntil(today.withDayOfYear(1).plusYears(1), Period.ofYears(1)).toList();
            return new OperationsRange(new WindowSpec(today, first, today, starts), "year", today, asOf, true);
        }

        LocalDate requested = revenue ? parseRevenueAnchor(gran, anchor, today) : parseSessionsAnchor(gran, anchor, today);
        WindowSpec window = switch (gran) {
            case "month" -> computeSelectedMonth(requested, today);
            case "year" -> computeSelectedYear(requested, today);
            default -> computeWindow(gran, requested, today);
        };
        String bucketGranularity = switch (gran) {
            case "month" -> "day";
            case "year" -> "month";
            default -> gran;
        };
        boolean partial = !window.to().isBefore(today);
        return new OperationsRange(window, bucketGranularity, partial ? today : window.to(), asOf, partial);
    }

    private LocalDate firstOperationsDay(boolean revenue, Instant asOf, LocalDate today) {
        String dateColumn = revenue ? "paid_at" : "created_at";
        String table = revenue ? "payments" : "consultation_sessions";
        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get().uri(uri -> {
                uri.path("/rest/v1/" + table).queryParam("select", dateColumn)
                        .queryParam(dateColumn, "lt." + asOf)
                        .queryParam("order", dateColumn + ".asc").queryParam("limit", 1);
                if (revenue) uri.queryParam("or", RECEIPT_FILTER);
                else filterCompletedConsultations(uri);
                return uri.build();
            }).accept(MediaType.APPLICATION_JSON).retrieve().body(ROWS);
            if (rows == null || rows.isEmpty()) return today;
            LocalDate first = toVnLocalDate(rows.getFirst().get(dateColumn));
            if (first == null) throw new IllegalStateException("Invalid first statistics date");
            return first;
        } catch (RuntimeException e) {
            log.warn("[dashboard/operations/all] Could not determine first statistics date for {}", table, e);
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể tải toàn bộ kỳ thống kê");
        }
    }

    private static WindowSpec computeSelectedYear(LocalDate requested, LocalDate today) {
        int year = Math.min(requested.getYear(), today.getYear());
        LocalDate start = LocalDate.of(year, 1, 1);
        LocalDate end = start.plusYears(1).minusDays(1);
        LocalDate lastMonth = year == today.getYear() ? today.withDayOfMonth(1) : end.withDayOfMonth(1);
        return new WindowSpec(start, start, end, start.datesUntil(lastMonth.plusMonths(1), Period.ofMonths(1)).toList());
    }

    private static WindowSpec computeSelectedMonth(LocalDate requested, LocalDate today) {
        YearMonth currentMonth = YearMonth.from(today);
        YearMonth month = requested.isAfter(today) ? currentMonth : YearMonth.from(requested);
        LocalDate start = month.atDay(1);
        LocalDate end = month.atEndOfMonth();
        LocalDate lastBucket = month.equals(currentMonth) ? today : end;
        return new WindowSpec(start, start, end, start.datesUntil(lastBucket.plusDays(1)).toList());
    }

    private static String formatOperationsLabel(String gran, LocalDate start, LocalDate end) {
        return "week".equals(gran) ? start.format(LABEL_DAY) + " – " + end.format(LABEL_DAY)
                : formatBucketLabel(gran, start);
    }

    @FunctionalInterface
    private interface StatsNormalizer {
        Map<String, Object> normalize(String granularity, WindowSpec window, JsonNode rpcResult);
    }

    private Map<String, Object> getOrComputeStats(
            String metric,
            String rpcUri,
            String granularity,
            WindowSpec window,
            StatsNormalizer normalizer) {
        CacheKey cacheKey = new CacheKey(metric, granularity, window.effectiveAnchor().toString());
        return statsCache.get(cacheKey, k -> {
            log.debug("[dashboard/{}] Querying RPC granularity={} anchor={}", metric, granularity, window.effectiveAnchor());
            JsonNode rpcResult = callDashboardRpc(rpcUri, metric, granularity, window.effectiveAnchor());
            return normalizer.normalize(granularity, window, rpcResult);
        });
    }

    private record WindowSpec(LocalDate effectiveAnchor, LocalDate from, LocalDate to, List<LocalDate> bucketStarts) {}

    private static String validateGranularity(String granularity, Set<String> allowed) {
        if (granularity == null || granularity.isBlank()) {
            throw HttpError.badRequest("granularity is required and must be one of " + allowed);
        }
        String normalized = granularity.trim().toLowerCase();
        if (!allowed.contains(normalized)) {
            throw HttpError.badRequest("granularity must be one of " + allowed);
        }
        return normalized;
    }

    private static LocalDate parseSessionsAnchor(String granularity, String anchor, LocalDate today) {
        if (anchor == null || anchor.isBlank()) {
            return today;
        }
        String trimmed = anchor.trim();
        try {
            if (DATE_PATTERN.matcher(trimmed).matches()) {
                return LocalDate.parse(trimmed);
            }
            if ("month".equals(granularity) && MONTH_PATTERN.matcher(trimmed).matches()) {
                return YearMonth.parse(trimmed).atDay(1);
            }
            if ("year".equals(granularity) && YEAR_PATTERN.matcher(trimmed).matches()) {
                int y = Integer.parseInt(trimmed);
                if (y < 1900 || y > 9999) throw HttpError.badRequest("invalid anchor year");
                return Year.of(y).atDay(1);
            }
        } catch (DateTimeParseException | NumberFormatException e) {
            throw HttpError.badRequest("invalid anchor date");
        }
        throw HttpError.badRequest("anchor must be YYYY-MM-DD");
    }

    private static LocalDate parseRevenueAnchor(String granularity, String anchor, LocalDate today) {
        if (anchor == null || anchor.isBlank()) {
            return today;
        }
        String trimmed = anchor.trim();
        try {
            if ("month".equals(granularity)) {
                if (MONTH_PATTERN.matcher(trimmed).matches()) {
                    return YearMonth.parse(trimmed).atDay(1);
                }
                if (DATE_PATTERN.matcher(trimmed).matches()) {
                    return LocalDate.parse(trimmed).withDayOfMonth(1);
                }
                throw HttpError.badRequest("anchor for month must be YYYY-MM");
            }
            if ("year".equals(granularity)) {
                if (YEAR_PATTERN.matcher(trimmed).matches()) {
                    int y = Integer.parseInt(trimmed);
                    if (y < 1900 || y > 9999) throw HttpError.badRequest("invalid anchor year");
                    return Year.of(y).atDay(1);
                }
                if (MONTH_PATTERN.matcher(trimmed).matches()) {
                    return YearMonth.parse(trimmed).atDay(1).withDayOfYear(1);
                }
                if (DATE_PATTERN.matcher(trimmed).matches()) {
                    return LocalDate.parse(trimmed).withDayOfYear(1);
                }
                throw HttpError.badRequest("anchor for year must be YYYY");
            }
        } catch (DateTimeParseException | NumberFormatException e) {
            throw HttpError.badRequest("invalid anchor");
        }
        throw HttpError.badRequest("invalid anchor");
    }

    /**
     * Tính cửa sổ và danh sách mốc bắt đầu của từng bucket theo giờ VN.
     * Nếu anchor ở tương lai so với kỳ hiện tại thì tự lùi về kỳ hiện tại.
     */
    static WindowSpec computeWindow(String granularity, LocalDate rawAnchor, LocalDate today) {
        LocalDate clampedDate = rawAnchor.isAfter(today) ? today : rawAnchor;
        List<LocalDate> starts = new ArrayList<>();
        LocalDate from;
        LocalDate to;
        LocalDate effectiveAnchor;

        switch (granularity) {
            case "day" -> {
                effectiveAnchor = clampedDate;
                from = effectiveAnchor.minusDays(29);
                to = effectiveAnchor;
                for (int i = 0; i < 30; i++) {
                    starts.add(from.plusDays(i));
                }
            }
            case "week" -> {
                LocalDate currentMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                LocalDate anchorMonday = clampedDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                if (anchorMonday.isAfter(currentMonday)) {
                    anchorMonday = currentMonday;
                }
                effectiveAnchor = anchorMonday;
                from = anchorMonday.minusWeeks(11);
                to = anchorMonday.plusDays(6);
                for (int i = 0; i < 12; i++) {
                    starts.add(from.plusWeeks(i));
                }
            }
            case "month" -> {
                LocalDate currentMonth = today.withDayOfMonth(1);
                LocalDate anchorMonth = clampedDate.withDayOfMonth(1);
                if (anchorMonth.isAfter(currentMonth)) {
                    anchorMonth = currentMonth;
                }
                effectiveAnchor = anchorMonth;
                from = anchorMonth.minusMonths(11);
                to = YearMonth.from(anchorMonth).atEndOfMonth();
                for (int i = 0; i < 12; i++) {
                    starts.add(from.plusMonths(i));
                }
            }
            case "year" -> {
                LocalDate currentYear = today.withDayOfYear(1);
                LocalDate anchorYear = clampedDate.withDayOfYear(1);
                if (anchorYear.isAfter(currentYear)) {
                    anchorYear = currentYear;
                }
                effectiveAnchor = anchorYear;
                from = anchorYear.minusYears(4);
                to = LocalDate.of(anchorYear.getYear(), 12, 31);
                for (int i = 0; i < 5; i++) {
                    starts.add(from.plusYears(i));
                }
            }
            default -> throw HttpError.badRequest("invalid granularity");
        }
        return new WindowSpec(effectiveAnchor, from, to, List.copyOf(starts));
    }

    static String formatBucketLabel(String granularity, LocalDate bucketStart) {
        return switch (granularity) {
            case "day" -> bucketStart.format(LABEL_DAY);
            case "week" -> bucketStart.format(LABEL_DAY) + " - " + bucketStart.plusDays(6).format(LABEL_DAY);
            case "month" -> bucketStart.format(LABEL_MONTH);
            case "year" -> bucketStart.format(LABEL_YEAR);
            default -> bucketStart.toString();
        };
    }

    private JsonNode callDashboardRpc(String rpcUri, String metric, String granularity, LocalDate effectiveAnchor) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("p_granularity", granularity);
        args.put("p_anchor", effectiveAnchor.toString());
        try {
            return supabase.asAdmin().post()
                    .uri(rpcUri)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(args)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (PostgrestException e) {
            log.error("[dashboard/{}] PostgREST error for granularity={} anchor={}: status={} code={}",
                    metric, granularity, effectiveAnchor, e.getStatus(), e.getCode());
            if ("P0001".equals(e.getCode()) && String.valueOf(e.getMessage()).startsWith("invalid:")) {
                throw HttpError.badRequest(String.valueOf(e.getMessage()).substring("invalid:".length()).strip());
            }
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể truy vấn thống kê " + metric);
        } catch (RuntimeException e) {
            log.error("[dashboard/{}] Unexpected error for granularity={} anchor={}: {}",
                    metric, granularity, effectiveAnchor, e.getClass().getSimpleName());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể truy vấn thống kê " + metric);
        }
    }

    private Map<String, Object> normalizeSessionsResponse(String granularity, WindowSpec window, JsonNode rpcResult) {
        Map<String, JsonNode> byStart = indexBucketsByStart(rpcResult);
        List<Map<String, Object>> buckets = new ArrayList<>(window.bucketStarts().size());
        long computedCompletedTotal = 0L;

        for (LocalDate start : window.bucketStarts()) {
            String startKey = start.toString();
            JsonNode b = byStart.get(startKey);
            long completed = b != null ? b.path("completed").asLong(0L) : 0L;
            long cancelled = b != null ? b.path("cancelled").asLong(0L) : 0L;
            long expired = b != null ? b.path("expired").asLong(0L) : 0L;
            long active = b != null ? b.path("active").asLong(0L) : 0L;
            long total = b != null && b.hasNonNull("total")
                    ? b.path("total").asLong(0L)
                    : (completed + cancelled + expired + active);
            String label = b != null && b.hasNonNull("label") && !b.path("label").asString("").isBlank()
                    ? b.path("label").asString()
                    : formatBucketLabel(granularity, start);

            computedCompletedTotal += completed;

            Map<String, Object> bucket = new LinkedHashMap<>();
            bucket.put("start", startKey);
            bucket.put("label", label);
            bucket.put("completed", completed);
            bucket.put("cancelled", cancelled);
            bucket.put("expired", expired);
            bucket.put("active", active);
            bucket.put("total", total);
            buckets.add(Collections.unmodifiableMap(bucket));
        }

        long total = rpcResult != null && rpcResult.hasNonNull("total")
                ? rpcResult.path("total").asLong(computedCompletedTotal)
                : computedCompletedTotal;
        long previousTotal = rpcResult != null && rpcResult.hasNonNull("previousTotal")
                ? rpcResult.path("previousTotal").asLong(0L)
                : 0L;
        Double growthPercent = calcGrowthPct(total, previousTotal);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("granularity", granularity);
        out.put("from", window.from().toString());
        out.put("to", window.to().toString());
        out.put("buckets", Collections.unmodifiableList(buckets));
        out.put("total", total);
        out.put("previousTotal", previousTotal);
        out.put("growthPercent", growthPercent);
        return Collections.unmodifiableMap(out);
    }

    private Map<String, Object> normalizeRevenueResponse(String granularity, WindowSpec window, JsonNode rpcResult) {
        Map<String, JsonNode> byStart = indexBucketsByStart(rpcResult);
        BigDecimal commissionRateFromDb = rpcResult != null && rpcResult.hasNonNull("commissionRate")
                ? toBigDecimal(rpcResult.get("commissionRate"))
                : BigDecimal.ZERO;

        List<Map<String, Object>> buckets = new ArrayList<>(window.bucketStarts().size());
        BigDecimal computedTotal = BigDecimal.ZERO;

        for (LocalDate start : window.bucketStarts()) {
            String startKey = start.toString();
            JsonNode b = byStart.get(startKey);
            BigDecimal subscription = b != null && b.hasNonNull("subscription")
                    ? toBigDecimal(b.get("subscription"))
                    : BigDecimal.ZERO;
            BigDecimal consultationGross = b != null && b.hasNonNull("consultationGross")
                    ? toBigDecimal(b.get("consultationGross"))
                    : BigDecimal.ZERO;
            BigDecimal consultationCommission = b != null && b.hasNonNull("consultationCommission")
                    ? toBigDecimal(b.get("consultationCommission"))
                    : consultationGross.multiply(commissionRateFromDb).setScale(0, RoundingMode.HALF_UP);
            BigDecimal total = b != null && b.hasNonNull("total")
                    ? toBigDecimal(b.get("total"))
                    : subscription.add(consultationGross);
            BigDecimal platform = b != null && b.hasNonNull("platform")
                    ? toBigDecimal(b.get("platform"))
                    : subscription.add(consultationCommission);
            String label = b != null && b.hasNonNull("label") && !b.path("label").asString("").isBlank()
                    ? b.path("label").asString()
                    : formatBucketLabel(granularity, start);

            computedTotal = computedTotal.add(total);

            Map<String, Object> bucket = new LinkedHashMap<>();
            bucket.put("start", startKey);
            bucket.put("label", label);
            bucket.put("subscription", toJsonNumber(subscription));
            bucket.put("consultationGross", toJsonNumber(consultationGross));
            bucket.put("consultationCommission", toJsonNumber(consultationCommission));
            bucket.put("total", toJsonNumber(total));
            bucket.put("platform", toJsonNumber(platform));
            buckets.add(Collections.unmodifiableMap(bucket));
        }

        BigDecimal total = rpcResult != null && rpcResult.hasNonNull("total")
                ? toBigDecimal(rpcResult.get("total"))
                : computedTotal;
        BigDecimal previousTotal = rpcResult != null && rpcResult.hasNonNull("previousTotal")
                ? toBigDecimal(rpcResult.get("previousTotal"))
                : BigDecimal.ZERO;
        Double growthPercent = calcGrowthPct(total, previousTotal);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("granularity", granularity);
        out.put("from", window.from().toString());
        out.put("to", window.to().toString());
        out.put("buckets", Collections.unmodifiableList(buckets));
        out.put("total", toJsonNumber(total));
        out.put("previousTotal", toJsonNumber(previousTotal));
        out.put("growthPercent", growthPercent);
        return Collections.unmodifiableMap(out);
    }

    private static Map<String, JsonNode> indexBucketsByStart(JsonNode rpcResult) {
        Map<String, JsonNode> byStart = new HashMap<>();
        if (rpcResult == null) return byStart;
        JsonNode bucketsNode = rpcResult.isArray() ? rpcResult : rpcResult.path("buckets");
        if (bucketsNode != null && bucketsNode.isArray()) {
            for (JsonNode b : bucketsNode) {
                String s = b.path("start").asString("");
                if (s.length() >= 10) {
                    byStart.put(s.substring(0, 10), b);
                }
            }
        }
        return byStart;
    }

    private static Number toJsonNumber(BigDecimal bd) {
        if (bd == null) return 0L;
        BigDecimal stripped = bd.stripTrailingZeros();
        if (stripped.scale() <= 0) {
            return stripped.longValue();
        }
        return stripped;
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
                () -> fetchPatientsCard(thisMonthStart, thisMonthEnd, false));

        CompletableFuture<Map<String, Object>> pharmacistsFuture = safeAsync("cards.pharmacists",
                () -> fetchPharmacistsCard(false));

        CompletableFuture<List<Map<String, Object>>> sessionsThisMonthFuture = safeAsync("sessions.thisMonth",
                () -> fetchSessionsInPeriod(thisMonthStart, thisMonthEnd));

        CompletableFuture<Long> sessionsPrevMonthFuture = safeAsync("sessions.prevMonth",
                () -> countRows("consultation_sessions", "id", Map.of(
                        "status", "eq." + SESSION_STATUS_COMPLETED,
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

        // 3. Xây dựng paymentMethods (số giao dịch hợp lệ theo payment_method trong tháng)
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

    private Map<String, Object> fetchPatientsCard(String thisMonthStart, String thisMonthEnd, boolean exact) {
        long total = countRows("users", "id", Map.of(
                "role", "eq.PATIENT",
                "deleted_at", "is.null"
        ), exact);
        long newThisMonth = countRows("users", "id", Map.of(
                "role", "eq.PATIENT",
                "deleted_at", "is.null",
                "and", "(created_at.gte." + thisMonthStart + ",created_at.lt." + thisMonthEnd + ")"
        ), exact);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("newThisMonth", newThisMonth);
        return out;
    }

    private Map<String, Object> fetchPharmacistsCard(boolean exact) {
        long active = countRows("pharmacist_profiles", "user_id", Map.of(
                "suspended", "eq.false"
        ), exact);
        long onDuty = countRows("pharmacist_profiles", "user_id", Map.of(
                "suspended", "eq.false",
                "on_duty", "eq.true"
        ), exact);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", active);
        out.put("onDuty", onDuty);
        return out;
    }

    private List<Map<String, Object>> fetchSessionsInPeriod(String fromInclusive, String toExclusive) {
        List<Map<String, Object>> rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/consultation_sessions")
                        .queryParam("select", "created_at")
                        .queryParam("status", "eq." + SESSION_STATUS_COMPLETED)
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
                        .queryParam("or", RECEIPT_FILTER)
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

        // DFOI-288/383: không còn ví hay rút tiền từ 09/10/2026 (lương tháng tự chuyển, 083), nên bỏ nhóm WITHDRAW_REQUESTS.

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

        // 4. Chứng chỉ KHÔNG phải CCHN (CME, ...) đã quá hạn: pharmacist_credentials.expires_on < hôm nay (giờ VN).
        // CCHN không có ngày hết hạn nên không bao giờ nằm trong nhóm này; không còn đọc
        // pharmacist_profiles.licence_expires_on. Giữ type EXPIRED_LICENCES và vị trí để frontend không đổi.
        groups.add(fetchAttentionGroup(
                "EXPIRED_LICENCES",
                "pharmacist_credentials",
                "id,user_id,kind,title,expires_on,created_at",
                Map.of(
                        "kind", "neq.CCHN",
                        "expires_on", "lt." + todayVn
                ),
                "expires_on.desc",
                row -> {
                    String id = str(row.get("user_id"));
                    String kind = str(row.get("kind"));
                    String title = str(row.get("title"));
                    String expiresOn = str(row.get("expires_on"));
                    String name = title != null ? title : (kind != null ? kind : "Chứng chỉ");
                    String label = name + (expiresOn != null ? " (hết hạn " + expiresOn + ")" : " (đã hết hạn)");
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
        return countRows(table, pkColumn, filters, false);
    }

    private long countRows(String table, String pkColumn, Map<String, String> filters, boolean exact) {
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
        String range = resp.getHeaders().getFirst("Content-Range");
        return exact ? requireExactCount(range) : parseCount(range);
    }

    static long requireExactCount(String range) {
        if (range == null || !range.matches(".*/[0-9]+")) {
            throw new IllegalStateException("Missing exact PostgREST count");
        }
        return parseCount(range);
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
        if (v instanceof JsonNode jn) {
            if (jn.isNull() || jn.isMissingNode()) return BigDecimal.ZERO;
            if (jn.isNumber()) return jn.decimalValue();
            String text = jn.asString("").trim();
            if (!text.isEmpty()) {
                try {
                    return new BigDecimal(text);
                } catch (NumberFormatException ignored) {
                }
            }
            return BigDecimal.ZERO;
        }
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
