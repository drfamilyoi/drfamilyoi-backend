package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Quản lý Khiếu nại & Hỗ trợ (Report Management) cho Quản trị viên (Admin).
 * DFOI-55 / UC-50: Kết nối trực tiếp với bảng {@code reports}, {@code users},
 * {@code consultation_sessions} và {@code payments}.
 */
@Service
public class ReportManagementService {

    private static final Logger log = LoggerFactory.getLogger(ReportManagementService.class);

    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS = new ParameterizedTypeReference<>() {};
    private static final Pattern UUID_PATTERN = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Set<String> SORTABLE = Set.of("created_at", "updated_at", "status", "topic", "category", "queue", "priority", "reference", "id");
    private static final String REPORT_SELECT_BASE =
            "id,reporter_id,session_id,topic,category,queue,priority,assigned_to,target_pharmacist_id,reason,status,admin_notes,attachments,reference,created_at,updated_at,"
                    + "reporter:users!reports_reporter_id_fkey(id,full_name,email,phone,avatar_url,role),"
                    + "session:consultation_sessions!reports_session_id_fkey(id,topic,status,rating,feedback,created_at,ended_at,"
                    + "pharmacist:users!consultation_sessions_pharmacist_id_fkey(id,full_name,email,phone,avatar_url))";
    private static final String REPORT_LIST_SELECT = REPORT_SELECT_BASE
            + ",clinical_assessment:report_assessments(id,finding,rationale,status,reviewer_id,request_info_notes,created_at,completed_at,locked_at,"
            + "reviewer:users!report_assessments_reviewer_id_fkey(id,full_name,email,avatar_url))";

    private final SupabaseClients supabase;
    private final PharmacistFlagService flagService;
    private final ReportRoutingService routingService;

    /** flagService / routingService là tùy chọn để các slice test cũ không phải nạp thêm bean. */
    @org.springframework.beans.factory.annotation.Autowired
    public ReportManagementService(
            SupabaseClients supabase,
            @org.springframework.beans.factory.annotation.Autowired(required = false) PharmacistFlagService flagService,
            @org.springframework.beans.factory.annotation.Autowired(required = false) ReportRoutingService routingService) {
        this.supabase = supabase;
        this.flagService = flagService;
        this.routingService = routingService;
    }

