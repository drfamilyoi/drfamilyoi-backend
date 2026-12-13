package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.common.LicenceRules;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Repeat-complaint flag per pharmacist with dismiss.
 */
@Service
public class PharmacistFlagService {

    private static final Logger log = LoggerFactory.getLogger(PharmacistFlagService.class);

    public static final ZoneId VN_ZONE = LicenceRules.VN_ZONE;
    public static final int DEFAULT_THRESHOLD = 3;
    public static final int DEFAULT_WINDOW_DAYS = 30;

    public static final String STATUS_NONE = "NONE";
    public static final String STATUS_FLAGGED = "FLAGGED";
    public static final String STATUS_DISMISSED = "DISMISSED";

    public static final String EVENT_RAISED = "RAISED";
    public static final String EVENT_DISMISSED = "DISMISSED";
    public static final String NOTIFICATION_TYPE = "PHARMACIST_REPEAT_COMPLAINT_FLAG";

    private static final Set<String> VALID_FLAG_FILTERS = Set.of(STATUS_NONE, STATUS_FLAGGED, STATUS_DISMISSED, "ALL");
    private static final Set<String> NON_CONDUCT_TOPICS = Set.of("TECHNICAL", "PAYMENT");
    private static final Set<String> UPHELD_FINDINGS = Set.of("INAPPROPRIATE", "UNSAFE");

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$",
            Pattern.CASE_INSENSITIVE);
    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS =
            new ParameterizedTypeReference<>() {};

    private final SupabaseClients supabase;
    private final Inbox inbox;
    private Clock clock;

    @Autowired
    public PharmacistFlagService(SupabaseClients supabase, @Autowired(required = false) Inbox inbox) {
        this(supabase, inbox, Clock.system(VN_ZONE));
    }

    public PharmacistFlagService(SupabaseClients supabase, Inbox inbox, Clock clock) {
        this.supabase = supabase;
        this.inbox = inbox;
        this.clock = clock != null ? clock : Clock.system(VN_ZONE);
    }

    public void setClock(Clock clock) {
        this.clock = clock != null ? clock : Clock.system(VN_ZONE);
    }

    public record FlagSettings(int threshold, int windowDays) {}

    public record UpheldReportItem(
            String id,
            String reference,
            String topic,
            String decisionAt,
            LocalDate decisionDateVn,
            Instant decisionInstant,
            String decisionType,
            String finding,
            boolean refunded
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("reference", reference);
            m.put("topic", topic);
            m.put("decisionAt", decisionAt);
            m.put("decisionDate", decisionDateVn != null ? decisionDateVn.toString() : null);
            m.put("decisionType", decisionType);
            m.put("finding", finding);
            m.put("refunded", refunded);
            return m;
        }
    }

    public record PharmacistFlagSummary(int upheldCount30d, String flagStatus) {}

    /**
     * Reads configurable threshold and window days from {@code platform_settings}.
     * Falls back to 3 / 30 if columns or row are absent.
     */
    public FlagSettings getSettings() {
        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/platform_settings")
                            .queryParam("select", "repeat_complaint_threshold,repeat_complaint_window_days")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (rows != null && !rows.isEmpty()) {
                Map<String, Object> row = rows.get(0);
                int threshold = parsePositiveInt(row.get("repeat_complaint_threshold"), DEFAULT_THRESHOLD);
                int windowDays = parsePositiveInt(row.get("repeat_complaint_window_days"), DEFAULT_WINDOW_DAYS);
                return new FlagSettings(threshold, windowDays);
            }
        } catch (Exception e) {
            log.debug("[pharmacist-flag/settings] Dùng cấu hình mặc định (3/30): {}", e.getMessage());
        }
        return new FlagSettings(DEFAULT_THRESHOLD, DEFAULT_WINDOW_DAYS);
    }

    /**
     * Batch computes {@code upheldCount30d} and {@code flagStatus} for a list of pharmacists.
     */
    public Map<String, PharmacistFlagSummary> getSummariesForPharmacists(Set<String> pharmacistIds) {
        if (pharmacistIds == null || pharmacistIds.isEmpty()) {
            return Collections.emptyMap();
        }
        FlagSettings settings = getSettings();
        Map<String, List<UpheldReportItem>> upheldByPh = fetchUpheldReportsInWindow(pharmacistIds, settings.windowDays());
        Map<String, Map<String, Object>> latestEventByPh = fetchLatestFlagEvents(pharmacistIds);

        Map<String, PharmacistFlagSummary> result = new HashMap<>();
        for (String pid : pharmacistIds) {
            int count = upheldByPh.getOrDefault(pid, Collections.emptyList()).size();
            Map<String, Object> latestEvent = latestEventByPh.get(pid);
            String status = toFlagStatus(latestEvent != null ? text(latestEvent.get("type")) : null);
            result.put(pid, new PharmacistFlagSummary(count, status));
        }
        return result;
    }

    /**
     * Returns the set of pharmacist IDs (among {@code pharmacistIds}) whose current {@code flagStatus} is {@code FLAGGED}.
     */
    public Set<String> getFlaggedPharmacistIds(Set<String> pharmacistIds) {
        if (pharmacistIds == null || pharmacistIds.isEmpty()) {
            return Collections.emptySet();
        }
        Map<String, Map<String, Object>> latestEventByPh = fetchLatestFlagEvents(pharmacistIds);
        Set<String> flagged = new HashSet<>();
        for (String pid : pharmacistIds) {
            Map<String, Object> latest = latestEventByPh.get(pid);
            if (latest != null && STATUS_FLAGGED.equals(toFlagStatus(text(latest.get("type"))))) {
                flagged.add(pid);
            }
        }
        return flagged;
    }

    /**
     * Validates the optional {@code flagStatus} filter parameter for {@code GET /admin/pharmacists}.
     */
    public static String normalizeFlagStatusFilter(String flagStatus) {
        if (flagStatus == null || flagStatus.isBlank()) {
            return null;
        }
        String upper = flagStatus.trim().toUpperCase(Locale.ROOT);
        if (!VALID_FLAG_FILTERS.contains(upper)) {
            throw HttpError.badRequest("flagStatus must be one of NONE, FLAGGED, DISMISSED");
        }
        return "ALL".equals(upper) ? null : upper;
    }

    /**
     * GET /admin/pharmacists/{id}/flag
     */
    public Map<String, Object> getFlagDetail(String pharmacistId) {
        validateUuid(pharmacistId, "pharmacist id must be a uuid");
        ensurePharmacistExists(pharmacistId);

        FlagSettings settings = getSettings();
        List<UpheldReportItem> upheld = fetchUpheldReportsInWindow(Set.of(pharmacistId), settings.windowDays())
                .getOrDefault(pharmacistId, Collections.emptyList());

        List<Map<String, Object>> events = fetchFlagEventHistory(pharmacistId);
        String latestType = events.isEmpty() ? null : text(events.get(0).get("type"));
        String flagStatus = toFlagStatus(latestType);

        List<Map<String, Object>> upheldMaps = upheld.stream().map(UpheldReportItem::toMap).toList();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pharmacistId", pharmacistId);
        out.put("threshold", settings.threshold());
        out.put("windowDays", settings.windowDays());
        out.put("upheldCount30d", upheld.size());
        out.put("flagStatus", flagStatus);
        out.put("upheldReports", upheldMaps);
        out.put("events", events);
        return out;
    }

    /**
     * POST /admin/pharmacists/{id}/flag/dismiss
     */
    public Map<String, Object> dismissFlag(String adminId, String pharmacistId, String rawReason) {
        validateUuid(pharmacistId, "pharmacist id must be a uuid");
        String reason = rawReason == null ? "" : rawReason.trim();
        if (reason.length() < 10 || reason.length() > 500) {
            throw HttpError.badRequest("reason must be between 10 and 500 characters");
        }

        ensurePharmacistExists(pharmacistId);

        Map<String, Object> latestEvent = fetchLatestFlagEvents(Set.of(pharmacistId)).get(pharmacistId);
        String currentStatus = toFlagStatus(latestEvent != null ? text(latestEvent.get("type")) : null);
        if (!STATUS_FLAGGED.equals(currentStatus)) {
            throw new HttpError(HttpStatus.CONFLICT, "Pharmacist is not currently flagged");
        }

        FlagSettings settings = getSettings();
        int upheldCount30d = fetchUpheldReportsInWindow(Set.of(pharmacistId), settings.windowDays())
                .getOrDefault(pharmacistId, Collections.emptyList())
                .size();

        String nowIso = Instant.now(clock).toString();
        Map<String, Object> insertBody = new LinkedHashMap<>();
        insertBody.put("pharmacist_id", pharmacistId);
        insertBody.put("type", EVENT_DISMISSED);
        insertBody.put("reason", reason);
        insertBody.put("actor_id", adminId);

        try {
            supabase.asAdmin().post()
                    .uri("/rest/v1/pharmacist_flag_events")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(insertBody)
                    .retrieve()
                    .toBodilessEntity();
        } catch (PostgrestException | RestClientResponseException e) {
            log.error("[pharmacist-flag/dismiss] Lỗi lưu sự kiện DISMISSED cho dược sĩ {}: {}", pharmacistId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể bỏ qua cờ cảnh báo");
        }

        // Activity Log (DFOI-321) — ghi nhận cùng thao tác
        log.info("[pharmacist-flag/audit] action=DISMISS_REPEAT_COMPLAINT_FLAG actorId={} pharmacistId={} upheldCount30d={} reason=\"{}\"",
                adminId, pharmacistId, upheldCount30d, reason);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pharmacistId", pharmacistId);
        out.put("flagStatus", STATUS_DISMISSED);
        out.put("upheldCount30d", upheldCount30d);
        out.put("reason", reason);
        out.put("actorId", adminId);
        out.put("dismissedAt", nowIso);
        return out;
    }

    /**
     * Hook called immediately when an Admin resolves a complaint ({@code PATCH /admin/reports/{id}} with {@code status = RESOLVED}).
     * Evaluates whether the decision is upheld and, if the pharmacist reaches {@code threshold} within {@code windowDays},
     * atomically raises the flag and notifies Admin accounts once.
     */
    public void onReportResolved(String reportId) {
        if (reportId == null || !UUID_PATTERN.matcher(reportId).matches()) {
            return;
        }
        try {
            // 1. Lấy thông tin report vừa RESOLVED để xác định dược sĩ của phiên tư vấn
            List<Map<String, Object>> reports = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/reports")
                            .queryParam("id", "eq." + reportId)
                            .queryParam("select", "id,reference,status,topic,session_id,resolved_at,updated_at,created_at,"
                                    + "session:consultation_sessions!reports_session_id_fkey(id,pharmacist_id)")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (reports == null || reports.isEmpty()) {
                return;
            }
            Map<String, Object> targetReport = reports.get(0);
            if (!"RESOLVED".equalsIgnoreCase(text(targetReport.get("status")))) {
                return;
            }
            String pharmacistId = extractPharmacistId(targetReport);
            if (pharmacistId == null || !UUID_PATTERN.matcher(pharmacistId).matches()) {
                return;
            }

            // 2. Lấy cấu hình ngưỡng và cửa sổ
            FlagSettings settings = getSettings();
            List<UpheldReportItem> upheldList = fetchUpheldReportsInWindow(Set.of(pharmacistId), settings.windowDays())
                    .getOrDefault(pharmacistId, Collections.emptyList());

            // Kiểm tra ca vừa xử lý có nằm trong danh sách upheld không (AC4 & AC9: ca bị từ chối không kích hoạt raise cờ)
            UpheldReportItem currentUpheld = upheldList.stream()
                    .filter(item -> reportId.equals(item.id()))
                    .findFirst()
                    .orElse(null);

            if (currentUpheld == null) {
                return;
            }

            int upheldCount = upheldList.size();
            if (upheldCount < settings.threshold()) {
                return;
            }

            // 3. Kiểm tra trạng thái cờ hiện tại của dược sĩ
            Map<String, Object> latestEvent = fetchLatestFlagEvents(Set.of(pharmacistId)).get(pharmacistId);
            if (latestEvent != null) {
                String latestType = text(latestEvent.get("type"));
                if (EVENT_RAISED.equalsIgnoreCase(latestType)) {
                    // Đang FLAGGED -> không raise trùng, không gửi lại thông báo
                    return;
                }
                if (EVENT_DISMISSED.equalsIgnoreCase(latestType)) {
                    // AC9: Đã DISMISSED mà tổng vẫn >= ngưỡng -> chỉ raise lại khi có ca upheld MỚI sau thời điểm dismiss
                    Instant dismissedAt = parseInstant(latestEvent.get("created_at"));
                    if (dismissedAt != null) {
                        boolean hasNewerUpheld = upheldList.stream()
                                .anyMatch(u -> u.decisionInstant() != null && u.decisionInstant().isAfter(dismissedAt));
                        if (!hasNewerUpheld) {
                            return;
                        }
                    }
                }
            }

            // 4. Gọi RPC nguyên tử raise_pharmacist_flag để chống race condition khi 2 request đồng thời
            String raiseReason = String.format(
                    "Đạt ngưỡng %d/%d khiếu nại upheld trong %d ngày gần nhất",
                    upheldCount, settings.threshold(), settings.windowDays());

            boolean raised = callRaiseFlagRpc(pharmacistId, raiseReason);
            if (raised) {
                log.info("[pharmacist-flag/audit] action=RAISE_REPEAT_COMPLAINT_FLAG pharmacistId={} upheldCount30d={} threshold={} triggerReportId={}",
                        pharmacistId, upheldCount, settings.threshold(), reportId);
                notifyAdminsOnce(pharmacistId, upheldCount, settings);
            }
        } catch (Exception e) {
            log.warn("[pharmacist-flag/onReportResolved] Không thể đánh giá cờ cho report {}: {}", reportId, e.getMessage());
        }
    }

    private boolean callRaiseFlagRpc(String pharmacistId, String reason) {
        Map<String, Object> rpcArgs = new LinkedHashMap<>();
        rpcArgs.put("p_pharmacist_id", pharmacistId);
        rpcArgs.put("p_reason", reason);

        JsonNode res = supabase.asAdmin().post()
                .uri("/rest/v1/rpc/raise_pharmacist_flag")
                .contentType(MediaType.APPLICATION_JSON)
                .body(rpcArgs)
                .retrieve()
                .body(JsonNode.class);
        return res != null && res.asBoolean(false);
    }

    private void notifyAdminsOnce(String pharmacistId, int upheldCount, FlagSettings settings) {
        if (inbox == null) {
            return;
        }
        try {
            List<Map<String, Object>> admins = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("role", "eq.ADMIN")
                            .queryParam("select", "id")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (admins == null || admins.isEmpty()) {
                return;
            }

            String title = "Cảnh báo dược sĩ bị khiếu nại lặp lại";
            String body = String.format(
                    "Dược sĩ có %d khiếu nại upheld trong %d ngày gần nhất (ngưỡng: %d).",
                    upheldCount, settings.windowDays(), settings.threshold());
            Map<String, String> data = new LinkedHashMap<>();
            data.put("type", NOTIFICATION_TYPE);
            data.put("pharmacistId", pharmacistId);
            data.put("upheldCount30d", String.valueOf(upheldCount));

            for (Map<String, Object> admin : admins) {
                String adminId = text(admin.get("id"));
                if (adminId != null && !adminId.isBlank()) {
                    inbox.record(adminId, null, title, body, data);
                }
            }
        } catch (Exception e) {
            log.warn("[pharmacist-flag/notifyAdmins] Không thể gửi thông báo Admin cho dược sĩ {}: {}", pharmacistId, e.getMessage());
        }
    }

    /**
     * Fetches and filters upheld complaints within {@code windowDays} (VN time) for the given pharmacist IDs.
     */
    private Map<String, List<UpheldReportItem>> fetchUpheldReportsInWindow(Set<String> pharmacistIds, int windowDays) {
        Map<String, List<UpheldReportItem>> grouped = new HashMap<>();
        if (pharmacistIds == null || pharmacistIds.isEmpty()) {
            return grouped;
        }

        List<Map<String, Object>> rawReports;
        try {
            rawReports = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/reports")
                            .queryParam("status", "eq.RESOLVED")
                            .queryParam("select", "id,reference,status,topic,reason,session_id,resolved_at,updated_at,created_at,"
                                    + "session:consultation_sessions!reports_session_id_fkey(id,pharmacist_id)")
                            .queryParam("order", "updated_at.desc")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
        } catch (Exception e) {
            log.warn("[pharmacist-flag/reports] Không thể truy vấn reports: {}", e.getMessage());
            return grouped;
        }

        if (rawReports == null || rawReports.isEmpty()) {
            return grouped;
        }

        // Lọc các report RESOLVED thuộc các dược sĩ đang xét và có session_id
        List<Map<String, Object>> candidateReports = new ArrayList<>();
        for (Map<String, Object> r : rawReports) {
            if (!"RESOLVED".equalsIgnoreCase(text(r.get("status")))) {
                continue;
            }
            String pid = extractPharmacistId(r);
            String sid = extractSessionId(r);
            if (pid != null && sid != null && pharmacistIds.contains(pid)) {
                candidateReports.add(r);
            }
        }

        if (candidateReports.isEmpty()) {
            return grouped;
        }

        // Lấy danh sách payments có refund_reason = 'COMPLAINT'
        Set<String> complaintRefundedSessions = fetchComplaintRefundedSessions();

        // Lấy danh sách report_assessments
        Map<String, Map<String, Object>> assessmentsByReportId = fetchAssessmentsByReportId();

        LocalDate todayVn = LocalDate.now(clock.withZone(VN_ZONE));
        LocalDate cutoffDateVn = todayVn.minusDays(Math.max(1, windowDays) - 1L);

        Set<String> seenReportIds = new HashSet<>();
        for (Map<String, Object> r : candidateReports) {
            String reportId = text(r.get("id"));
            if (reportId == null || !seenReportIds.add(reportId)) {
                continue;
            }
            String pharmacistId = extractPharmacistId(r);
            String sessionId = extractSessionId(r);
            String topic = text(r.get("topic"));

            // Nhánh (a): Khiếu nại chất lượng tư vấn / thái độ ứng xử có hoàn tiền với refund_reason = 'COMPLAINT'
            boolean isRefundUpheld = isConsultationOrConductTopic(topic)
                    && complaintRefundedSessions.contains(sessionId);

            // Nhánh (b): Có đánh giá chuyên môn hoàn tất với finding IN ('INAPPROPRIATE', 'UNSAFE')
            Map<String, Object> assessment = assessmentsByReportId.get(reportId);
            String finding = assessment != null ? text(assessment.get("finding")) : null;
            String assessmentStatus = assessment != null ? text(assessment.get("status")) : null;
            boolean isClinicalUpheld = finding != null
                    && UPHELD_FINDINGS.contains(finding.trim().toUpperCase(Locale.ROOT))
                    && (assessmentStatus == null || "COMPLETED".equalsIgnoreCase(assessmentStatus));

            if (!isRefundUpheld && !isClinicalUpheld) {
                continue;
            }

            // Thời điểm Admin ra quyết định: ưu tiên resolved_at -> assessment.locked_at -> updated_at
            Object rawDecisionTs = r.get("resolved_at");
            if (rawDecisionTs == null && assessment != null) {
                rawDecisionTs = assessment.get("locked_at");
            }
            if (rawDecisionTs == null) {
                rawDecisionTs = r.get("updated_at");
            }

            Instant decisionInstant = parseInstant(rawDecisionTs);
            if (decisionInstant == null) {
                continue;
            }

            LocalDate decisionDateVn = decisionInstant.atZone(VN_ZONE).toLocalDate();
            if (decisionDateVn.isBefore(cutoffDateVn) || decisionDateVn.isAfter(todayVn)) {
                continue;
            }

            String decisionType;
            String normalizedFinding = finding != null ? finding.trim().toUpperCase(Locale.ROOT) : null;
            if (isRefundUpheld && isClinicalUpheld) {
                decisionType = "REFUND_AND_" + normalizedFinding;
            } else if (isRefundUpheld) {
                decisionType = "REFUND";
            } else {
                decisionType = "CLINICAL_" + normalizedFinding;
            }

            UpheldReportItem item = new UpheldReportItem(
                    reportId,
                    text(r.get("reference")),
                    topic,
                    rawDecisionTs.toString(),
                    decisionDateVn,
                    decisionInstant,
                    decisionType,
                    isClinicalUpheld ? normalizedFinding : null,
                    isRefundUpheld
            );
            grouped.computeIfAbsent(pharmacistId, k -> new ArrayList<>()).add(item);
        }

        // Sắp xếp mới nhất lên đầu
        for (List<UpheldReportItem> list : grouped.values()) {
            list.sort((a, b) -> b.decisionInstant().compareTo(a.decisionInstant()));
        }

        return grouped;
    }

    private Set<String> fetchComplaintRefundedSessions() {
        Set<String> sessions = new HashSet<>();
        try {
            List<Map<String, Object>> payments = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/payments")
                            .queryParam("refund_reason", "eq.COMPLAINT")
                            .queryParam("select", "id,session_id,status,refund_reason")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (payments != null) {
                for (Map<String, Object> p : payments) {
                    if ("COMPLAINT".equalsIgnoreCase(text(p.get("refund_reason")))) {
                        String sid = text(p.get("session_id"));
                        if (sid != null) {
                            sessions.add(sid);
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.debug("[pharmacist-flag/payments] Không thể truy vấn payments refund_reason=COMPLAINT: {}", e.getMessage());
        }
        return sessions;
    }

    private Map<String, Map<String, Object>> fetchAssessmentsByReportId() {
        Map<String, Map<String, Object>> map = new HashMap<>();
        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/report_assessments")
                            .queryParam("select", "id,report_id,finding,status,locked_at,completed_at")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (rows != null) {
                for (Map<String, Object> row : rows) {
                    String rid = text(row.get("report_id"));
                    if (rid != null) {
                        map.put(rid, row);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("[pharmacist-flag/assessments] Không thể truy vấn report_assessments: {}", e.getMessage());
        }
        return map;
    }

    private Map<String, Map<String, Object>> fetchLatestFlagEvents(Set<String> pharmacistIds) {
        Map<String, Map<String, Object>> latestByPharmacist = new HashMap<>();
        if (pharmacistIds == null || pharmacistIds.isEmpty()) {
            return latestByPharmacist;
        }
        try {
            List<Map<String, Object>> events = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/pharmacist_flag_events")
                            .queryParam("select", "id,pharmacist_id,type,reason,actor_id,created_at")
                            .queryParam("order", "created_at.desc,id.desc")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (events != null) {
                for (Map<String, Object> ev : events) {
                    String pid = text(ev.get("pharmacist_id"));
                    if (pid != null && pharmacistIds.contains(pid)) {
                        latestByPharmacist.putIfAbsent(pid, ev);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("[pharmacist-flag/events] Không thể truy vấn pharmacist_flag_events: {}", e.getMessage());
        }
        return latestByPharmacist;
    }

    private List<Map<String, Object>> fetchFlagEventHistory(String pharmacistId) {
        try {
            List<Map<String, Object>> events = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/pharmacist_flag_events")
                            .queryParam("pharmacist_id", "eq." + pharmacistId)
                            .queryParam("select", "id,pharmacist_id,type,reason,actor_id,created_at,"
                                    + "actor:users!pharmacist_flag_events_actor_id_fkey(id,full_name,email)")
                            .queryParam("order", "created_at.desc,id.desc")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (events == null) {
                return Collections.emptyList();
            }
            List<Map<String, Object>> formatted = new ArrayList<>(events.size());
            for (Map<String, Object> raw : events) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", raw.get("id"));
                item.put("pharmacistId", raw.get("pharmacist_id"));
                item.put("type", raw.get("type"));
                item.put("reason", raw.get("reason"));
                item.put("actorId", raw.get("actor_id"));
                item.put("actor", asMap(raw.get("actor")));
                item.put("createdAt", raw.get("created_at"));
                formatted.add(item);
            }
            return formatted;
        } catch (PostgrestException | RestClientResponseException e) {
            log.error("[pharmacist-flag/history] Lỗi truy vấn lịch sử cờ cho {}: {}", pharmacistId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lấy lịch sử cờ cảnh báo");
        }
    }

    private void ensurePharmacistExists(String pharmacistId) {
        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/pharmacist_profiles")
                            .queryParam("user_id", "eq." + pharmacistId)
                            .queryParam("select", "user_id")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (rows == null || rows.isEmpty()) {
                throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy thông tin dược sĩ");
            }
        } catch (HttpError e) {
            throw e;
        } catch (PostgrestException | RestClientResponseException e) {
            log.error("[pharmacist-flag/exists] Lỗi kiểm tra dược sĩ {}: {}", pharmacistId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể kiểm tra hồ sơ dược sĩ");
        }
    }

    static String toFlagStatus(String latestEventType) {
        if (latestEventType == null) {
            return STATUS_NONE;
        }
        return switch (latestEventType.trim().toUpperCase(Locale.ROOT)) {
            case EVENT_RAISED -> STATUS_FLAGGED;
            case EVENT_DISMISSED -> STATUS_DISMISSED;
            default -> STATUS_NONE;
        };
    }

    private static boolean isConsultationOrConductTopic(String topic) {
        if (topic == null || topic.isBlank()) {
            return true;
        }
        return !NON_CONDUCT_TOPICS.contains(topic.trim().toUpperCase(Locale.ROOT));
    }

    private static String extractPharmacistId(Map<String, Object> report) {
        Map<String, Object> session = asMap(report.get("session"));
        if (session != null) {
            String pid = text(session.get("pharmacist_id"));
            if (pid != null) return pid;
            Map<String, Object> ph = asMap(session.get("pharmacist"));
            if (ph != null) {
                return text(ph.get("id"));
            }
        }
        return text(report.get("pharmacist_id"));
    }

    private static String extractSessionId(Map<String, Object> report) {
        String sid = text(report.get("session_id"));
        if (sid != null) return sid;
        Map<String, Object> session = asMap(report.get("session"));
        return session != null ? text(session.get("id")) : null;
    }

    private static Instant parseInstant(Object raw) {
        if (raw == null) return null;
        String s = raw.toString().trim();
        if (s.isEmpty()) return null;
        try {
            return OffsetDateTime.parse(s).toInstant();
        } catch (Exception e1) {
            try {
                return Instant.parse(s);
            } catch (Exception e2) {
                try {
                    return LocalDate.parse(s.substring(0, Math.min(10, s.length())))
                            .atStartOfDay(VN_ZONE)
                            .toInstant();
                } catch (Exception e3) {
                    return null;
                }
            }
        }
    }

    private static int parsePositiveInt(Object val, int defaultVal) {
        if (val instanceof Number n && n.intValue() > 0) {
            return n.intValue();
        }
        if (val instanceof String s) {
            try {
                int parsed = Integer.parseInt(s.trim());
                if (parsed > 0) return parsed;
            } catch (NumberFormatException ignored) {}
        }
        return defaultVal;
    }

    private static void validateUuid(String id, String message) {
        if (id == null || !UUID_PATTERN.matcher(id).matches()) {
            throw HttpError.badRequest(message);
        }
    }

    private static String text(Object v) {
        return v instanceof String s ? s : (v != null ? v.toString() : null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object obj) {
        if (obj instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        if (obj instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        return null;
    }
}
