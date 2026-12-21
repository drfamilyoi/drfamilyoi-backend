package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Complaint categories & routing queues: định tuyến khiếu nại mới theo (sender_role, category),
 * nhận/bỏ nhận/chuyển giao ca, phân loại lại, quy tắc định tuyến và lịch sử sự kiện (report_events).
 * Migration: docs/sql/09_report_routing.sql.
 */
@Service
public class ReportRoutingService {

    private static final Logger log = LoggerFactory.getLogger(ReportRoutingService.class);

    public static final String ROLE_PATIENT = "PATIENT";
    public static final String ROLE_PHARMACIST = "PHARMACIST";

    public static final String QUEUE_SAFETY = "SAFETY";
    public static final String QUEUE_SUPPORT = "SUPPORT";
    public static final String PRIORITY_HIGH = "HIGH";
    public static final String PRIORITY_NORMAL = "NORMAL";
    public static final String CATEGORY_SAFETY = "SAFETY";

    public static final String EVENT_ROUTED = "ROUTED";
    public static final String EVENT_CLAIMED = "CLAIMED";
    public static final String EVENT_UNASSIGNED = "UNASSIGNED";
    public static final String EVENT_REASSIGNED = "REASSIGNED";
    public static final String EVENT_RECLASSIFIED = "RECLASSIFIED";
    public static final String EVENT_REVIEWER_ASSIGNED = "REVIEWER_ASSIGNED";
    public static final String EVENT_REVIEWER_UNASSIGNED = "REVIEWER_UNASSIGNED";

    public static final String SAFETY_NOTIFICATION_TYPE = "SAFETY_REPORT_ALERT";
    public static final String CLINICAL_REVIEW_ASSIGNED_NOTIFICATION_TYPE = "CLINICAL_REVIEW_ASSIGNED";

    private static final String UNIQUE_VIOLATION = "23505";
    private static final Set<String> CLINICAL_SCOPE_CATEGORIES = Set.of(
            "CONSULTATION_QUALITY", "PHARMACIST_CONDUCT", "SAFETY");
    private static final Set<String> CLOSED_REPORT_STATUSES = Set.of("RESOLVED", "DISMISSED");

    public static final int MIN_REASON_LENGTH = 10;
    public static final int MAX_REASON_LENGTH = 500;

    public static final Set<String> PATIENT_CATEGORIES = Set.of(
            "CONSULTATION_QUALITY", "PHARMACIST_CONDUCT", "SAFETY", "PAYMENT", "TECHNICAL", "OTHER");
    public static final Set<String> PHARMACIST_CATEGORIES = Set.of(
            "PAYOUT", "PATIENT_CONDUCT", "SAFETY", "TECHNICAL", "OTHER");
    public static final Set<String> ALL_CATEGORIES = Set.of(
            "CONSULTATION_QUALITY", "PHARMACIST_CONDUCT", "PATIENT_CONDUCT", "SAFETY",
            "PAYMENT", "PAYOUT", "TECHNICAL", "OTHER");
    public static final Set<String> VALID_QUEUES = Set.of("CLINICAL", "FINANCE", "SAFETY", "SUPPORT");
    public static final Set<String> VALID_PRIORITIES = Set.of("HIGH", "NORMAL", "LOW");
    public static final Set<String> VALID_SENDER_ROLES = Set.of(ROLE_PATIENT, ROLE_PHARMACIST);

    private static final Map<String, String> CATEGORY_LABELS = Map.of(
            "CONSULTATION_QUALITY", "Chất lượng tư vấn",
            "PHARMACIST_CONDUCT", "Thái độ / ứng xử của dược sĩ",
            "PATIENT_CONDUCT", "Thái độ / ứng xử của bệnh nhân",
            "SAFETY", "An toàn dùng thuốc / Khẩn cấp",
            "PAYMENT", "Thanh toán / Hoàn tiền",
            "PAYOUT", "Đối soát / Thu nhập dược sĩ",
            "TECHNICAL", "Lỗi kỹ thuật",
            "OTHER", "Khác"
    );

    /** Trường nội bộ không bao giờ trả cho người gửi khiếu nại (AC8), cả snake_case lẫn camelCase. */
    private static final Set<String> INTERNAL_REPORT_FIELDS = Set.of(
            "queue", "priority",
            "assigned_to", "assignedTo",
            "admin_notes", "adminNotes",
            "target_pharmacist_id", "targetPharmacistId",
            "events", "report_events", "reporterToken",
            "sla", "sla_deadline", "slaDeadline", "sla_remaining", "slaRemaining"
    );

    private static final String REPORT_SELECT =
            "id,reference,reporter_id,session_id,topic,category,queue,priority,status,assigned_to,target_pharmacist_id,"
                    + "reporter:users!reports_reporter_id_fkey(id,role),"
                    + "session:consultation_sessions!reports_session_id_fkey(id,pharmacist_id)";
    private static final String RULE_SELECT = "id,sender_role,category,queue,default_priority,updated_by,updated_at";

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS =
            new ParameterizedTypeReference<>() {};

    private final SupabaseClients supabase;
    private final PharmacistService pharmacists;
    private final Inbox inbox;
    private final FcmClient fcm;

    public ReportRoutingService(SupabaseClients supabase, PharmacistService pharmacists, Inbox inbox) {
        this(supabase, pharmacists, inbox, null);
    }

    @Autowired
    public ReportRoutingService(SupabaseClients supabase, PharmacistService pharmacists,
                                @Autowired(required = false) Inbox inbox,
                                @Autowired(required = false) FcmClient fcm) {
        this.supabase = supabase;
        this.pharmacists = pharmacists;
        this.inbox = inbox;
        this.fcm = fcm;
    }

    public record RoutingDecision(String senderRole, String category, String legacyTopic,
                                  String queue, String priority, String targetPharmacistId) {}

    public record RoutingRuleEntry(String queue, String priority) {}

    // =========================================================================
    // Ánh xạ tĩnh (nguồn duy nhất, dùng chung cho tạo / reclassify / backfill)
    // =========================================================================

    public static String categoryLabel(String category) {
        if (category == null || category.isBlank()) {
            return null;
        }
        return CATEGORY_LABELS.getOrDefault(category.trim().toUpperCase(Locale.ROOT), category);
    }

    /**
     * category -> topic cũ, để RPC submit_report và các luồng còn đọc {@code topic}
     * (Clinical Reviewer, cờ khiếu nại lặp) giữ nguyên hành vi.
     */
    public static String toLegacyTopic(String category) {
        if (category == null) {
            return "OTHER";
        }
        return switch (category) {
            case "CONSULTATION_QUALITY", "PHARMACIST_CONDUCT", "PATIENT_CONDUCT", "SAFETY" -> "CONSULTATION";
            case "PAYMENT", "PAYOUT" -> "PAYMENT";
            case "TECHNICAL" -> "TECHNICAL";
            default -> "OTHER";
        };
    }