    /**
     * Lấy danh sách khiếu nại mở rộng cho Admin:
     * - Lọc theo queue (CLINICAL, FINANCE, SAFETY, SUPPORT), priority (HIGH, NORMAL, LOW),
     *   assignee ("me", "unassigned" hoặc UUID Admin cụ thể), category, status, topic, search.
     * - Sắp xếp mặc định: SAFETY được ghim lên đầu -> priority (HIGH -> NORMAL -> LOW)
     *   -> created_at ASC (LILO) -> id ASC (ổn định khi phân trang).
     */
    public Map<String, Object> getReports(
            String currentAdminId,
            String search,
            String status,
            String topic,
            String category,
            String queue,
            String priority,
            String assignee,
            Integer page,
            Integer size,
            String sortBy,
            String sortDir) {
        String column = (sortBy == null || sortBy.isBlank()) ? "created_at" : sortBy.trim();
        if (!SORTABLE.contains(column)) {
            throw HttpError.badRequest("sortBy phải là một trong: " + String.join(", ", new java.util.TreeSet<>(SORTABLE)));
        }
        String dir = (sortDir == null || sortDir.isBlank()) ? "asc" : sortDir.trim().toLowerCase();
        if (!dir.equals("asc") && !dir.equals("desc")) {
            throw HttpError.badRequest("sortDir phải là asc hoặc desc");
        }

        String normalizedQueue = normalizeFilter(queue, ReportRoutingService.VALID_QUEUES, "queue");
        String normalizedPriority = normalizeFilter(priority, ReportRoutingService.VALID_PRIORITIES, "priority");
        String normalizedCategory = normalizeFilter(category, ReportRoutingService.ALL_CATEGORIES, "category");
        String normalizedAssignee = validateAssigneeFilter(assignee);

        String orderParam = "id".equals(column) ? "id." + dir : column + "." + dir + ",id.asc";

        try {
            int currentPage = (page == null || page < 1) ? 1 : page;
            int pageSize = (size == null || size < 1) ? 10 : size;

            // 1. Lấy toàn bộ danh sách khiếu nại từ bảng reports kèm thông tin người gửi & phiên tư vấn
            List<Map<String, Object>> rawReports = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/reports")
                            .queryParam("select", REPORT_LIST_SELECT)
                            .queryParam("order", orderParam)
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (rawReports == null) {
                rawReports = Collections.emptyList();
            }

            // 2. Tính toán bộ chỉ số thống kê (Stats)
            int total = rawReports.size();
            int openCount = 0;
            int inProgressCount = 0;
            int resolvedCount = 0;

            for (Map<String, Object> r : rawReports) {
                String s = (String) r.get("status");
                if ("RESOLVED".equalsIgnoreCase(s)) {
                    resolvedCount++;
                } else if ("IN_PROGRESS".equalsIgnoreCase(s)) {
                    inProgressCount++;
                } else {
                    // Mặc định hoặc OPEN, PENDING tính vào openCount
                    openCount++;
                }
            }

            Map<String, Object> stats = new LinkedHashMap<>();
            stats.put("total", total);
            stats.put("open", openCount);
            stats.put("in_progress", inProgressCount);
            stats.put("resolved", resolvedCount);

            // 3. Lọc danh sách theo status, topic, category, queue, priority, assignee và search
            String normalizedSearch = (search != null && !search.isBlank())
                    ? removeAccent(search.trim().toLowerCase())
                    : null;

            List<Map<String, Object>> filtered = new ArrayList<>();
            for (Map<String, Object> r : rawReports) {
                Map<String, Object> formatted = formatReportItem(r);
                if (!matchesFilter(status, formatted.get("status"))
                        || !matchesFilter(topic, formatted.get("topic"))
                        || !matchesFilter(normalizedCategory, formatted.get("category"))
                        || !matchesFilter(normalizedQueue, formatted.get("queue"))
                        || !matchesFilter(normalizedPriority, formatted.get("priority"))
                        || !matchesAssignee(normalizedAssignee, currentAdminId, formatted.get("assigned_to"))
                        || (normalizedSearch != null && !matchSearch(formatted, normalizedSearch))) {
                    continue;
                }
                filtered.add(formatted);
            }

            // 3b. Sắp xếp ổn định:
            // Mặc định (khi không truyền sortBy hoặc sortBy=priority):
            //   1) SAFETY được ghim lên đầu (queue=SAFETY hoặc category=SAFETY)
            //   2) priority: HIGH -> NORMAL -> LOW
            //   3) created_at ASC (giữ quy tắc LILO của trang)
            //   4) id ASC (tie-breaker ổn định, không trùng/thiếu khi phân trang)
            boolean usePriorityQueueOrder = (sortBy == null || sortBy.isBlank() || "priority".equalsIgnoreCase(column));
            if (usePriorityQueueOrder) {
                boolean createdDesc = "created_at".equalsIgnoreCase(column) && "desc".equalsIgnoreCase(dir);
                filtered.sort((a, b) -> compareQueueOrder(a, b, createdDesc));
            }

            // 4. Phân trang
            int totalItems = filtered.size();
            int totalPages = totalItems == 0 ? 1 : (int) Math.ceil((double) totalItems / pageSize);
            int fromIndex = (currentPage - 1) * pageSize;
            List<Map<String, Object>> pagedReports;

            if (fromIndex >= totalItems) {
                pagedReports = Collections.emptyList();
            } else {
                int toIndex = Math.min(fromIndex + pageSize, totalItems);
                pagedReports = filtered.subList(fromIndex, toIndex);
            }

            enrichPharmacistFlags(pagedReports);

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("stats", stats);
            response.put("reports", pagedReports);
            response.put("page", currentPage);
            response.put("size", pageSize);
            response.put("total_items", totalItems);
            response.put("total_pages", totalPages);

            return response;

        } catch (RestClientResponseException e) {
            log.error("[report-mgmt/getReports] Lỗi gọi Supabase REST: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lấy danh sách khiếu nại");
        }
    }

