package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.dto.request.ClinicalAssessmentRequest;
import com.dfoi.drfamilyoi.dto.request.RequestInfoRequest;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * DFOI Clinical Reviewer for consultation-quality complaints (UC-93, UC-94).
 * Enforces conflict of interest, minimum-data privacy, and advisory-only assessments.
 */
@Service
public class ClinicalReviewService {

    private static final Logger log = LoggerFactory.getLogger(ClinicalReviewService.class);

    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS = new ParameterizedTypeReference<>() {};
    private static final Pattern UUID_PATTERN = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final String UNIQUE_VIOLATION = "23505";

    private static final Set<String> PII_ATTACHMENT_KEYS = Set.of(
            "sender_id", "user_id", "patient_id", "reporter_id", "pharmacist_id",
            "sender_name", "full_name", "name", "email", "phone", "avatar_url", "avatar"
    );

    public static final Set<String> VALID_FINDINGS = Set.of(
            "APPROPRIATE", "MINOR_ISSUE", "INAPPROPRIATE", "UNSAFE", "INSUFFICIENT_EVIDENCE"
    );

    private final SupabaseClients supabase;
    private final PharmacistService pharmacists;

    public ClinicalReviewService(SupabaseClients supabase, PharmacistService pharmacists) {
        this.supabase = supabase;
        this.pharmacists = pharmacists;
    }