    /** topic cũ -> category theo vai trò người gửi (client cũ chưa gửi category; khớp với phần backfill trong 09). */
    static String legacyTopicToCategory(String topic, String senderRole) {
        if (topic == null || topic.isBlank()) {
            return null;
        }
        boolean pharmacist = ROLE_PHARMACIST.equals(senderRole);
        return switch (topic.trim().toUpperCase(Locale.ROOT)) {
            case "CONSULTATION" -> pharmacist ? "PATIENT_CONDUCT" : "CONSULTATION_QUALITY";
            case "PAYMENT" -> pharmacist ? "PAYOUT" : "PAYMENT";
            case "TECHNICAL" -> "TECHNICAL";
            case "OTHER" -> "OTHER";
            default -> null;
        };
    }

    private static String normalizeSenderRole(Object raw) {
        if (raw == null) {
            return null;
        }
        String r = raw.toString().trim().toUpperCase(Locale.ROOT);
        return VALID_SENDER_ROLES.contains(r) ? r : null;
    }

    // =========================================================================
    // Tạo khiếu nại
    // =========================================================================

    /** sender_role lấy từ JWT (app_metadata.role / role), fallback bảng users; không bao giờ nhận từ client. */
    public String resolveSenderRole(Jwt jwt, String actorId) {
        if (jwt != null) {
            Map<String, Object> appMeta = jwt.getClaimAsMap("app_metadata");
            String role = normalizeSenderRole(appMeta != null ? appMeta.get("role") : null);
            if (role == null) {
                role = normalizeSenderRole(jwt.getClaimAsString("role"));
            }
            if (role != null) {
                return role;
            }
        }
        return fetchUserRole(actorId);
    }

    private String fetchUserRole(String userId) {
        if (userId == null || !UUID_PATTERN.matcher(userId).matches()) {
            return ROLE_PATIENT;
        }
        try {
            List<Map<String, Object>> users = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("id", "eq." + userId)
                            .queryParam("select", "id,role")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (users != null && !users.isEmpty()) {
                String role = normalizeSenderRole(users.get(0).get("role"));
                if (role != null) {
                    return role;
                }
            }
        } catch (Exception e) {
            log.warn("[report-routing/fetchUserRole] Không thể tra cứu role cho user {}: {}", userId, e.getMessage());
        }
        return ROLE_PATIENT;
    }

    /** category phải thuộc whitelist của senderRole; không có category thì suy từ topic cũ. Sai -> 400. */
    public String validateCategoryForRole(String senderRole, String rawCategory, String rawTopic) {
        String role = ROLE_PHARMACIST.equals(senderRole) ? ROLE_PHARMACIST : ROLE_PATIENT;
        Set<String> allowed = ROLE_PHARMACIST.equals(role) ? PHARMACIST_CATEGORIES : PATIENT_CATEGORIES;

        String candidate = (rawCategory != null && !rawCategory.isBlank())
                ? rawCategory.trim().toUpperCase(Locale.ROOT)
                : legacyTopicToCategory(rawTopic, role);

        if (candidate == null || !allowed.contains(candidate)) {
            throw HttpError.badRequest("category không hợp lệ cho vai trò " + role
                    + " (cho phép: " + String.join(", ", allowed) + ")");
        }
        return candidate;
    }

    /**
     * Trước khi gọi submit_report: xác định sender_role, kiểm tra category, kiểm tra session thuộc người gửi,
     * suy ra target_pharmacist_id và tra quy tắc định tuyến.
     */
    public RoutingDecision prepareRouting(Jwt jwt, String actorId, String rawTopic, String rawCategory, String sessionId) {
        String senderRole = resolveSenderRole(jwt, actorId);
        String category = validateCategoryForRole(senderRole, rawCategory, rawTopic);

        String targetPharmacistId = null;
        if (sessionId != null && !sessionId.isBlank()) {
            Map<String, Object> session = fetchConsultationSession(sessionId.trim());
            if (session == null) {
                throw new HttpError(HttpStatus.NOT_FOUND, "not found: consultation session");
            }
            String patientId = asString(session.get("patient_id"));
            String pharmacistId = asString(session.get("pharmacist_id"));
            if (actorId == null || !(actorId.equalsIgnoreCase(patientId) || actorId.equalsIgnoreCase(pharmacistId))) {
                throw HttpError.badRequest("Phiên tư vấn không thuộc về người gửi khiếu nại");
            }
            // Dược sĩ gửi khiếu nại: không gán người bị khiếu nại là chính họ.
            if (!ROLE_PHARMACIST.equals(senderRole) && !actorId.equalsIgnoreCase(pharmacistId)) {
                targetPharmacistId = pharmacistId;
            }
        }

        RoutingRuleEntry rule = resolveRule(senderRole, category);
        return new RoutingDecision(senderRole, category, toLegacyTopic(category),
                rule.queue(), rule.priority(), targetPharmacistId);
    }

    /**
     * Sau khi submit_report đã lưu: ghi category/queue/priority/target_pharmacist_id, sự kiện ROUTED,
     * thông báo Admin nếu SAFETY, rồi trả response đã lọc trường nội bộ.
     * Report đã được tạo nên lỗi ở bước này chỉ log, không trả 5xx (tránh client gửi lại tạo trùng).
     */
    public JsonNode finalizeSubmittedReport(RoutingDecision decision, JsonNode createdReport) {
        String reportId = createdReport != null ? createdReport.path("id").asString("") : "";
        if (UUID_PATTERN.matcher(reportId).matches()) {
            Map<String, Object> patchBody = new LinkedHashMap<>();
            patchBody.put("category", decision.category());
            patchBody.put("queue", decision.queue());
            patchBody.put("priority", decision.priority());
            patchBody.put("target_pharmacist_id", decision.targetPharmacistId());
            try {
                patchReport(reportId, patchBody);
            } catch (RestClientResponseException e) {
                log.error("[report-routing/finalize] Không lưu được phân luồng cho report {}: {}", reportId, e.getMessage());
            }

            recordEvent(reportId, EVENT_ROUTED, null, null, decision.queue() + ":" + decision.priority(), null);
            if (CATEGORY_SAFETY.equals(decision.category())) {
                notifyAdminsSafetyReport(reportId, createdReport.path("reference").asString(""));
            }
        }
        return sanitizeSenderReportNode(createdReport, decision.category());
    }

    /** "My reports": gắn category/nhãn hiện tại (kể cả sau reclassify) và bỏ trường nội bộ (AC8). */
    public JsonNode sanitizeMyReports(String actorId, JsonNode rawNode) {
        if (rawNode == null) {
            return null;
        }
        Map<String, String> categoryById = fetchCategoriesForReporter(actorId);
        if (rawNode instanceof ArrayNode array) {
            return sanitizeArray(array, categoryById);
        }
        if (rawNode instanceof ObjectNode obj) {
            if (obj.get("items") instanceof ArrayNode items) {
                ObjectNode copy = obj.deepCopy();
                copy.set("items", sanitizeArray(items, categoryById));
                return copy;
            }
            return sanitizeSenderReportNode(obj, categoryById.get(obj.path("id").asString("")));
        }
        return rawNode;
    }

