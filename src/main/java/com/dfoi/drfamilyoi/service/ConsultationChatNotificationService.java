package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRepository;
import com.dfoi.drfamilyoi.jobs.*;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import java.util.Map;
import java.util.UUID;

@Service
public class ConsultationChatNotificationService {
    public static final String CHANNEL = "consultation_messages";
    private final ConsultationRepository repository;
    private final FcmClient fcm;
    public ConsultationChatNotificationService(ConsultationRepository repository, FcmClient fcm) {
        this.repository = repository; this.fcm = fcm;
    }
    /** No scheduler: an exact POST retry can claim its own pending event after the retry delay/lease. */
    public void tryMessage(UUID actor, UUID session, UUID message) {
        try {
            JsonNode event = success(repository.call("claim_message_event",actor,
                    Map.of("id",session,"messageId",message)));
            if (event.isNull() || event.isMissingNode()) return;
            String token = event.path("token").asString(null);
            String outcome;
            int retryAfter = 0;
            if (token == null || token.isBlank()) outcome = "NO_DEVICE";
            else {
                try {
                    boolean sent = fcm.send(new Notification(token,
                            event.path("senderName").asString("DrFamilyOi"), event.path("preview").asString(""),
                            Map.of("type","CONSULTATION_MESSAGE","session_id",session.toString(),
                                    "message_id",message.toString(),"event_id",message.toString(),
                                    "sequence",event.path("sequence").asString(),
                                    "sender_id",actor.toString(),"recipient_role",event.path("recipientRole").asString(),
                                    "route_id",event.path("routeId").asString()), CHANNEL));
                    outcome = sent ? "SENT" : "DEAD_TOKEN";
                } catch (RuntimeException failure) {
                    outcome = "RETRY";
                    if (failure instanceof FcmClient.RetryableFailure retry) retryAfter = retry.retryAfterSeconds();
                }
            }
            success(repository.call("ack_message_event",actor,Map.of("id",session,"messageId",message,
                    "leaseId",event.path("leaseId").asString(),"outcome",outcome,"retryAfterSeconds",retryAfter)));
        } catch (RuntimeException ignored) { /* Failed claim/ack recovers via expiring lease. Never log PHI/token. */ }
    }
    private static JsonNode success(JsonNode result) {
        if (result == null || !result.has("code") || result.path("code").asInt() != 0)
            throw new IllegalStateException("chat notification store unavailable");
        return result.path("data");
    }
}
