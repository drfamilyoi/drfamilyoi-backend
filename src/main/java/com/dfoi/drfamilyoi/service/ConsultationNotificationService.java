package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationFailure;
import com.dfoi.drfamilyoi.consultation.ConsultationRepository;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.Notification;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import java.util.Map;
import java.util.UUID;

@Service
public class ConsultationNotificationService {
    private static final Logger log = LoggerFactory.getLogger(ConsultationNotificationService.class);
    public static final String CHANNEL = "consultation_requests";
    private final ConsultationRepository repository;
    private final FcmClient fcm;
    private final Inbox inbox;
    public ConsultationNotificationService(ConsultationRepository repository, FcmClient fcm, Inbox inbox) {
        this.repository = repository; this.fcm = fcm; this.inbox = inbox;
    }
    /** Durable request/transition success never depends on provider or outbox delivery success. */
    public void trySession(UUID session) {
        try { deliver(Map.of("sessionId", session, "limit", 4)); }
        catch (RuntimeException failure) {
            log.warn("Consultation notification attempt deferred: {}", failure.getClass().getSimpleName());
        }
    }
    /** External infrastructure must trigger this endpoint; there is deliberately no in-process timer. */
    public Map<String, Integer> sweep() {
        try {
            JsonNode swept = repository.call("sweep", null, Map.of("limit", 100));
            requireSuccess(swept);
            int delivered = deliver(Map.of("limit", 100));
            return Map.of("expired", swept.path("data").path("expired").asInt(), "delivered", delivered);
        } catch (RuntimeException e) {
            throw new ConsultationFailure(502, 4008, "consultation sweep unavailable");
        }
    }
    private int deliver(Map<String, Object> arguments) {
        JsonNode claimed = repository.call("claim_events", null, arguments);
        requireSuccess(claimed);
        int delivered = 0;
        for (JsonNode event : claimed.path("data")) {
            try {
                String token = event.path("token").asString(null);
                String status = event.path("status").asString("");
                String type = status.equals("PENDING") ? "CONSULTATION_REQUEST" : "CONSULTATION_STATE";
                String body = status.equals("PENDING") ? "Bạn có yêu cầu tư vấn mới." : "Trạng thái yêu cầu tư vấn đã thay đổi.";
                Map<String, String> data = Map.of("type", type, "session_id", event.path("sessionId").asString(""),
                        "event_id", event.path("id").asString(""), "status", status,
                        "recipient_role", event.path("recipientRole").asString(""),
                        "route_id", event.path("routeId").asString(""));
                // No registered device: acknowledge without claiming physical delivery.
                if (token == null || token.isBlank()) {
                    inbox.record(null, null, "DrFamilyOi", body, data);
                    ack(event, "NO_DEVICE"); continue;
                }
                boolean sent = fcm.send(new Notification(token, "DrFamilyOi", body, data, CHANNEL));
                ack(event, sent ? "SENT" : "DEAD_TOKEN");
                if (sent) delivered++;
            } catch (RuntimeException failure) {
                // Never log exception messages, tokens, provider bodies or request text.
                log.warn("Consultation notification delivery deferred: {}", failure.getClass().getSimpleName());
            }
        }
        return delivered;
    }
    private void ack(JsonNode event, String outcome) {
        requireSuccess(repository.call("ack_event", null, Map.of("id", event.path("id").asString(),
                "leaseId", event.path("leaseId").asString(), "outcome", outcome)));
    }
    private static void requireSuccess(JsonNode result) {
        if (result == null || !result.has("code") || result.path("code").asInt() != 0)
            throw new IllegalStateException("notification store unavailable");
    }
}