    /**
     * Lấy thông tin chi tiết một khiếu nại (kèm bằng chứng đính kèm và giao dịch thanh toán liên quan).
     */
    public Map<String, Object> getReportDetail(String id) {
        if (id == null || !UUID_PATTERN.matcher(id).matches()) {
            throw HttpError.badRequest("Mã khiếu nại phải là UUID hợp lệ");
        }

        try {
            List<Map<String, Object>> reports = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/reports")
                            .queryParam("id", "eq." + id)
                            .queryParam("select", REPORT_SELECT_BASE)
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (reports == null || reports.isEmpty()) {
                throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy khiếu nại");
            }

            Map<String, Object> detail = new LinkedHashMap<>(formatReportItem(reports.get(0)));

            // 1. Kiểm tra và bổ sung thông tin dược sĩ nếu phiên tư vấn có pharmacist_id mà chưa join được
            ensurePharmacistInfo(detail);
            enrichPharmacistFlags(List.of(detail));

            // 2. Tìm kiếm các giao dịch thanh toán liên quan (theo session_id và theo reporter_id)
            List<Map<String, Object>> relatedPayments = findRelatedPayments(detail);
            detail.put("related_payments", relatedPayments);

            // 3. Tìm kiếm Đánh giá chuyên môn (Clinical Assessment) nếu có (AC7)
            Map<String, Object> assessment = findClinicalAssessment(id);
            detail.put("clinical_assessment", assessment);

            // 4. Lịch sử sự kiện định tuyến & phân công (report_events)
            List<Map<String, Object>> events = routingService != null
                    ? routingService.getReportEvents(id)
                    : Collections.emptyList();
            detail.put("events", events);

            return detail;

        } catch (RestClientResponseException e) {
            log.error("[report-mgmt/getReportDetail] Lỗi gọi Supabase REST: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lấy chi tiết khiếu nại");
        }
    }

    private Map<String, Object> findClinicalAssessment(String reportId) {
        try {
            List<Map<String, Object>> assessments = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/report_assessments")
                            .queryParam("report_id", "eq." + reportId)
                            .queryParam("select", "id,finding,rationale,status,reviewer_id,request_info_notes,created_at,completed_at,locked_at,"
                                    + "reviewer:users!report_assessments_reviewer_id_fkey(id,full_name,email,avatar_url)")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (assessments != null && !assessments.isEmpty()) {
                return formatClinicalAssessment(assessments.get(0));
            }
        } catch (Exception e) {
            log.warn("[report-mgmt/findClinicalAssessment] Không thể tải đánh giá chuyên môn: {}", e.getMessage());
        }
        return null;
    }