    /**
     * Kiểm tra user hiện tại có quyền Dược sĩ kiểm duyệt chuyên môn (Clinical Reviewer) hay không
     */
    public void requireReviewer(String userId) {
        if (!pharmacists.isClinicalReviewer(userId)) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Clinical reviewer role only");
        }
    }

    /**
     * Lấy hàng chờ khiếu nại chuyên môn theo các tab: unclaimed, mine, assessed (AC2)
     */
    public Map<String, Object> getQueue(String reviewerId, String tab, Integer page, Integer size) {
        String activeTab = (tab == null || tab.isBlank()) ? "unclaimed" : tab.trim().toLowerCase(Locale.ROOT);
        if (!Set.of("unclaimed", "mine", "assessed").contains(activeTab)) {
            throw HttpError.badRequest("tab phải là unclaimed, mine hoặc assessed");
        }

        int currentPage = (page == null || page < 1) ? 1 : page;
        int pageSize = (size == null || size < 1) ? 10 : size;

        try {
            List<Map<String, Object>> reports;
            List<Map<String, Object>> assessments;

            if ("unclaimed".equals(activeTab)) {
                // 1. Lấy danh sách các report về CONSULTATION kèm thông tin phiên tư vấn (để check conflict of interest)
                reports = supabase.asAdmin().get()
                        .uri(u -> u.path("/rest/v1/reports")
                                .queryParam("topic", "eq.CONSULTATION")
                                .queryParam("select", "id,reference,topic,category,queue,reason,status,priority,created_at,target_pharmacist_id,reporter_id,"
                                        + "session:consultation_sessions!reports_session_id_fkey(id,pharmacist_id)")
                                .queryParam("order", "created_at.desc")
                                .build())
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(ROWS);

                assessments = supabase.asAdmin().get()
                        .uri(u -> u.path("/rest/v1/report_assessments")
                                .queryParam("select", "id,report_id,reviewer_id,finding,status,created_at,completed_at,locked_at")
                                .build())
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(ROWS);
            } else {
                // Tab mine / assessed: lấy theo danh sách report_assessments của chính reviewer để thấy cả ca SAFETY / tuyến chuyên môn được Admin phân công
                assessments = supabase.asAdmin().get()
                        .uri(u -> u.path("/rest/v1/report_assessments")
                                .queryParam("reviewer_id", "eq." + reviewerId)
                                .queryParam("select", "id,report_id,reviewer_id,finding,status,created_at,completed_at,locked_at")
                                .build())
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(ROWS);

                Set<String> reportIds = new LinkedHashSet<>();
                if (assessments != null) {
                    for (Map<String, Object> a : assessments) {
                        Object rid = a.get("report_id");
                        if (rid != null && UUID_PATTERN.matcher(rid.toString()).matches()) {
                            reportIds.add(rid.toString());
                        }
                    }
                }
                if (reportIds.isEmpty()) {
                    reports = Collections.emptyList();
                } else {
                    reports = supabase.asAdmin().get()
                            .uri(u -> u.path("/rest/v1/reports")
                                    .queryParam("id", "in.(" + String.join(",", reportIds) + ")")
                                    .queryParam("select", "id,reference,topic,category,queue,reason,status,priority,created_at,target_pharmacist_id,reporter_id,"
                                            + "session:consultation_sessions!reports_session_id_fkey(id,pharmacist_id)")
                                    .queryParam("order", "created_at.desc")
                                    .build())
                            .accept(MediaType.APPLICATION_JSON)
                            .retrieve()
                            .body(ROWS);
                }
            }

            if (reports == null) reports = Collections.emptyList();

            Map<String, Map<String, Object>> assessmentMap = new HashMap<>();
            if (assessments != null) {
                for (Map<String, Object> a : assessments) {
                    assessmentMap.put((String) a.get("report_id"), a);
                }
            }

            // 3. Lọc theo tab và loại trừ conflict of interest (target_pharmacist_id / reporter_id == reviewerId)
            List<Map<String, Object>> filtered = new ArrayList<>();
            for (Map<String, Object> r : reports) {
                if ("unclaimed".equals(activeTab) && isExcludedFromClinicalReview(r)) {
                    continue;
                }
                String reportId = (String) r.get("id");
                String reportStatus = (String) r.get("status");
                String targetPharmacistId = extractPharmacistId(r);
                String reporterId = r.get("reporter_id") != null ? r.get("reporter_id").toString() : null;

                // Conflict of Interest (AC2): Reviewer không bao giờ được thấy ca mà chính họ bị khiếu nại hoặc tự gửi
                if (reviewerId != null && (reviewerId.equals(targetPharmacistId) || reviewerId.equals(reporterId))) {
                    continue;
                }

                Map<String, Object> ass = assessmentMap.get(reportId);
                String assReviewerId = ass != null ? (String) ass.get("reviewer_id") : null;
                String assStatus = ass != null ? (String) ass.get("status") : null;
                boolean isLocked = (ass != null && ass.get("locked_at") != null) || "RESOLVED".equalsIgnoreCase(reportStatus);

                boolean match = switch (activeTab) {
                    case "unclaimed" -> (ass == null) && !isLocked;
                    case "mine" -> ass != null && reviewerId.equals(assReviewerId) && "CLAIMED".equalsIgnoreCase(assStatus) && !isLocked;
                    case "assessed" -> ass != null && reviewerId.equals(assReviewerId) && "COMPLETED".equalsIgnoreCase(assStatus);
                    default -> false;
                };

                if (match) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", reportId);
                    item.put("reference", r.get("reference"));
                    item.put("topic", r.get("topic"));
                    item.put("category", r.get("category"));
                    item.put("queue", r.get("queue"));
                    item.put("reason", r.get("reason"));
                    item.put("status", reportStatus);
                    item.put("priority", r.get("priority") != null ? r.get("priority") : "NORMAL");
                    item.put("created_at", r.get("created_at"));
                    if (ass != null) {
                        item.put("assessment_status", assStatus);
                        item.put("finding", ass.get("finding"));
                    }
                    filtered.add(item);
                }
            }

            // 4. Phân trang
            int totalItems = filtered.size();
            int totalPages = totalItems == 0 ? 1 : (int) Math.ceil((double) totalItems / pageSize);
            int fromIndex = (currentPage - 1) * pageSize;
            List<Map<String, Object>> paged = fromIndex >= totalItems ? Collections.emptyList()
                    : filtered.subList(fromIndex, Math.min(fromIndex + pageSize, totalItems));

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("tab", activeTab);
            response.put("data", paged);
            response.put("page", currentPage);
            response.put("size", pageSize);
            response.put("total_items", totalItems);
            response.put("total_pages", totalPages);
            return response;

        } catch (PostgrestException e) {
            log.error("[clinical-review/getQueue] Lỗi gọi DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể tải hàng chờ khiếu nại chuyên môn");
        }
    }

    /**
     * Xem chi tiết một ca khiếu nại với dữ liệu tối thiểu (Minimum Data) và ẩn danh bệnh nhân (AC3)
     */
    public Map<String, Object> getCaseDetail(String reviewerId, String reportId) {
        validateUuid(reportId, "Mã khiếu nại");

        try {
            List<Map<String, Object>> reports = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/reports")
                            .queryParam("id", "eq." + reportId)
                            .queryParam("select", "id,reference,topic,category,queue,reason,status,priority,attachments,created_at,target_pharmacist_id,reporter_id,"
                                    + "session:consultation_sessions!reports_session_id_fkey(id,topic,rating,feedback,created_at,ended_at,pharmacist_id),"
                                    + "report_assessments(reviewer_id)")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (reports == null || reports.isEmpty()) {
                throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy khiếu nại");
            }

            Map<String, Object> report = reports.get(0);
            Map<String, Object> embeddedAss = asMap(report.get("report_assessments"));
            boolean assignedToMe = embeddedAss != null && reviewerId != null && reviewerId.equals(embeddedAss.get("reviewer_id"));
            if (assignedToMe) {
                if (!ReportRoutingService.isClinicalReviewScope(report)) {
                    throw new HttpError(HttpStatus.FORBIDDEN, "Khiếu nại này không thuộc hàng chờ thẩm định chuyên môn");
                }
            } else {
                ensureClinicalTopic(report);
            }

            String targetPharmacistId = extractPharmacistId(report);
            String reporterId = report.get("reporter_id") != null ? report.get("reporter_id").toString() : null;

            // Conflict of Interest (AC2): Cố tình truy cập trực tiếp ca của mình bị 403 Forbidden
            if (reviewerId != null && (reviewerId.equals(targetPharmacistId) || reviewerId.equals(reporterId))) {
                throw new HttpError(HttpStatus.FORBIDDEN, "Conflict of interest: cannot review own consultation");
            }

            // Lấy thông tin assessment nếu có
            List<Map<String, Object>> assessments = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/report_assessments")
                            .queryParam("report_id", "eq." + reportId)
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            Map<String, Object> assessment = (assessments != null && !assessments.isEmpty()) ? assessments.get(0) : null;
            boolean isClaimedByMe = assessment != null && reviewerId.equals(assessment.get("reviewer_id"));
            boolean reportResolved = "RESOLVED".equalsIgnoreCase((String) report.get("status"));

            // Minimum Data Rule (AC3): Bệnh nhân hoàn toàn ẩn danh, chỉ hiện reference và tóm tắt khách quan
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", report.get("id"));
            result.put("reference", report.get("reference"));
            result.put("topic", report.get("topic"));
            result.put("reason", report.get("reason"));
            result.put("status", report.get("status"));
            result.put("priority", report.get("priority") != null ? report.get("priority") : "NORMAL");
            result.put("attachments", sanitizeAttachments(report.get("attachments")));
            result.put("created_at", report.get("created_at"));

            // Tóm tắt phiên tư vấn (Objective Metadata Summary)
            Map<String, Object> sm = asMap(report.get("session"));
            if (sm != null) {
                Map<String, Object> sessionSummary = new LinkedHashMap<>();
                sessionSummary.put("session_id", sm.get("id"));
                sessionSummary.put("topic", sm.get("topic"));
                sessionSummary.put("rating", sm.get("rating"));
                sessionSummary.put("feedback", sm.get("feedback"));
                sessionSummary.put("created_at", sm.get("created_at"));
                sessionSummary.put("ended_at", sm.get("ended_at"));
                sessionSummary.put("duration_seconds", calculateDuration(sm.get("created_at"), sm.get("ended_at")));
                result.put("session_summary", sessionSummary);
            } else {
                result.put("session_summary", null);
            }

            if (assessment != null && isClaimedByMe) {
                Map<String, Object> assMap = new LinkedHashMap<>();
                assMap.put("id", assessment.get("id"));
                assMap.put("finding", assessment.get("finding"));
                assMap.put("rationale", assessment.get("rationale"));
                assMap.put("status", assessment.get("status"));
                assMap.put("request_info_notes", assessment.get("request_info_notes"));
                assMap.put("created_at", assessment.get("created_at"));
                assMap.put("completed_at", assessment.get("completed_at"));
                assMap.put("locked_at", assessment.get("locked_at"));
                result.put("assessment", assMap);
            } else {
                result.put("assessment", null);
            }

            result.put("is_claimed_by_me", isClaimedByMe);
            result.put("can_claim", assessment == null && !reportResolved);
            result.put("can_assess", isClaimedByMe && assessment.get("locked_at") == null && !reportResolved);

            return result;

        } catch (HttpError e) {
            throw e;
        } catch (PostgrestException e) {
            log.error("[clinical-review/getCaseDetail] Lỗi gọi DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lấy thông tin ca khiếu nại");
        }
    }

    /**
     * Dược sĩ nhận một ca khiếu nại để thẩm định (Claim) (AC4)
     */
    public Map<String, Object> claimCase(String reviewerId, String reportId) {
        validateUuid(reportId, "Mã khiếu nại");

        try {
            // 1. Kiểm tra report và xung đột lợi ích
            List<Map<String, Object>> reports = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/reports")
                            .queryParam("id", "eq." + reportId)
                            .queryParam("select", "id,topic,category,queue,status,session:consultation_sessions!reports_session_id_fkey(pharmacist_id)")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (reports == null || reports.isEmpty()) {
                throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy khiếu nại");
            }

            Map<String, Object> report = reports.get(0);
            ensureClinicalTopic(report);

            String targetPharmacistId = extractPharmacistId(report);
            if (reviewerId != null && reviewerId.equals(targetPharmacistId)) {
                throw new HttpError(HttpStatus.FORBIDDEN, "Conflict of interest: cannot review own consultation");
            }

            if ("RESOLVED".equalsIgnoreCase((String) report.get("status"))) {
                throw HttpError.badRequest("Không thể nhận ca khiếu nại đã giải quyết");
            }

            // 2. Kiểm tra xem đã có ai nhận chưa
            List<Map<String, Object>> assessments = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/report_assessments")
                            .queryParam("report_id", "eq." + reportId)
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (assessments != null && !assessments.isEmpty()) {
                Map<String, Object> existing = assessments.get(0);
                if (reviewerId.equals(existing.get("reviewer_id"))) {
                    return Map.of("status", "CLAIMED", "report_id", reportId, "message", "Ca đã được bạn nhận trước đó");
                }
                throw new HttpError(HttpStatus.CONFLICT, "Ca khiếu nại đã được nhận bởi dược sĩ khác");
            }

            // 3. Tạo mới record assessment với status CLAIMED
            Map<String, Object> newAssessment = new HashMap<>();
            newAssessment.put("report_id", reportId);
            newAssessment.put("reviewer_id", reviewerId);
            newAssessment.put("status", "CLAIMED");

            supabase.asAdmin().post()
                    .uri(u -> u.path("/rest/v1/report_assessments").build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(newAssessment)
                    .retrieve()
                    .toBodilessEntity();

            // Cập nhật trạng thái report sang IN_PROGRESS nếu đang OPEN
            if ("OPEN".equalsIgnoreCase((String) report.get("status"))) {
                supabase.asAdmin().patch()
                        .uri(u -> u.path("/rest/v1/reports").queryParam("id", "eq." + reportId).build())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("status", "IN_PROGRESS"))
                        .retrieve()
                        .toBodilessEntity();
            }

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("status", "CLAIMED");
            res.put("report_id", reportId);
            return res;

        } catch (HttpError e) {
            throw e;
        } catch (PostgrestException e) {
            if (UNIQUE_VIOLATION.equals(e.getCode())) {
                throw new HttpError(HttpStatus.CONFLICT, "Ca khiếu nại đã được nhận bởi dược sĩ khác");
            }
            log.error("[clinical-review/claimCase] Lỗi gọi DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể nhận ca khiếu nại");
        }
    }

    /**
     * Nộp kết quả đánh giá chuyên môn (Assessment Form) (AC4, AC5)
     */
    public Map<String, Object> submitAssessment(String reviewerId, String reportId, ClinicalAssessmentRequest req) {
        validateUuid(reportId, "Mã khiếu nại");

        if (req == null || req.finding() == null || !VALID_FINDINGS.contains(req.finding().trim().toUpperCase(Locale.ROOT))) {
            throw HttpError.badRequest("finding phải là một trong: " + String.join(", ", VALID_FINDINGS));
        }
        if (req.rationale() == null || req.rationale().trim().isBlank()) {
            throw HttpError.badRequest("rationale is required");
        }

        String finding = req.finding().trim().toUpperCase(Locale.ROOT);
        String rationale = req.rationale().trim();

        try {
            // 1. Kiểm tra assessment đã nhận kèm trạng thái report
            List<Map<String, Object>> assessments = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/report_assessments")
                            .queryParam("report_id", "eq." + reportId)
                            .queryParam("select", "id,report_id,reviewer_id,finding,status,locked_at,"
                                    + "report:reports!report_assessments_report_id_fkey(id,status,topic,category,queue,target_pharmacist_id,reporter_id,session:consultation_sessions!reports_session_id_fkey(pharmacist_id))")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (assessments == null || assessments.isEmpty()) {
                throw HttpError.badRequest("Ca khiếu nại chưa được nhận thẩm định");
            }

            Map<String, Object> assessment = assessments.get(0);
            Map<String, Object> embeddedReport = asMap(assessment.get("report"));
            verifyAssignedReviewerScopeAndConflict(reviewerId, assessment, embeddedReport);

            if (!reviewerId.equals(assessment.get("reviewer_id"))) {
                throw new HttpError(HttpStatus.FORBIDDEN, "Chỉ dược sĩ đã nhận ca mới được nộp đánh giá");
            }

            String reportStatus = embeddedReport != null ? (String) embeddedReport.get("status") : null;
            if (assessment.get("locked_at") != null || "RESOLVED".equalsIgnoreCase(reportStatus)) {
                throw new HttpError(HttpStatus.CONFLICT, "Đánh giá đã bị khóa sau khi Admin ra quyết định");
            }

            // 2. Cập nhật kết quả assessment
            Map<String, Object> updateAss = new HashMap<>();
            updateAss.put("finding", finding);
            updateAss.put("rationale", rationale);
            updateAss.put("status", "COMPLETED");
            updateAss.put("completed_at", Instant.now().toString());

            supabase.asAdmin().patch()
                    .uri(u -> u.path("/rest/v1/report_assessments").queryParam("report_id", "eq." + reportId).build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(updateAss)
                    .retrieve()
                    .toBodilessEntity();

            // 3. AC5: Nếu finding là UNSAFE -> Đẩy priority lên HIGH và cảnh báo Admin
            if ("UNSAFE".equals(finding)) {
                supabase.asAdmin().patch()
                        .uri(u -> u.path("/rest/v1/reports").queryParam("id", "eq." + reportId).build())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("priority", "HIGH"))
                        .retrieve()
                        .toBodilessEntity();
                log.warn("[clinical-review/UNSAFE] Ca khiếu nại {} được đánh giá UNSAFE bởi reviewer {}", reportId, reviewerId);
            }

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("status", "COMPLETED");
            res.put("finding", finding);
            res.put("report_id", reportId);
            return res;

        } catch (HttpError e) {
            throw e;
        } catch (PostgrestException e) {
            if ("PT409".equals(e.getCode())) throw new HttpError(HttpStatus.CONFLICT, e.getMessage());
            log.error("[clinical-review/submitAssessment] Lỗi gọi DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lưu kết quả thẩm định");
        }
    }

    /**
     * Dược sĩ đề nghị Admin hỏi thêm thông tin (AC6)
     */
    public Map<String, Object> requestMoreInfo(String reviewerId, String reportId, RequestInfoRequest req) {
        validateUuid(reportId, "Mã khiếu nại");

        if (req == null || req.notes() == null || req.notes().trim().isBlank()) {
            throw HttpError.badRequest("notes is required");
        }

        String notes = req.notes().trim();

        try {
            List<Map<String, Object>> assessments = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/report_assessments")
                            .queryParam("report_id", "eq." + reportId)
                            .queryParam("select", "id,report_id,reviewer_id,status,locked_at,"
                                    + "report:reports!report_assessments_report_id_fkey(id,status,topic,category,queue,target_pharmacist_id,reporter_id,session:consultation_sessions!reports_session_id_fkey(pharmacist_id))")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (assessments == null || assessments.isEmpty()) {
                throw HttpError.badRequest("Ca khiếu nại chưa được nhận thẩm định");
            }

            Map<String, Object> assessment = assessments.get(0);
            Map<String, Object> embeddedReport = asMap(assessment.get("report"));
            verifyAssignedReviewerScopeAndConflict(reviewerId, assessment, embeddedReport);

            if (!reviewerId.equals(assessment.get("reviewer_id"))) {
                throw new HttpError(HttpStatus.FORBIDDEN, "Chỉ dược sĩ đã nhận ca mới được gửi yêu cầu");
            }

            String reportStatus = embeddedReport != null ? (String) embeddedReport.get("status") : null;
            if (assessment.get("locked_at") != null || "RESOLVED".equalsIgnoreCase(reportStatus)) {
                throw new HttpError(HttpStatus.CONFLICT, "Ca khiếu nại đã kết thúc");
            }

            supabase.asAdmin().patch()
                    .uri(u -> u.path("/rest/v1/report_assessments").queryParam("report_id", "eq." + reportId).build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("request_info_notes", notes))
                    .retrieve()
                    .toBodilessEntity();

            log.info("[clinical-review/requestInfo] Reviewer {} yêu cầu hỏi thêm cho ca {}: {}", reviewerId, reportId, notes);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("status", "REQUESTED");
            res.put("notes", notes);
            res.put("report_id", reportId);
            return res;

        } catch (HttpError e) {
            throw e;
        } catch (PostgrestException e) {
            if ("PT409".equals(e.getCode())) throw new HttpError(HttpStatus.CONFLICT, e.getMessage());
            log.error("[clinical-review/requestMoreInfo] Lỗi gọi DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể gửi yêu cầu hỏi thêm");
        }
    }

    private static boolean isExcludedFromClinicalReview(Map<String, Object> report) {
        Object categoryObj = report.get("category");
        if (categoryObj != null && "SAFETY".equalsIgnoreCase(categoryObj.toString())) {
            return true;
        }
        Object queueObj = report.get("queue");
        if (queueObj != null && "SAFETY".equalsIgnoreCase(queueObj.toString())) {
            return true;
        }
        if (queueObj != null && !queueObj.toString().isBlank() && !"CLINICAL".equalsIgnoreCase(queueObj.toString())) {
            return true;
        }
        return false;
    }

    private static void verifyAssignedReviewerScopeAndConflict(
            String reviewerId, Map<String, Object> assessment, Map<String, Object> embeddedReport) {
        if (embeddedReport == null) {
            return;
        }
        boolean assignedToCaller = reviewerId != null && reviewerId.equals(assessment.get("reviewer_id"));
        if (assignedToCaller) {
            if (!ReportRoutingService.isClinicalReviewScope(embeddedReport)) {
                throw new HttpError(HttpStatus.FORBIDDEN, "Khiếu nại này không thuộc hàng chờ thẩm định chuyên môn");
            }
        } else {
            ensureClinicalTopic(embeddedReport);
        }
        String targetPharmacistId = extractPharmacistId(embeddedReport);
        String reporterId = embeddedReport.get("reporter_id") != null
                ? embeddedReport.get("reporter_id").toString() : null;
        if (reviewerId != null && (reviewerId.equals(targetPharmacistId) || reviewerId.equals(reporterId))) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Conflict of interest: cannot review own consultation");
        }
    }

    private static void ensureClinicalTopic(Map<String, Object> report) {
        if (isExcludedFromClinicalReview(report)) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Khiếu nại này không thuộc hàng chờ thẩm định chuyên môn");
        }
        Object topicObj = report.get("topic");
        if (topicObj != null && !"CONSULTATION".equalsIgnoreCase(topicObj.toString())) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Khiếu nại này không thuộc hàng chờ thẩm định chuyên môn");
        }
    }

    private static String extractPharmacistId(Map<String, Object> report) {
        Object direct = report.get("target_pharmacist_id");
        if (direct != null && !direct.toString().isBlank()) {
            return direct.toString();
        }
        Map<String, Object> sm = asMap(report.get("session"));
        if (sm != null) {
            Object pid = sm.get("pharmacist_id");
            return pid != null ? pid.toString() : null;
        }
        return null;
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

    private static List<Map<String, Object>> sanitizeAttachments(Object rawAttachments) {
        if (!(rawAttachments instanceof List<?> list)) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> sanitized = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (elem instanceof Map<?, ?> m) {
                Map<String, Object> clean = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : m.entrySet()) {
                    String key = String.valueOf(entry.getKey());
                    if (!PII_ATTACHMENT_KEYS.contains(key.toLowerCase(Locale.ROOT))) {
                        clean.put(key, entry.getValue());
                    }
                }
                sanitized.add(clean);
            }
        }
        return sanitized;
    }

    private static Long calculateDuration(Object startObj, Object endObj) {
        if (startObj instanceof String s && endObj instanceof String e) {
            try {
                Instant start = Instant.parse(s);
                Instant end = Instant.parse(e);
                return Duration.between(start, end).toSeconds();
            } catch (Exception ignored) {}
        }
        return null;
    }

    private static void validateUuid(String id, String fieldName) {
        if (id == null || !UUID_PATTERN.matcher(id).matches()) {
            throw HttpError.badRequest(fieldName + " phải là UUID hợp lệ");
        }
    }
}
