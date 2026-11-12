package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;

import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.args;
import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.uuid;

/**
 * Complaints (DFOI-55, UC-50), user side, plus the one admin action that has to reach the user:
 * a status change or reply (AC5) — the admin pages of DFOI-20 call {@code PATCH /admin/reports/{id}}.
 * Rules and the attached-message snapshot are in migration 065.
 */
@Service
public class ComplaintService {

    private static final Logger log = LoggerFactory.getLogger(ComplaintService.class);
    public static final String TYPE = "REPORT_UPDATED";

    private final ConsultationRpc rpc;
    private final FcmClient fcm;
    private final PharmacistFlagService flagService;
    private final ReportRoutingService routingService;

    /** flagService / routingService là tùy chọn để các slice test cũ không phải nạp thêm bean. */
    @Autowired
    public ComplaintService(
            ConsultationRpc rpc,
            FcmClient fcm,
            @Autowired(required = false) PharmacistFlagService flagService,
            @Autowired(required = false) ReportRoutingService routingService) {
        this.rpc = rpc;
        this.fcm = fcm;
        this.flagService = flagService;
        this.routingService = routingService;
    }

    public JsonNode submit(Jwt jwt, String actor, String topic, String category, String reason, String session, List<String> messageIds) {
        List<String> ids = messageIds == null ? List.of() : messageIds;
        ids.forEach(id -> uuid(id, "message id"));
        String cleanSession = session == null || session.isBlank() ? null : uuid(session, "consultation id");

        ReportRoutingService.RoutingDecision decision = routingService == null ? null
                : routingService.prepareRouting(jwt, actor, topic, category, cleanSession);

        JsonNode created = rpc.call("submit_report", args("p_actor", actor,
                "p_topic", decision != null ? decision.legacyTopic() : topic, "p_reason", reason,
                "p_session", cleanSession,
                "p_message_ids", ids.isEmpty() ? null : ids));

        return decision != null ? routingService.finalizeSubmittedReport(decision, created) : created;
    }

    public JsonNode mine(String actor) {
        JsonNode raw = rpc.call("my_reports", args("p_actor", actor));
        return routingService != null ? routingService.sanitizeMyReports(actor, raw) : raw;
    }

    /**
     * The admin role is checked by the function; the reporter's push token never leaves this class.
     * {@code refund} (DFOI-308 AC7): resolve and refund the session's payment in one transaction (082
     * {@code admin_resolve_report_with_refund}); the refund push comes from the refunds job once the gateway refunded.
     */
    public JsonNode adminUpdate(String admin, String report, String status, String adminNotes, boolean refund) {
        if (refund && !"RESOLVED".equals(status)) throw HttpError.badRequest("refund requires status RESOLVED");
        JsonNode r;
        JsonNode payment = null;
        if (refund) {
            JsonNode out = rpc.call("admin_resolve_report_with_refund",
                    args("p_admin", admin, "p_report", uuid(report, "report id"), "p_admin_notes", adminNotes));
            r = out.path("report");
            payment = out.get("payment");
        } else {
            r = rpc.call("admin_update_report", args("p_admin", admin, "p_report", uuid(report, "report id"),
                    "p_status", status, "p_admin_notes", adminNotes));
        }
        String token = r.path("reporterToken").asString("");
        if (r instanceof ObjectNode o) {
            o.remove("reporterToken");
            if (payment != null) o.set("payment", payment);
        }
        if (!token.isBlank()) {
            try {
                fcm.send(new Notification(token, "Khiếu nại " + r.path("reference").asString(""),
                        "Trạng thái mới: " + label(r.path("status").asString("")) + ". Mở để xem phản hồi.",
                        Map.of("type", TYPE, "reportId", r.path("id").asString("")), ConsultationWorkspaceService.CHANNEL));
            } catch (RuntimeException e) {
                log.warn("[reports/push] {}", e.getClass().getSimpleName());
            }
        }
        if (flagService != null && ("RESOLVED".equalsIgnoreCase(status) || "RESOLVED".equalsIgnoreCase(r.path("status").asString("")))) {
            String resolvedReportId = !r.path("id").asString("").isBlank() ? r.path("id").asString("") : report;
            flagService.onReportResolved(resolvedReportId);
        }
        return r;
    }

    static String label(String status) {
        return switch (status) {
            case "IN_PROGRESS" -> "Đang xử lý";
            case "RESOLVED" -> "Đã giải quyết";
            default -> "Đã tiếp nhận";
        };
    }
}
