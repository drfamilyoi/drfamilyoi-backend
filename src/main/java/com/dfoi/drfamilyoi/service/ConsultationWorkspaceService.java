package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.payment.PaymentNotices;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.Map;

import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.args;
import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.uuid;

/**
 * One accepted consultation, both sides: end and rating (DFOI-49),
 * the pharmacist's private note (DFOI-30) and their reviews page (DFOI-31). Text chat is {@code ConsultationChatController} (DFOI-239), not here. Every rule lives in
 * migration 065; this class validates the shape of the request, calls it, and pushes.
 *
 * Push goes out in the same request as the write — no polling job (DFOI-48). A failed push never
 * fails the write: a missed push is harmless.
 */
@Service
public class ConsultationWorkspaceService {

    private static final Logger log = LoggerFactory.getLogger(ConsultationWorkspaceService.class);
    /** Android channel the app creates at startup (push_notification_service.dart). */
    public static final String CHANNEL = "consultations";
    public static final String ENDED = "CONSULT_ENDED";

    private final ConsultationRpc rpc;
    private final FcmClient fcm;
    private final PaymentNotices notices;

    public ConsultationWorkspaceService(ConsultationRpc rpc, FcmClient fcm, PaymentNotices notices) {
        this.rpc = rpc;
        this.fcm = fcm;
        this.notices = notices;
    }

    /** {@code status=ACTIVE} to resume (DFOI-29 AC5), {@code COMPLETED} to link one to a complaint. */
    public JsonNode mine(String actor, String status) {
        return rpc.call("consult_mine", args("p_actor", actor, "p_status", status));
    }

    public JsonNode end(String actor, String session) {
        JsonNode r = rpc.call("consult_end", args("p_actor", actor, "p_session", uuid(session, "consultation id")));
        if (r.path("ended").asBoolean(false)) {
            push(r.path("recipientToken").asString(""), "Phiên tư vấn đã kết thúc",
                    r.path("enderName").asString("Bên kia") + " đã kết thúc phiên tư vấn.", ENDED, session,
                    r.path("recipientRole").asString(""));
        }
        // DFOI-308: COMPLETED fired the settle trigger (invoice pushes) or a NO_SHOW refund; send what it wrote.
        // ponytail: drains inside this request until a short or failed batch; a big backlog would stall it, the refunds cron is the backstop.
        notices.drainQuietly();
        return r.path("session");
    }

    public JsonNode rate(String actor, String session, Integer rating, String feedback) {
        return rpc.call("consult_rate", args("p_actor", actor, "p_session", uuid(session, "consultation id"),
                "p_rating", rating, "p_feedback", feedback));
    }

    public JsonNode note(String actor, String session) {
        return rpc.call("consult_note_get", args("p_actor", actor, "p_session", uuid(session, "consultation id")));
    }

    public JsonNode saveNote(String actor, String session, String content) {
        return rpc.call("consult_note_save", args("p_actor", actor, "p_session", uuid(session, "consultation id"),
                "p_content", content));
    }

    /** DFOI-242: the patient's EMR for the session's pharmacist; migration 071 checks and logs. */
    public JsonNode emr(String actor, String session) {
        return rpc.call("consult_emr", args("p_actor", actor, "p_session", uuid(session, "consultation id")));
    }

    public JsonNode reviews(String actor, int page, int size, Integer minRating, Integer maxRating) {
        if (page < 0 || page > 10000 || size < 1 || size > 50) throw HttpError.badRequest("page 0..10000, size 1..50");
        if ((minRating != null && (minRating < 1 || minRating > 5))
                || (maxRating != null && (maxRating < 1 || maxRating > 5))
                || (minRating != null && maxRating != null && minRating > maxRating))
            throw HttpError.badRequest("rating range 1..5");
        if (minRating == null && maxRating == null)
            return rpc.call("pharmacist_reviews", args("p_actor", actor, "p_limit", size, "p_offset", page * size));
        return rpc.call("pharmacist_reviews_filtered", args("p_actor", actor, "p_limit", size,
                "p_offset", page * size, "p_min_rating", minRating, "p_max_rating", maxRating));
    }

    public JsonNode reviewHistory(String actor, String session, long after) {
        if (after < 0) throw HttpError.badRequest("after >= 0");
        return rpc.call("pharmacist_review_history", args("p_actor", actor,
                "p_session", uuid(session, "consultation id"), "p_after", after));
    }

    private void push(String token, String title, String body, String type, String session, String role) {
        if (token.isBlank()) return;
        try {
            fcm.send(new Notification(token, title, body,
                    Map.of("type", type, "sessionId", session, "role", role), CHANNEL));
        } catch (RuntimeException e) {
            // Never the message text: it is health data.
            log.warn("[consultation/push] {} {}", type, e.getClass().getSimpleName());
        }
    }

    /** First 80 characters, cut on a code point (an emoji split in half shows as garbage). */
    public static String preview(String text) {
        String t = text.strip();
        if (t.codePointCount(0, t.length()) <= 80) return t;
        return t.substring(0, t.offsetByCodePoints(0, 79)) + "…";
    }
}
