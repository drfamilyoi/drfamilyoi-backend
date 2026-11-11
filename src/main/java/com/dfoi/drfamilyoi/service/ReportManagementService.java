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
    private static final Set<String> SORTABLE = Set.of("created_at", "updated_at", "status", "topic", "priority", "reference", "id");

    private final SupabaseClients supabase;
    private final PharmacistFlagService flagService;

    public ReportManagementService(SupabaseClients supabase) {
        this(supabase, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ReportManagementService(
            SupabaseClients supabase,
            @org.springframework.beans.factory.annotation.Autowired(required = false) PharmacistFlagService flagService) {
        this.supabase = supabase;
        this.flagService = flagService;
    }

    /**
     * Lấy danh sách khiếu nại kèm thống kê, tìm kiếm, lọc theo trạng thái/chủ đề và phân trang (mặc định LILO: created_at.asc,id.asc).
     *
     * @param search Từ khóa tìm kiếm (mã tham chiếu KN..., lý do, tên/email/sđt người gửi)
     * @param status Trạng thái lọc (ALL, OPEN, IN_PROGRESS, RESOLVED)
     * @param topic  Chủ đề lọc (ALL, CONSULTATION, PAYMENT, TECHNICAL, OTHER)
     * @param page   Trang hiện tại (bắt đầu từ 1, mặc định 1)
     * @param size   Số lượng mỗi trang (mặc định 10)
     */
    public Map<String, Object> getReports(String search, String status, String topic, Integer page, Integer size) {
        return getReports(search, status, topic, page, size, null, null);
    }

    /**
     * Lấy danh sách khiếu nại kèm thống kê, tìm kiếm, lọc, sắp xếp (mặc định LILO: created_at.asc,id.asc) và phân trang.
     *
     * @param search Từ khóa tìm kiếm
     * @param status Trạng thái lọc
     * @param topic  Chủ đề lọc
     * @param page   Trang hiện tại
     * @param size   Số lượng mỗi trang
     * @param sortBy Cột sắp xếp (mặc định created_at)
     * @param sortDir Chiều sắp xếp (mặc định asc: LILO - khiếu nại mới nằm ở cuối)
     */
    public Map<String, Object> getReports(String search, String status, String topic, Integer page, Integer size, String sortBy, String sortDir) {
        String column = (sortBy == null || sortBy.isBlank()) ? "created_at" : sortBy.trim();
        if (!SORTABLE.contains(column)) {
            throw HttpError.badRequest("sortBy phải là một trong: " + String.join(", ", new java.util.TreeSet<>(SORTABLE)));
        }
        String dir = (sortDir == null || sortDir.isBlank()) ? "asc" : sortDir.trim().toLowerCase();
        if (!dir.equals("asc") && !dir.equals("desc")) {
            throw HttpError.badRequest("sortDir phải là asc hoặc desc");
        }

        String orderParam = "id".equals(column) ? "id." + dir : column + "." + dir + ",id.asc";

        try {
            int currentPage = (page == null || page < 1) ? 1 : page;
            int pageSize = (size == null || size < 1) ? 10 : size;

            // 1. Lấy toàn bộ danh sách khiếu nại từ bảng reports kèm thông tin người gửi & phiên tư vấn
            List<Map<String, Object>> rawReports = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/reports")
                            .queryParam("select", "id,reporter_id,session_id,topic,reason,status,priority,admin_notes,attachments,reference,created_at,updated_at,"
                                    + "reporter:users!reports_reporter_id_fkey(id,full_name,email,phone,avatar_url,role),"
                                    + "session:consultation_sessions!reports_session_id_fkey(id,topic,status,rating,feedback,created_at,ended_at,"
                                    + "pharmacist:users!consultation_sessions_pharmacist_id_fkey(id,full_name,email,phone,avatar_url))")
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

            // 3. Lọc danh sách theo status, topic và search
            String normalizedSearch = (search != null && !search.isBlank())
                    ? removeAccent(search.trim().toLowerCase())
                    : null;

            List<Map<String, Object>> filtered = new ArrayList<>();
            for (Map<String, Object> r : rawReports) {
                String rStatus = (String) r.get("status");
                String rTopic = (String) r.get("topic");

                // Lọc theo trạng thái
                if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
                    if (rStatus == null || !rStatus.equalsIgnoreCase(status)) {
                        continue;
                    }
                }

                // Lọc theo chủ đề
                if (topic != null && !topic.isBlank() && !"ALL".equalsIgnoreCase(topic)) {
                    if (rTopic == null || !rTopic.equalsIgnoreCase(topic)) {
                        continue;
                    }
                }

                // Tìm kiếm theo từ khóa
                if (normalizedSearch != null) {
                    if (!matchSearch(r, normalizedSearch)) {
                        continue;
                    }
                }

                filtered.add(formatReportItem(r));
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
                            .queryParam("select", "id,reporter_id,session_id,topic,reason,status,priority,admin_notes,attachments,reference,created_at,updated_at,"
                                    + "reporter:users!reports_reporter_id_fkey(id,full_name,email,phone,avatar_url,role),"
                                    + "session:consultation_sessions!reports_session_id_fkey(id,topic,status,rating,feedback,created_at,ended_at,"
                                    + "pharmacist:users!consultation_sessions_pharmacist_id_fkey(id,full_name,email,phone,avatar_url))")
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
                            .queryParam("select", "id,finding,rationale,status,request_info_notes,created_at,completed_at,locked_at,"
                                    + "reviewer:users!report_assessments_reviewer_id_fkey(id,full_name,email,avatar_url)")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (assessments != null && !assessments.isEmpty()) {
                Map<String, Object> raw = assessments.get(0);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("id", raw.get("id"));
                out.put("finding", raw.get("finding"));
                out.put("rationale", raw.get("rationale"));
                out.put("status", raw.get("status"));
                out.put("request_info_notes", raw.get("request_info_notes"));
                out.put("created_at", raw.get("created_at"));
                out.put("completed_at", raw.get("completed_at"));
                out.put("locked_at", raw.get("locked_at"));
                out.put("label", "Đánh giá chuyên môn (Tham vấn)");
                out.put("reviewer", asMap(raw.get("reviewer")));
                return out;
            }
        } catch (Exception e) {
            log.warn("[report-mgmt/findClinicalAssessment] Không thể tải đánh giá chuyên môn: {}", e.getMessage());
        }
        return null;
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
        item.put("priority", raw.get("priority") != null ? raw.get("priority") : "NORMAL");

        // Chuẩn hóa reporter nếu PostgREST trả về dạng List 1 phần tử
        item.put("reporter", asMap(raw.get("reporter")));

        // Chuẩn hóa session nếu PostgREST trả về dạng List 1 phần tử
        Map<String, Object> session = asMap(raw.get("session"));
        if (session != null) {
            session.put("pharmacist", asMap(session.get("pharmacist")));
            item.put("session", session);
        }

        // Đếm số lượng đính kèm nếu attachments là List
        Object attachments = raw.get("attachments");
        if (attachments instanceof List<?> l) {
            item.put("attachment_count", l.size());
        } else {
            item.put("attachment_count", 0);
        }

        return item;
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
