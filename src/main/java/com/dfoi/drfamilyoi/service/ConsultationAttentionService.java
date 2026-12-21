package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationFailure;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class ConsultationAttentionService {
    private final SupabaseClients clients;
    private final FcmClient fcm;
    public ConsultationAttentionService(SupabaseClients clients, FcmClient fcm) {
        this.clients = clients; this.fcm = fcm;
    }
    public JsonNode summary(Jwt jwt) { return call("summary", actor(jwt), Map.of()); }
    public JsonNode entered(Jwt jwt, String id, String sequence) {
        UUID actor = actor(jwt);
        if (sequence == null || !sequence.matches("0|[1-9][0-9]{0,18}")) throw invalid();
        try { Long.parseLong(sequence); } catch (NumberFormatException e) { throw invalid(); }
        return call("entered", actor, Map.of("sessionId", uuid(id).toString(), "sequence", sequence));
    }
    public Map<String,Object> due() {
        JsonNode claimed = call("claim_due", null, Map.of());
        int sent = 0, failed = 0;
        for (JsonNode item : claimed.path("items")) {
            boolean success;
            try {
                success = fcm.send(new Notification(item.path("token").asString(),
                    "Đã đến giờ tư vấn", "Lịch hẹn của bạn đã bắt đầu. Vào phòng tư vấn để gặp nhau.",
                    Map.of("type", "BOOKING_DUE", "bookingId", item.path("bookingId").asString(),
                           "role", item.path("role").asString(),
                           "recipientId", item.path("recipientId").asString()), "bookings"));
            } catch (RuntimeException e) { success = false; }
            // Separate recipient leases: one failed phone never blocks the other.
            try {
                call("finish_due", null, Map.of("bookingId", item.path("bookingId").asString(),
                    "recipientId", item.path("recipientId").asString(), "leaseId", item.path("leaseId").asString(),
                    "success", success));
            } catch (RuntimeException e) {
                // Keep the lease until expiry. No secret/token data in logs or responses.
                failed++; continue;
            }
            if (success) sent++; else failed++;
        }
        return Map.of("sent", sent, "failed", failed);
    }
    private JsonNode call(String operation, UUID actor, Map<String,Object> args) {
        JsonNode result;
        try {
            Map<String,Object> body = new HashMap<>();
            body.put("p_operation", operation); body.put("p_actor", actor); body.put("p_arguments", args);
            result = clients.asAdmin().post().uri("/rest/v1/rpc/consultation_attention_api")
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
        } catch (RuntimeException e) { throw new ConsultationFailure(502,4008,"consultation alerts unavailable"); }
        if (result == null || !result.has("code")) throw new ConsultationFailure(502,4008,"consultation alerts unavailable");
        if (result.path("code").asInt() != 0) throw new ConsultationFailure(
            result.path("httpStatus").asInt(502), result.path("code").asInt(), "consultation alert request failed");
        return result.path("data");
    }
    private static UUID actor(Jwt jwt) {
        if (jwt == null) throw new ConsultationFailure(401,1101,"unauthenticated");
        return uuid(jwt.getSubject());
    }
    private static UUID uuid(String id) {
        if (id == null || !id.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) throw invalid();
        return UUID.fromString(id);
    }
    private static ConsultationFailure invalid() { return new ConsultationFailure(400,4001,"invalid alert request"); }
}
