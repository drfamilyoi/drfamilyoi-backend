package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;

import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.args;
import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.uuid;

/**
 * One accepted consultation, both sides: text chat (DFOI-48 BE, DFOI-29), end and rating (DFOI-49),
 * the pharmacist's private note (DFOI-30) and their reviews page (DFOI-31). Every rule lives in
 * migration 065; this class validates the shape of the request, calls it, and pushes.
 *
 * Push goes out in the same request as the write — no polling job (DFOI-48). A failed push never
 * fails the write: the open chat screen also re-reads every 5 s.
 */
@Service
public class ConsultationWorkspaceService {

    private static final Logger log = LoggerFactory.getLogger(ConsultationWorkspaceService.class);
    /** Android channel the app creates at startup (push_notification_service.dart). */
    public static final String CHANNEL = "consultations";
    public static final String MESSAGE = "CONSULT_MESSAGE";
    public static final String ENDED = "CONSULT_ENDED";

    private final ConsultationRpc rpc;
    private final FcmClient fcm;

    public ConsultationWorkspaceService(ConsultationRpc rpc, FcmClient fcm) {
        this.rpc = rpc;
        this.fcm = fcm;
    }

    /** The app makes up {@code id}; sending it again returns the first message and pushes nothing. */
    public JsonNode send(String actor, String session, String id, String content) {
        JsonNode r = rpc.call("consult_send_message", args("p_actor", actor, "p_session", uuid(session, "consultation id"),
                "p_id", uuid(id, "message id"), "p_content", content));
        if (r.path("created").asBoolean(false)) {
            push(r.path("recipientToken").asString(""), r.path("senderName").asString("Tin nhắn mới"),
                    preview(r.path("message").path("content").asString("")), MESSAGE, session,
                    r.path("recipientRole").asString(""));
        }
        return r.path("message");
    }

    /** {@code after}: ISO instant; only messages from then on (the app drops duplicates by id). */
    public JsonNode messages(String actor, String session, String after) {
        String from = null;
        if (after != null && !after.isBlank()) {
            try {
                from = Instant.parse(after).toString();
            } catch (DateTimeParseException e) {
                throw HttpError.badRequest("after must be an ISO instant");
            }
        }
        return rpc.call("consult_messages", args("p_actor", actor, "p_session", uuid(session, "consultation id"), "p_after", from));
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

    public JsonNode reviews(String actor, int page, int size) {
        if (page < 0 || page > 10000 || size < 1 || size > 50) throw HttpError.badRequest("page 0..10000, size 1..50");
        return rpc.call("pharmacist_reviews", args("p_actor", actor, "p_limit", size, "p_offset", page * size));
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