    private ArrayNode sanitizeArray(ArrayNode source, Map<String, String> categoryById) {
        ArrayNode out = source.arrayNode();
        for (JsonNode item : source) {
            out.add(sanitizeSenderReportNode(item, categoryById.get(item.path("id").asString(""))));
        }
        return out;
    }

    /**
     * Bỏ trường nội bộ. Ca cũ chưa có category (chưa backfill) thì không tự đoán nhãn.
     */
    JsonNode sanitizeSenderReportNode(JsonNode node, String category) {
        if (!(node instanceof ObjectNode orig)) {
            return node;
        }
        ObjectNode clean = orig.deepCopy();
        clean.remove(INTERNAL_REPORT_FIELDS);
        String effective = (category != null && !category.isBlank()) ? category : clean.path("category").asString("");
        if (!effective.isBlank()) {
            clean.put("category", effective);
            clean.put("categoryLabel", categoryLabel(effective));
        }
        return clean;
    }

    // =========================================================================
    // Phân công (Admin)
    // =========================================================================

    /**
     * Claim ATOMIC: PATCH ... WHERE id = :id AND assigned_to IS NULL, đọc lại dòng bị ảnh hưởng.
     * Hai request đồng thời: chỉ một nhận được dòng, request kia nhận [] -> 409.
     */
    public Map<String, Object> claimReport(String adminId, String reportId) {
        validateUuid(reportId, "Mã khiếu nại");
        try {
            Map<String, Object> existing = fetchReportOrThrow(reportId);
            List<Map<String, Object>> updated = conditionalAssign(reportId, "is.null", adminId);
            if (updated.isEmpty()) {
                throw new HttpError(HttpStatus.CONFLICT, "Ca khiếu nại đã có người nhận");
            }
            recordEvent(reportId, EVENT_CLAIMED, adminId, null, adminId, null);
            log.info("[report-routing/audit] action=REPORT_CLAIMED reportId={} actor={}", reportId, adminId);

            Map<String, Object> row = updated.get(0);
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("id", reportId);
            res.put("reference", existing.get("reference"));
            res.put("status", row.getOrDefault("status", existing.get("status")));
            res.put("assigned_to", adminId);
            res.put("queue", row.getOrDefault("queue", existing.get("queue")));
            res.put("priority", row.getOrDefault("priority", existing.get("priority")));
            return res;
        } catch (RestClientResponseException e) {
            log.error("[report-routing/claimReport] report {}: {}", reportId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể nhận xử lý khiếu nại");
        }
    }

    /** Bỏ nhận: cập nhật có điều kiện theo người đang phụ trách để không ghi đè một claim/reassign đồng thời. */
    public Map<String, Object> unassignReport(String adminId, String reportId) {
        validateUuid(reportId, "Mã khiếu nại");
        try {
            Map<String, Object> existing = fetchReportOrThrow(reportId);
            String currentAssignee = asString(existing.get("assigned_to"));
            if (currentAssignee == null || currentAssignee.isBlank()) {
                throw new HttpError(HttpStatus.CONFLICT, "Ca khiếu nại hiện chưa có người phụ trách");
            }
            if (conditionalAssign(reportId, "eq." + currentAssignee, null).isEmpty()) {
                throw new HttpError(HttpStatus.CONFLICT, "Người phụ trách ca khiếu nại vừa thay đổi, vui lòng tải lại");
            }
            recordEvent(reportId, EVENT_UNASSIGNED, adminId, currentAssignee, null, null);
            log.info("[report-routing/audit] action=REPORT_UNASSIGNED reportId={} actor={} from={}",
                    reportId, adminId, currentAssignee);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("id", reportId);
            res.put("reference", existing.get("reference"));
            res.put("status", existing.get("status"));
            res.put("assigned_to", null);
            res.put("previous_assigned_to", currentAssignee);
            return res;
        } catch (RestClientResponseException e) {
            log.error("[report-routing/unassignReport] report {}: {}", reportId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể bỏ nhận khiếu nại");
        }
    }

    /** Chuyển giao cho Admin khác; assigneeId phải là Admin hợp lệ (kiểm tra ở server). */
    public Map<String, Object> reassignReport(String adminId, String reportId, String assigneeId) {
        validateUuid(reportId, "Mã khiếu nại");
        String target = assigneeId == null ? null : assigneeId.trim();
        validateUuid(target, "assigneeId");
        if (!pharmacists.isAdmin(target)) {
            throw HttpError.badRequest("assigneeId phải là tài khoản Admin hợp lệ");
        }
        try {
            Map<String, Object> existing = fetchReportOrThrow(reportId);
            String previous = asString(existing.get("assigned_to"));
            String guard = (previous == null || previous.isBlank()) ? "is.null" : "eq." + previous;
            if (conditionalAssign(reportId, guard, target).isEmpty()) {
                throw new HttpError(HttpStatus.CONFLICT, "Người phụ trách ca khiếu nại vừa thay đổi, vui lòng tải lại");
            }
            recordEvent(reportId, EVENT_REASSIGNED, adminId, previous, target, null);
            log.info("[report-routing/audit] action=REPORT_REASSIGNED reportId={} actor={} from={} to={}",
                    reportId, adminId, previous, target);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("id", reportId);
            res.put("reference", existing.get("reference"));
            res.put("status", existing.get("status"));
            res.put("from_assigned_to", previous);
            res.put("assigned_to", target);
            return res;
        } catch (RestClientResponseException e) {
            log.error("[report-routing/reassignReport] report {}: {}", reportId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể chuyển giao khiếu nại");
        }
    }

    /**
     * Phân loại lại: reason 10..500 ký tự sau trim; category thuộc whitelist theo sender_role của người gửi gốc;
     * tính lại queue/priority theo quy tắc hiện hành; ghi RECLASSIFIED (cũ -> mới), không xoá lịch sử.
     */
    public Map<String, Object> reclassifyReport(String adminId, String reportId, String rawCategory, String rawReason) {
        validateUuid(reportId, "Mã khiếu nại");
        String reason = rawReason == null ? "" : rawReason.trim();
        if (reason.length() < MIN_REASON_LENGTH || reason.length() > MAX_REASON_LENGTH) {
            throw HttpError.badRequest("Lý do phân loại lại (reason) phải từ 10 đến 500 ký tự sau khi cắt khoảng trắng");
        }
        if (rawCategory == null || rawCategory.isBlank()) {
            throw HttpError.badRequest("category là bắt buộc");
        }
        try {
            Map<String, Object> existing = fetchReportOrThrow(reportId);
            String senderRole = reporterRole(existing);
            String newCategory = validateCategoryForRole(senderRole, rawCategory, null);
            String oldCategory = asString(existing.get("category"));

            RoutingRuleEntry rule = resolveRule(senderRole, newCategory);
            Map<String, Object> patchBody = new LinkedHashMap<>();
            patchBody.put("category", newCategory);
            patchBody.put("queue", rule.queue());
            patchBody.put("priority", rule.priority());
            patchBody.put("topic", toLegacyTopic(newCategory));
            patchReport(reportId, patchBody);

            recordEvent(reportId, EVENT_RECLASSIFIED, adminId, oldCategory, newCategory, reason);
            log.info("[report-routing/audit] action=REPORT_RECLASSIFIED reportId={} actor={} from={} to={} queue={} priority={}",
                    reportId, adminId, oldCategory, newCategory, rule.queue(), rule.priority());

            if (CATEGORY_SAFETY.equals(newCategory) && !CATEGORY_SAFETY.equals(oldCategory)) {
                notifyAdminsSafetyReport(reportId, asString(existing.get("reference")));
            }

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("id", reportId);
            res.put("reference", existing.get("reference"));
            res.put("previous_category", oldCategory);
            res.put("category", newCategory);
            res.put("category_label", categoryLabel(newCategory));
            res.put("queue", rule.queue());
            res.put("priority", rule.priority());
            res.put("reason", reason);
            return res;
        } catch (RestClientResponseException e) {
            log.error("[report-routing/reclassifyReport] report {}: {}", reportId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể phân loại lại khiếu nại");
        }
    }

    // =========================================================================
    // Phân công Dược sĩ kiểm duyệt viên (Clinical Reviewer) cho khiếu nại
    // =========================================================================

    public static boolean isClinicalReviewScope(Map<String, Object> report) {
        if (report == null) {
            return false;
        }
        String queue = upper(asString(report.get("queue")));
        if (queue != null && !queue.isBlank()) {
            return "CLINICAL".equals(queue) || "SAFETY".equals(queue);
        }
        String topic = upper(asString(report.get("topic")));
        String category = upper(asString(report.get("category")));
        return "CONSULTATION".equals(topic)
                || (category != null && CLINICAL_SCOPE_CATEGORIES.contains(category));
    }

    /**
     * Admin phân công / đổi Dược sĩ kiểm duyệt viên (Clinical Reviewer) cho ca tuyến chuyên môn.
     * Không ghi đè {@code reports.assigned_to}.
     */
    public void assignReviewer(String adminId, String reportId, String rawReviewerId) {
        validateUuid(reportId, "Mã khiếu nại");
        String reviewerId = rawReviewerId == null ? null : rawReviewerId.trim();
        validateUuid(reviewerId, "reviewerId");

        try {
            Map<String, Object> existing = fetchReportOrThrow(reportId);
            if (!isClinicalReviewScope(existing)) {
                throw HttpError.badRequest(
                        "Chỉ có thể phân công kiểm duyệt viên cho khiếu nại thuộc tuyến chuyên môn (CLINICAL, SAFETY hoặc CONSULTATION)");
            }

            String reportStatus = upper(asString(existing.get("status")));
            if (reportStatus != null && CLOSED_REPORT_STATUSES.contains(reportStatus)) {
                throw new HttpError(HttpStatus.CONFLICT,
                        "Không thể phân công kiểm duyệt viên cho khiếu nại đã đóng (" + reportStatus + ")");
            }

            Map<String, Object> reviewerInfo = fetchValidClinicalReviewer(reviewerId);

            String targetPharmacistId = extractTargetPharmacistId(existing);
            if (targetPharmacistId != null && reviewerId.equalsIgnoreCase(targetPharmacistId)) {
                throw HttpError.badRequest(
                        "Xung đột lợi ích: không thể phân công dược sĩ bị phản ánh thẩm định chính ca khiếu nại của mình");
            }
            String reporterId = asString(existing.get("reporter_id"));
            if (reporterId != null && reviewerId.equalsIgnoreCase(reporterId)) {
                throw HttpError.badRequest(
                        "Xung đột lợi ích: không thể phân công người gửi khiếu nại làm kiểm duyệt viên");
            }

            Map<String, Object> existingAssessment = fetchAssessmentByReportId(reportId);
            String oldReviewerId = null;
            String nowIso = Instant.now().toString();

            if (existingAssessment != null) {
                String assStatus = upper(asString(existingAssessment.get("status")));
                if ("COMPLETED".equals(assStatus) || existingAssessment.get("locked_at") != null) {
                    throw new HttpError(HttpStatus.CONFLICT, "Ca khiếu nại đã được hoàn tất thẩm định chuyên môn");
                }
                oldReviewerId = asString(existingAssessment.get("reviewer_id"));
                if (reviewerId.equalsIgnoreCase(oldReviewerId)) {
                    log.info("[report-routing/audit] action=REVIEWER_ASSIGN_IDEMPOTENT reportId={} reviewerId={}",
                            reportId, reviewerId);
                    return;
                }

                String assId = asString(existingAssessment.get("id"));
                final String previousReviewerId = oldReviewerId;
                Map<String, Object> patchBody = new LinkedHashMap<>();
                patchBody.put("reviewer_id", reviewerId);
                patchBody.put("status", "CLAIMED");
                patchBody.put("created_at", nowIso);

                List<Map<String, Object>> patched = supabase.asAdmin().patch()
                        .uri(u -> {
                            u.path("/rest/v1/report_assessments")
                                    .queryParam("id", "eq." + assId)
                                    .queryParam("status", "eq.CLAIMED")
                                    .queryParam("locked_at", "is.null")
                                    .queryParam("select", "id,report_id,reviewer_id,status,created_at");
                            if (previousReviewerId != null) {
                                u.queryParam("reviewer_id", "eq." + previousReviewerId);
                            }
                            return u.build();
                        })
                        .header("Prefer", "return=representation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(patchBody)
                        .retrieve()
                        .body(ROWS);

                if (patched == null || patched.isEmpty()) {
                    throw new HttpError(HttpStatus.CONFLICT,
                            "Trạng thái thẩm định vừa thay đổi, vui lòng tải lại");
                }
            } else {
                Map<String, Object> createBody = new LinkedHashMap<>();
                createBody.put("report_id", reportId);
                createBody.put("reviewer_id", reviewerId);
                createBody.put("status", "CLAIMED");
                createBody.put("created_at", nowIso);

                try {
                    supabase.asAdmin().post()
                            .uri(u -> u.path("/rest/v1/report_assessments").build())
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(createBody)
                            .retrieve()
                            .toBodilessEntity();
                } catch (PostgrestException e) {
                    if (UNIQUE_VIOLATION.equals(e.getCode())) {
                        Map<String, Object> raceAss = fetchAssessmentByReportId(reportId);
                        if (raceAss != null) {
                            String raceStatus = upper(asString(raceAss.get("status")));
                            if ("COMPLETED".equals(raceStatus) || raceAss.get("locked_at") != null) {
                                throw new HttpError(HttpStatus.CONFLICT,
                                        "Ca khiếu nại đã được hoàn tất thẩm định chuyên môn");
                            }
                            if (reviewerId.equalsIgnoreCase(asString(raceAss.get("reviewer_id")))) {
                                return;
                            }
                        }
                        throw new HttpError(HttpStatus.CONFLICT,
                                "Ca khiếu nại vừa được phân công hoặc nhận bởi người khác, vui lòng tải lại");
                    }
                    throw e;
                }
            }

            String reviewerName = asString(reviewerInfo.get("full_name"));
            String reviewerEmail = asString(reviewerInfo.get("email"));
            String reason = formatReviewerLabel(reviewerName, reviewerEmail);
            recordEvent(reportId, EVENT_REVIEWER_ASSIGNED, adminId, oldReviewerId, reviewerId, reason);
            log.info("[report-routing/audit] action=REVIEWER_ASSIGNED reportId={} actor={} from={} to={}",
                    reportId, adminId, oldReviewerId, reviewerId);

            notifyAssignedReviewer(reviewerInfo, reportId, asString(existing.get("reference")));
        } catch (RestClientResponseException e) {
            log.error("[report-routing/assignReviewer] report {}: {}", reportId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể phân công dược sĩ kiểm duyệt");
        }
    }

    /** Admin gỡ phân công Dược sĩ kiểm duyệt viên khi assessment còn đang CLAIMED. */
    public void unassignReviewer(String adminId, String reportId) {
        validateUuid(reportId, "Mã khiếu nại");

        try {
            Map<String, Object> existing = fetchReportOrThrow(reportId);
            String reportStatus = upper(asString(existing.get("status")));
            if (reportStatus != null && CLOSED_REPORT_STATUSES.contains(reportStatus)) {
                throw new HttpError(HttpStatus.CONFLICT,
                        "Không thể gỡ kiểm duyệt viên cho khiếu nại đã đóng (" + reportStatus + ")");
            }

            Map<String, Object> existingAssessment = fetchAssessmentByReportId(reportId);
            if (existingAssessment == null) {
                throw new HttpError(HttpStatus.CONFLICT, "Ca khiếu nại hiện chưa được phân công kiểm duyệt viên");
            }
            String assStatus = upper(asString(existingAssessment.get("status")));
            if ("COMPLETED".equals(assStatus) || existingAssessment.get("locked_at") != null) {
                throw new HttpError(HttpStatus.CONFLICT,
                        "Ca khiếu nại đã được hoàn tất thẩm định chuyên môn, không thể gỡ");
            }

            String assId = asString(existingAssessment.get("id"));
            String oldReviewerId = asString(existingAssessment.get("reviewer_id"));

            List<Map<String, Object>> deleted = supabase.asAdmin().delete()
                    .uri(u -> u.path("/rest/v1/report_assessments")
                            .queryParam("id", "eq." + assId)
                            .queryParam("status", "eq.CLAIMED")
                            .queryParam("locked_at", "is.null")
                            .queryParam("select", "id,reviewer_id")
                            .build())
                    .header("Prefer", "return=representation")
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (deleted == null || deleted.isEmpty()) {
                throw new HttpError(HttpStatus.CONFLICT, "Trạng thái thẩm định vừa thay đổi, vui lòng tải lại");
            }

            recordEvent(reportId, EVENT_REVIEWER_UNASSIGNED, adminId, oldReviewerId, null, "Gỡ phân công thẩm định viên");
            log.info("[report-routing/audit] action=REVIEWER_UNASSIGNED reportId={} actor={} from={}",
                    reportId, adminId, oldReviewerId);
        } catch (RestClientResponseException e) {
            log.error("[report-routing/unassignReviewer] report {}: {}", reportId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể gỡ phân công dược sĩ kiểm duyệt");
        }
    }

    // =========================================================================
    // Quy tắc định tuyến
    // =========================================================================

    public Map<String, Object> getRoutingRules() {
        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/report_routing_rules")
                            .queryParam("select", RULE_SELECT)
                            .queryParam("order", "sender_role.asc,category.asc")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> r : rows == null ? List.<Map<String, Object>>of() : rows) {
                out.add(withLabel(r));
            }
            return Map.of("rules", out);
        } catch (RestClientResponseException e) {
            log.error("[report-routing/getRoutingRules] {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể tải quy tắc định tuyến");
        }
    }

    /**
     * Sửa một quy tắc hoặc {@code rules[]}. Tự động quét và định tuyến lại các ca chưa kết thúc
     * (status OPEN, IN_PROGRESS) trừ khi có flag apply_to_existing=false.
     * Toàn bộ input được validate trước khi ghi.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> updateRoutingRules(
            String adminId,
            Map<String, Object> body,
            Boolean applyToExistingParam,
            Boolean recalculateOpenReportsParam) {
        if (body == null || body.isEmpty()) {
            throw HttpError.badRequest("Request body không được để trống");
        }

        Boolean flag = applyToExistingParam != null ? applyToExistingParam : recalculateOpenReportsParam;
        if (flag == null) {
            Object v = body.get("apply_to_existing");
            if (v == null) {
                v = body.get("recalculate_open_reports");
            }
            if (v instanceof Boolean b) {
                flag = b;
            } else if (v instanceof String s) {
                flag = Boolean.parseBoolean(s);
            }
        }
        boolean shouldRecalculate = (flag == null || Boolean.TRUE.equals(flag));

        List<Map<String, Object>> inputs = new ArrayList<>();
        if (body.get("rules") instanceof List<?> list) {
            if (list.isEmpty()) {
                throw HttpError.badRequest("Danh sách rules không được rỗng");
            }
            for (Object elem : list) {
                if (!(elem instanceof Map<?, ?> m)) {
                    throw HttpError.badRequest("Phần tử trong rules không hợp lệ");
                }
                inputs.add((Map<String, Object>) m);
            }
        } else {
            inputs.add(body);
        }

        List<Map<String, String>> validated = new ArrayList<>();
        for (Map<String, Object> input : inputs) {
            String senderRole = normalizeSenderRole(firstNonBlank(input, "sender_role", "senderRole"));
            if (senderRole == null) {
                throw HttpError.badRequest("sender_role phải là PATIENT hoặc PHARMACIST");
            }
            String category = validateCategoryForRole(senderRole, firstNonBlank(input, "category"), null);
            String queue = upper(firstNonBlank(input, "queue"));
            if (queue == null || !VALID_QUEUES.contains(queue)) {
                throw HttpError.badRequest("queue phải là một trong: CLINICAL, FINANCE, SAFETY, SUPPORT");
            }
            String priority = upper(firstNonBlank(input, "default_priority", "defaultPriority", "priority"));
            if (priority == null || !VALID_PRIORITIES.contains(priority)) {
                throw HttpError.badRequest("default_priority phải là một trong: HIGH, NORMAL, LOW");
            }
            validated.add(Map.of("sender_role", senderRole, "category", category, "queue", queue, "default_priority", priority));
        }

        try {
            List<Map<String, Object>> updatedRows = new ArrayList<>();
            for (Map<String, String> rule : validated) {
                Map<String, Object> patch = new LinkedHashMap<>();
                patch.put("queue", rule.get("queue"));
                patch.put("default_priority", rule.get("default_priority"));
                patch.put("updated_by", adminId);
                patch.put("updated_at", Instant.now().toString());

                List<Map<String, Object>> patched = supabase.asAdmin().patch()
                        .uri(u -> u.path("/rest/v1/report_routing_rules")
                                .queryParam("sender_role", "eq." + rule.get("sender_role"))
                                .queryParam("category", "eq." + rule.get("category"))
                                .queryParam("select", RULE_SELECT)
                                .build())
                        .header("Prefer", "return=representation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(patch)
                        .retrieve()
                        .body(ROWS);
                if (patched == null || patched.isEmpty()) {
                    throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy quy tắc (" + rule.get("sender_role")
                            + ", " + rule.get("category") + ") — kiểm tra đã chạy migration 09 chưa");
                }
                updatedRows.add(withLabel(patched.get(0)));
                log.info("[report-routing/audit] action=ROUTING_RULE_UPDATED actor={} senderRole={} category={} queue={} defaultPriority={}",
                        adminId, rule.get("sender_role"), rule.get("category"), rule.get("queue"), rule.get("default_priority"));
            }

            int reroutedCount = 0;
            if (shouldRecalculate) {
                Map<String, RoutingRuleEntry> rulesMap = fetchAllRoutingRulesMap();
                for (Map<String, String> r : validated) {
                    rulesMap.put(r.get("sender_role") + ":" + r.get("category"),
                            new RoutingRuleEntry(r.get("queue"), r.get("default_priority")));
                }
                reroutedCount = rerouteOpenReports(adminId, rulesMap);
            }

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("updated", updatedRows.size());
            res.put("rules", updatedRows);
            res.put("rerouted_count", reroutedCount);
            return res;
        } catch (RestClientResponseException e) {
            log.error("[report-routing/updateRoutingRules] {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể cập nhật quy tắc định tuyến");
        }
    }

    private Map<String, RoutingRuleEntry> fetchAllRoutingRulesMap() {
        Map<String, RoutingRuleEntry> map = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/report_routing_rules")
                            .queryParam("select", "sender_role,category,queue,default_priority")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (rows != null) {
                for (Map<String, Object> r : rows) {
                    String role = upper(asString(r.get("sender_role")));
                    String cat = upper(asString(r.get("category")));
                    String q = upper(asString(r.get("queue")));
                    String p = upper(asString(r.get("default_priority")));
                    if (role != null && cat != null && q != null && VALID_QUEUES.contains(q)) {
                        String validPriority = (p != null && VALID_PRIORITIES.contains(p)) ? p : PRIORITY_NORMAL;
                        map.put(role + ":" + cat, new RoutingRuleEntry(q, validPriority));
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[report-routing/fetchAllRoutingRulesMap] {}", e.getMessage());
        }
        return map;
    }

    private int rerouteOpenReports(String adminId, Map<String, RoutingRuleEntry> rulesMap) {
        int rerouted = 0;
        try {
            List<Map<String, Object>> openReports = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/reports")
                            .queryParam("status", "in.(OPEN,IN_PROGRESS)")
                            .queryParam("select", "id,reference,status,queue,priority,topic,category,reporter_id,"
                                    + "reporter:users!reports_reporter_id_fkey(id,role)")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (openReports == null || openReports.isEmpty()) {
                return 0;
            }

            for (Map<String, Object> report : openReports) {
                String status = upper(asString(report.get("status")));
                if ("RESOLVED".equals(status) || "DISMISSED".equals(status)) {
                    continue;
                }

                String reportId = asString(report.get("id"));
                if (reportId == null || !UUID_PATTERN.matcher(reportId).matches()) {
                    continue;
                }

                String senderRole = reporterRole(report);
                if (senderRole == null) {
                    senderRole = ROLE_PATIENT;
                }

                String rawCategory = asString(report.get("category"));
                String rawTopic = asString(report.get("topic"));
                String category = (rawCategory != null && !rawCategory.isBlank())
                        ? rawCategory.trim().toUpperCase(Locale.ROOT)
                        : legacyTopicToCategory(rawTopic, senderRole);
                if (category == null || category.isBlank()) {
                    category = "OTHER";
                }

                String newQueue;
                String newPriority;
                if (CATEGORY_SAFETY.equals(category)) {
                    newQueue = QUEUE_SAFETY;
                    newPriority = PRIORITY_HIGH;
                } else {
                    RoutingRuleEntry entry = rulesMap.get(senderRole + ":" + category);
                    if (entry == null) {
                        entry = new RoutingRuleEntry(QUEUE_SUPPORT, PRIORITY_NORMAL);
                    }
                    newQueue = entry.queue();
                    newPriority = entry.priority();
                }

                String currentQueue = upper(asString(report.get("queue")));
                String currentPriority = upper(asString(report.get("priority")));
                if (currentPriority == null) {
                    currentPriority = PRIORITY_NORMAL;
                }

                boolean queueChanged = !Objects.equals(currentQueue, newQueue);
                boolean priorityChanged = !Objects.equals(currentPriority, newPriority);

                if (queueChanged || priorityChanged) {
                    Map<String, Object> patchBody = new LinkedHashMap<>();
                    patchBody.put("queue", newQueue);
                    patchBody.put("priority", newPriority);
                    if (rawCategory == null || rawCategory.isBlank()) {
                        patchBody.put("category", category);
                    }
                    patchReport(reportId, patchBody);

                    String fromVal = (currentQueue != null ? currentQueue : "NONE") + ":" + currentPriority;
                    String toVal = newQueue + ":" + newPriority;
                    recordEvent(reportId, EVENT_ROUTED, adminId, fromVal, toVal, "Tự động định tuyến lại theo quy tắc mới");

                    if (QUEUE_SAFETY.equals(newQueue) && !QUEUE_SAFETY.equals(currentQueue)) {
                        notifyAdminsSafetyReport(reportId, asString(report.get("reference")));
                    }

                    log.info("[report-routing/reroute] reportId={} from={} to={} actor={}",
                            reportId, fromVal, toVal, adminId);
                    rerouted++;
                }
            }
        } catch (Exception e) {
            log.error("[report-routing/rerouteOpenReports] Lỗi quét và định tuyến lại ca đang mở: {}", e.getMessage());
        }
        return rerouted;
    }

    /** Lịch sử sự kiện của một khiếu nại cho Admin (cũ -> mới). */
    public List<Map<String, Object>> getReportEvents(String reportId) {
        if (reportId == null || !UUID_PATTERN.matcher(reportId).matches()) {
            return Collections.emptyList();
        }
        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/report_events")
                            .queryParam("report_id", "eq." + reportId)
                            .queryParam("select", "id,report_id,type,actor_id,from_value,to_value,reason,created_at,"
                                    + "actor:users!report_events_actor_id_fkey(id,full_name,email,role)")
                            .queryParam("order", "created_at.asc,id.asc")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (rows == null || rows.isEmpty()) {
                return Collections.emptyList();
            }
            return enrichReviewerEvents(rows);
        } catch (Exception e) {
            log.warn("[report-routing/getReportEvents] report {}: {}", reportId, e.getMessage());
            return Collections.emptyList();
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    /** Quy tắc theo (sender_role, category); thiếu thì SUPPORT/NORMAL + cảnh báo. SAFETY luôn SAFETY/HIGH. */
    private RoutingRuleEntry resolveRule(String senderRole, String category) {
        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/report_routing_rules")
                            .queryParam("sender_role", "eq." + senderRole)
                            .queryParam("category", "eq." + category)
                            .queryParam("select", "queue,default_priority")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (CATEGORY_SAFETY.equals(category)) {
                return new RoutingRuleEntry(QUEUE_SAFETY, PRIORITY_HIGH);
            }
            if (rows != null && !rows.isEmpty()) {
                String queue = upper(asString(rows.get(0).get("queue")));
                String priority = upper(asString(rows.get(0).get("default_priority")));
                if (queue != null && VALID_QUEUES.contains(queue)) {
                    return new RoutingRuleEntry(queue,
                            priority != null && VALID_PRIORITIES.contains(priority) ? priority : PRIORITY_NORMAL);
                }
            }
        } catch (Exception e) {
            log.warn("[report-routing/resolveRule] ({}, {}): {}", senderRole, category, e.getMessage());
            if (CATEGORY_SAFETY.equals(category)) {
                return new RoutingRuleEntry(QUEUE_SAFETY, PRIORITY_HIGH);
            }
        }
        log.warn("[report-routing/fallback] Không có quy tắc cho (sender_role={}, category={}), dùng SUPPORT/NORMAL",
                senderRole, category);
        return new RoutingRuleEntry(QUEUE_SUPPORT, PRIORITY_NORMAL);
    }

    private List<Map<String, Object>> conditionalAssign(String reportId, String assigneeGuard, String newAssignee) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assigned_to", newAssignee);
        List<Map<String, Object>> rows = supabase.asAdmin().patch()
                .uri(u -> u.path("/rest/v1/reports")
                        .queryParam("id", "eq." + reportId)
                        .queryParam("assigned_to", assigneeGuard)
                        .queryParam("status", "not.in.(RESOLVED,DISMISSED)")
                        .queryParam("select", "id,status,queue,priority,assigned_to")
                        .build())
                .header("Prefer", "return=representation")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(ROWS);
        return rows == null ? List.of() : rows;
    }

    private void patchReport(String reportId, Map<String, Object> body) {
        supabase.asAdmin().patch()
                .uri(u -> u.path("/rest/v1/reports").queryParam("id", "eq." + reportId).build())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toBodilessEntity();
    }

    private void recordEvent(String reportId, String type, String actorId, String fromValue, String toValue, String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("report_id", reportId);
        body.put("type", type);
        body.put("actor_id", actorId);
        body.put("from_value", fromValue);
        body.put("to_value", toValue);
        body.put("reason", reason);
        try {
            supabase.asAdmin().post()
                    .uri(u -> u.path("/rest/v1/report_events").build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            log.warn("[report-routing/recordEvent] {} report {}: {}", type, reportId, e.getMessage());
        }
    }

    /**
     * Thông báo Admin có khiếu nại an toàn mới: chỉ có mã khiếu nại, không có lý do / tin nhắn / dữ liệu sức khoẻ.
     * Không gửi cho dược sĩ liên quan.
     */
    private void notifyAdminsSafetyReport(String reportId, String reference) {
        if (inbox == null) {
            return;
        }
        String ref = (reference != null && !reference.isBlank()) ? reference : reportId;
        try {
            List<Map<String, Object>> admins = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("role", "eq.ADMIN")
                            .queryParam("select", "id")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (admins == null) {
                return;
            }
            Map<String, String> data = Map.of("type", SAFETY_NOTIFICATION_TYPE, "reportId", reportId, "reference", ref);
            for (Map<String, Object> admin : admins) {
                String adminId = asString(admin.get("id"));
                if (adminId != null && !adminId.isBlank()) {
                    inbox.record(adminId, null, "Khiếu nại an toàn mới",
                            "Có khiếu nại an toàn mới (Mã: " + ref + ") cần xử lý.", data);
                }
            }
        } catch (Exception e) {
            log.warn("[report-routing/notifyAdminsSafety] report {}: {}", reportId, e.getMessage());
        }
    }

    private Map<String, Object> fetchValidClinicalReviewer(String reviewerId) {
        List<Map<String, Object>> profiles = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/pharmacist_profiles")
                        .queryParam("user_id", "eq." + reviewerId)
                        .queryParam("select", "user_id,suspended,is_clinical_reviewer,users(id,full_name,email,fcm_token,banned_at,deleted_at)")
                        .queryParam("limit", "1")
                        .build())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(ROWS);

        if (profiles == null || profiles.isEmpty()) {
            throw HttpError.badRequest("Không tìm thấy hồ sơ dược sĩ kiểm duyệt viên");
        }
        Map<String, Object> profile = profiles.get(0);
        if (Boolean.TRUE.equals(profile.get("suspended"))) {
            throw HttpError.badRequest("Dược sĩ được chọn đang bị tạm ngưng hoạt động");
        }
        if (!Boolean.TRUE.equals(profile.get("is_clinical_reviewer"))) {
            throw HttpError.badRequest("Dược sĩ được chọn chưa được cấp quyền kiểm duyệt chuyên môn");
        }

        Map<String, Object> user = unwrapNestedMap(profile.get("users"));
        if (user != null && (user.get("banned_at") != null || user.get("deleted_at") != null)) {
            throw HttpError.badRequest("Tài khoản dược sĩ được chọn hiện không khả dụng");
        }

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("id", reviewerId);
        info.put("full_name", user != null ? user.get("full_name") : null);
        info.put("email", user != null ? user.get("email") : null);
        info.put("fcm_token", user != null ? user.get("fcm_token") : null);
        return info;
    }

    private Map<String, Object> fetchAssessmentByReportId(String reportId) {
        List<Map<String, Object>> rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/report_assessments")
                        .queryParam("report_id", "eq." + reportId)
                        .queryParam("select", "id,report_id,reviewer_id,status,created_at,locked_at")
                        .queryParam("limit", "1")
                        .build())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(ROWS);
        return rows != null && !rows.isEmpty() ? rows.get(0) : null;
    }

    private void notifyAssignedReviewer(Map<String, Object> reviewerInfo, String reportId, String reference) {
        String reviewerId = asString(reviewerInfo.get("id"));
        if (reviewerId == null || reviewerId.isBlank()) {
            return;
        }
        String ref = (reference != null && !reference.isBlank()) ? reference : reportId;
        String title = "Phân công thẩm định chuyên môn";
        String body = "Bạn được phân công thẩm định ca khiếu nại (Mã: " + ref + ").";
        Map<String, String> data = Map.of(
                "type", CLINICAL_REVIEW_ASSIGNED_NOTIFICATION_TYPE,
                "reportId", reportId,
                "reference", ref);

        String token = asString(reviewerInfo.get("fcm_token"));
        if (fcm != null && token != null && !token.isBlank()) {
            try {
                fcm.send(new Notification(token, title, body, data));
                return;
            } catch (RuntimeException e) {
                log.warn("[report-routing/notifyReviewer] FCM failed for reviewer {}: {}",
                        reviewerId, e.getClass().getSimpleName());
            }
        }
        if (inbox != null) {
            inbox.record(reviewerId, null, title, body, data);
        }
    }

    private List<Map<String, Object>> enrichReviewerEvents(List<Map<String, Object>> rows) {
        Set<String> reviewerIds = new java.util.LinkedHashSet<>();
        for (Map<String, Object> row : rows) {
            String type = asString(row.get("type"));
            if (!EVENT_REVIEWER_ASSIGNED.equals(type) && !EVENT_REVIEWER_UNASSIGNED.equals(type)) {
                continue;
            }
            addIfUuid(reviewerIds, asString(row.get("to_value")));
            addIfUuid(reviewerIds, asString(row.get("from_value")));
        }
        if (reviewerIds.isEmpty()) {
            return rows;
        }

        Map<String, Map<String, Object>> usersById = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> users = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("id", "in.(" + String.join(",", reviewerIds) + ")")
                            .queryParam("select", "id,full_name,email")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (users != null) {
                for (Map<String, Object> u : users) {
                    String uid = asString(u.get("id"));
                    if (uid != null) {
                        usersById.put(uid, u);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[report-routing/enrichReviewerEvents] {}", e.getMessage());
            return rows;
        }

        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            String type = asString(row.get("type"));
            if (!EVENT_REVIEWER_ASSIGNED.equals(type) && !EVENT_REVIEWER_UNASSIGNED.equals(type)) {
                out.add(row);
                continue;
            }
            Map<String, Object> copy = new LinkedHashMap<>(row);
            String targetId = EVENT_REVIEWER_ASSIGNED.equals(type)
                    ? asString(row.get("to_value"))
                    : asString(row.get("from_value"));
            Map<String, Object> reviewer = targetId != null ? usersById.get(targetId) : null;
            if (reviewer != null) {
                copy.put("reviewer", reviewer);
                copy.put("reviewer_name", reviewer.get("full_name"));
                copy.put("reviewer_email", reviewer.get("email"));
            }
            out.add(copy);
        }
        return out;
    }

    private static void addIfUuid(Set<String> target, String candidate) {
        if (candidate != null && UUID_PATTERN.matcher(candidate).matches()) {
            target.add(candidate);
        }
    }

    private static String extractTargetPharmacistId(Map<String, Object> report) {
        String target = asString(report.get("target_pharmacist_id"));
        if (target != null && !target.isBlank()) {
            return target;
        }
        Map<String, Object> session = unwrapNestedMap(report.get("session"));
        return session != null ? asString(session.get("pharmacist_id")) : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> unwrapNestedMap(Object obj) {
        if (obj instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        if (obj instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        return null;
    }

    private static String formatReviewerLabel(String fullName, String email) {
        if (fullName != null && !fullName.isBlank() && email != null && !email.isBlank()) {
            return "Phân công thẩm định viên: " + fullName.trim() + " (" + email.trim() + ")";
        }
        if (fullName != null && !fullName.isBlank()) {
            return "Phân công thẩm định viên: " + fullName.trim();
        }
        if (email != null && !email.isBlank()) {
            return "Phân công thẩm định viên: " + email.trim();
        }
        return null;
    }

    private Map<String, Object> fetchConsultationSession(String sessionId) {
        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/consultation_sessions")
                            .queryParam("id", "eq." + sessionId)
                            .queryParam("select", "id,patient_id,pharmacist_id")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            return rows != null && !rows.isEmpty() ? rows.get(0) : null;
        } catch (RestClientResponseException e) {
            log.error("[report-routing/fetchSession] session {}: {}", sessionId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể kiểm tra phiên tư vấn");
        }
    }

    private Map<String, Object> fetchReportOrThrow(String reportId) {
        List<Map<String, Object>> rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/reports")
                        .queryParam("id", "eq." + reportId)
                        .queryParam("select", REPORT_SELECT)
                        .queryParam("limit", "1")
                        .build())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(ROWS);
        if (rows == null || rows.isEmpty()) {
            throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy khiếu nại");
        }
        return rows.get(0);
    }

    private Map<String, String> fetchCategoriesForReporter(String actorId) {
        if (actorId == null || !UUID_PATTERN.matcher(actorId).matches()) {
            return Collections.emptyMap();
        }
        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/reports")
                            .queryParam("reporter_id", "eq." + actorId)
                            .queryParam("category", "not.is.null")
                            .queryParam("select", "id,category")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            Map<String, String> map = new LinkedHashMap<>();
            for (Map<String, Object> r : rows == null ? List.<Map<String, Object>>of() : rows) {
                String id = asString(r.get("id"));
                String cat = asString(r.get("category"));
                if (id != null && cat != null) {
                    map.put(id, cat);
                }
            }
            return map;
        } catch (Exception e) {
            log.warn("[report-routing/fetchCategoriesForReporter] reporter {}: {}", actorId, e.getMessage());
            return Collections.emptyMap();
        }
    }

    private String reporterRole(Map<String, Object> reportRow) {
        Object reporter = reportRow.get("reporter");
        if (reporter instanceof List<?> l && !l.isEmpty()) {
            reporter = l.get(0);
        }
        if (reporter instanceof Map<?, ?> m) {
            String role = normalizeSenderRole(m.get("role"));
            if (role != null) {
                return role;
            }
        }
        return fetchUserRole(asString(reportRow.get("reporter_id")));
    }

    private static Map<String, Object> withLabel(Map<String, Object> rule) {
        Map<String, Object> out = new LinkedHashMap<>(rule);
        out.put("category_label", categoryLabel(asString(rule.get("category"))));
        return out;
    }

    private static void validateUuid(String id, String fieldName) {
        if (id == null || !UUID_PATTERN.matcher(id).matches()) {
            throw HttpError.badRequest(fieldName + " phải là UUID hợp lệ");
        }
    }

    private static String asString(Object obj) {
        return obj != null ? obj.toString() : null;
    }

    private static String upper(String s) {
        return s == null ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    private static String firstNonBlank(Map<String, Object> map, String... keys) {
        for (String k : keys) {
            Object v = map.get(k);
            if (v != null && !v.toString().isBlank()) {
                return v.toString().trim();
            }
        }
        return null;
    }
}