    private static Map<String, Object> formatClinicalAssessment(Map<String, Object> raw) {
        if (raw == null) {
            return null;
        }
        Map<String, Object> reviewer = asMap(raw.get("reviewer"));
        Object reviewerId = raw.get("reviewer_id");
        if (reviewerId == null && reviewer != null) {
            reviewerId = reviewer.get("id");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", raw.get("id"));
        out.put("finding", raw.get("finding"));
        out.put("rationale", raw.get("rationale"));
        out.put("status", raw.get("status"));
        out.put("reviewer_id", reviewerId);
        out.put("request_info_notes", raw.get("request_info_notes"));
        out.put("created_at", raw.get("created_at"));
        out.put("assigned_at", raw.get("assigned_at") != null ? raw.get("assigned_at") : raw.get("created_at"));
        out.put("completed_at", raw.get("completed_at"));
        out.put("locked_at", raw.get("locked_at"));
        out.put("label", "Đánh giá chuyên môn (Tham vấn)");
        out.put("reviewer", reviewer);
        out.put("reviewer_name", reviewer != null ? reviewer.get("full_name") : null);
        out.put("reviewer_email", reviewer != null ? reviewer.get("email") : null);
        return out;
    }

    private List<Map<String, Object>> findRelatedPayments(Map<String, Object> report) {
        List<Map<String, Object>> relatedPayments = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        String sessionId = report.get("session_id") != null ? String.valueOf(report.get("session_id")) : null;
        String reporterId = report.get("reporter_id") != null ? String.valueOf(report.get("reporter_id")) : null;

        // Tìm thanh toán theo session_id
        if (sessionId != null && UUID_PATTERN.matcher(sessionId).matches()) {
            try {
                List<Map<String, Object>> sessionPayments = supabase.asAdmin().get()
                        .uri(u -> u.path("/rest/v1/payments")
                                .queryParam("session_id", "eq." + sessionId)
                                .queryParam("order", "created_at.desc")
                                .build())
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(ROWS);

                if (sessionPayments != null) {
                    for (Map<String, Object> p : sessionPayments) {
                        String pid = (String) p.get("id");
                        if (pid != null && seenIds.add(pid)) {
                            relatedPayments.add(p);
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("[report-mgmt] Không thể tải thanh toán theo session_id: {}", e.getMessage());
            }
        }

        // Tìm các thanh toán gần nhất của người khiếu nại
        if (reporterId != null && UUID_PATTERN.matcher(reporterId).matches()) {
            try {
                List<Map<String, Object>> userPayments = supabase.asAdmin().get()
                        .uri(u -> u.path("/rest/v1/payments")
                                .queryParam("patient_id", "eq." + reporterId)
                                .queryParam("order", "created_at.desc")
                                .queryParam("limit", 5)
                                .build())
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(ROWS);

                if (userPayments != null) {
                    for (Map<String, Object> p : userPayments) {
                        String pid = (String) p.get("id");
                        if (pid != null && seenIds.add(pid)) {
                            relatedPayments.add(p);
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("[report-mgmt] Không thể tải thanh toán theo patient_id: {}", e.getMessage());
            }
        }

        return relatedPayments;
    }

    private void ensurePharmacistInfo(Map<String, Object> detail) {
        Map<String, Object> session = asMap(detail.get("session"));
        if (session != null && session.get("pharmacist") == null) {
            Object pharmacistId = session.get("pharmacist_id");
            if (pharmacistId != null && UUID_PATTERN.matcher(pharmacistId.toString()).matches()) {
                try {
                    List<Map<String, Object>> phUsers = supabase.asAdmin().get()
                            .uri(u -> u.path("/rest/v1/users")
                                    .queryParam("id", "eq." + pharmacistId)
                                    .queryParam("select", "id,full_name,email,phone,avatar_url")
                                    .queryParam("limit", 1)
                                    .build())
                            .accept(MediaType.APPLICATION_JSON)
                            .retrieve()
                            .body(ROWS);
                    if (phUsers != null && !phUsers.isEmpty()) {
                        session.put("pharmacist", phUsers.get(0));
                    }
                } catch (Exception e) {
                    log.warn("[report-mgmt] Không thể lấy thông tin dược sĩ {}: {}", pharmacistId, e.getMessage());
                }
            }
        }
    }

    private void enrichPharmacistFlags(List<Map<String, Object>> reports) {
        if (reports == null || reports.isEmpty()) {
            return;
        }
        Set<String> pharmacistIds = new LinkedHashSet<>();
        for (Map<String, Object> r : reports) {
            String pid = extractPharmacistId(r);
            if (pid != null && UUID_PATTERN.matcher(pid).matches()) {
                pharmacistIds.add(pid);
            }
        }
        Set<String> flaggedIds = (flagService != null && !pharmacistIds.isEmpty())
                ? flagService.getFlaggedPharmacistIds(pharmacistIds)
                : Collections.emptySet();

        for (Map<String, Object> r : reports) {
            String pid = extractPharmacistId(r);
            boolean isFlagged = pid != null && flaggedIds.contains(pid);
            r.put("pharmacist_flagged", isFlagged);
            Map<String, Object> session = asMap(r.get("session"));
            if (session != null) {
                Map<String, Object> ph = asMap(session.get("pharmacist"));
                if (ph != null) {
                    ph.put("flagged", isFlagged);
                    session.put("pharmacist", ph);
                    r.put("session", session);
                }
            }
        }
    }

    private static String extractPharmacistId(Map<String, Object> report) {
        if (report.get("target_pharmacist_id") != null && !report.get("target_pharmacist_id").toString().isBlank()) {
            return report.get("target_pharmacist_id").toString();
        }
        Map<String, Object> reporter = asMap(report.get("reporter"));
        if (reporter != null && "PHARMACIST".equalsIgnoreCase(String.valueOf(reporter.get("role")))) {
            return null;
        }
        Map<String, Object> session = asMap(report.get("session"));
        if (session != null) {
            Map<String, Object> ph = asMap(session.get("pharmacist"));
            if (ph != null && ph.get("id") != null) {
                return ph.get("id").toString();
            }
            if (session.get("pharmacist_id") != null) {
                return session.get("pharmacist_id").toString();
            }
        }
        return null;
    }

    private static Map<String, Object> formatReportItem(Map<String, Object> raw) {
        Map<String, Object> item = new LinkedHashMap<>(raw);
        // Không trả bất kỳ trường SLA nào (không có SLA / không hứa thời gian)
        item.remove("sla");
        item.remove("sla_deadline");
        item.remove("sla_remaining");

        item.put("priority", raw.get("priority") != null ? raw.get("priority") : "NORMAL");
        String category = raw.get("category") != null ? raw.get("category").toString() : null;
        item.put("category", category);
        item.put("category_label", ReportRoutingService.categoryLabel(category));
        item.put("queue", raw.get("queue"));
        item.put("assigned_to", raw.get("assigned_to"));

        // Chuẩn hóa reporter nếu PostgREST trả về dạng List 1 phần tử
        Map<String, Object> reporter = asMap(raw.get("reporter"));
        item.put("reporter", reporter);

        // Chuẩn hóa session nếu PostgREST trả về dạng List 1 phần tử
        Map<String, Object> session = asMap(raw.get("session"));
        if (session != null) {
            session.put("pharmacist", asMap(session.get("pharmacist")));
            item.put("session", session);
        }

        // target_pharmacist_id: giữ giá trị trong DB hoặc suy ra khi người gửi không phải là PHARMACIST
        Object targetPhObj = raw.get("target_pharmacist_id");
        if (targetPhObj == null && (reporter == null || !"PHARMACIST".equalsIgnoreCase(String.valueOf(reporter.get("role"))))) {
            targetPhObj = extractPharmacistId(item);
        }
        item.put("target_pharmacist_id", targetPhObj);

        // Chuẩn hóa clinical_assessment (nếu có từ embed report_assessments)
        Map<String, Object> rawAssessment = asMap(raw.get("clinical_assessment"));
        if (rawAssessment == null) {
            rawAssessment = asMap(raw.get("report_assessments"));
        }
        item.put("clinical_assessment", formatClinicalAssessment(rawAssessment));
        item.remove("report_assessments");

        // Đếm số lượng đính kèm nếu attachments là List
        Object attachments = raw.get("attachments");
        if (attachments instanceof List<?> l) {
            item.put("attachment_count", l.size());
        } else {
            item.put("attachment_count", 0);
        }

        return item;
    }

    /** filter null/blank/ALL = không lọc; còn lại so khớp không phân biệt hoa thường. */
    private static boolean matchesFilter(String filter, Object value) {
        if (filter == null || filter.isBlank() || "ALL".equalsIgnoreCase(filter)) {
            return true;
        }
        return value != null && filter.equalsIgnoreCase(value.toString());
    }

    /** assignee: "unassigned", "me" (Admin đang gọi) hoặc UUID Admin cụ thể. */
    private static boolean matchesAssignee(String assignee, String currentAdminId, Object assignedTo) {
        if (assignee == null) {
            return true;
        }
        String current = assignedTo == null ? null : assignedTo.toString();
        if ("unassigned".equals(assignee)) {
            return current == null || current.isBlank();
        }
        String expected = "me".equals(assignee) ? currentAdminId : assignee;
        return expected != null && expected.equalsIgnoreCase(current);
    }

    private static String normalizeFilter(String raw, Set<String> allowed, String paramName) {
        if (raw == null || raw.isBlank() || "ALL".equalsIgnoreCase(raw.trim())) {
            return null;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(upper)) {
            throw HttpError.badRequest(paramName + " không hợp lệ (cho phép: " + String.join(", ", allowed) + ")");
        }
        return upper;
    }

    private static String validateAssigneeFilter(String raw) {
        if (raw == null || raw.isBlank() || "ALL".equalsIgnoreCase(raw.trim())) {
            return null;
        }
        String trimmed = raw.trim();
        if ("me".equalsIgnoreCase(trimmed) || "unassigned".equalsIgnoreCase(trimmed)) {
            return trimmed.toLowerCase(Locale.ROOT);
        }
        if (!UUID_PATTERN.matcher(trimmed).matches()) {
            throw HttpError.badRequest("assignee phải là 'me', 'unassigned' hoặc UUID hợp lệ");
        }
        return trimmed;
    }

    private static int compareQueueOrder(Map<String, Object> a, Map<String, Object> b, boolean createdDesc) {
        // 1. SAFETY luôn được ghim lên đầu
        int safetyCmp = Integer.compare(isSafetyReport(a) ? 0 : 1, isSafetyReport(b) ? 0 : 1);
        if (safetyCmp != 0) {
            return safetyCmp;
        }
        // 2. Priority: HIGH (0) -> NORMAL (1) -> LOW (2)
        int prioCmp = Integer.compare(priorityRank(a.get("priority")), priorityRank(b.get("priority")));
        if (prioCmp != 0) {
            return prioCmp;
        }
        // 3. created_at (LILO: asc mặc định)
        String ca = a.get("created_at") != null ? a.get("created_at").toString() : "";
        String cb = b.get("created_at") != null ? b.get("created_at").toString() : "";
        int createdCmp = createdDesc ? cb.compareTo(ca) : ca.compareTo(cb);
        if (createdCmp != 0) {
            return createdCmp;
        }
        // 4. id ASC (tie-breaker ổn định khi created_at bằng nhau)
        String ida = a.get("id") != null ? a.get("id").toString() : "";
        String idb = b.get("id") != null ? b.get("id").toString() : "";
        return ida.compareTo(idb);
    }

    private static boolean isSafetyReport(Map<String, Object> r) {
        return "SAFETY".equalsIgnoreCase(String.valueOf(r.get("queue")))
                || "SAFETY".equalsIgnoreCase(String.valueOf(r.get("category")));
    }

    private static int priorityRank(Object priorityObj) {
        if (priorityObj == null) {
            return 1;
        }
        return switch (priorityObj.toString().toUpperCase(Locale.ROOT)) {
            case "HIGH" -> 0;
            case "LOW" -> 2;
            default -> 1;
        };
    }

    private static boolean matchSearch(Map<String, Object> report, String query) {
        String ref = (String) report.get("reference");
        if (ref != null && ref.toLowerCase().contains(query)) return true;

        String reason = (String) report.get("reason");
        if (reason != null && removeAccent(reason.toLowerCase()).contains(query)) return true;

        Map<String, Object> reporter = asMap(report.get("reporter"));
        if (reporter != null) {
            String name = (String) reporter.get("full_name");
            if (name != null && removeAccent(name.toLowerCase()).contains(query)) return true;

            String email = (String) reporter.get("email");
            if (email != null && email.toLowerCase().contains(query)) return true;

            String phone = (String) reporter.get("phone");
            if (phone != null && phone.contains(query)) return true;
        }

        return false;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object obj) {
        if (obj instanceof Map<?, ?> m) {
            return new LinkedHashMap<>((Map<String, Object>) m);
        } else if (obj instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> m) {
            return new LinkedHashMap<>((Map<String, Object>) m);
        }
        return null;
    }

    private static String removeAccent(String s) {
        if (s == null) return "";
        String normalized = Normalizer.normalize(s, Normalizer.Form.NFD);
        return normalized.replaceAll("\\p{InCombiningDiacriticalMarks}+", "").replace('đ', 'd').replace('Đ', 'D');
    }
}
