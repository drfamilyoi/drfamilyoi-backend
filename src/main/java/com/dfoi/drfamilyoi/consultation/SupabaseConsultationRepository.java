package com.dfoi.drfamilyoi.consultation;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Repository
public class SupabaseConsultationRepository implements ConsultationRepository {
    private static final Set<String> OPERATIONS = Set.of("directory", "ranked_directory", "create", "list", "detail", "cancel",
            "sweep", "claim_events", "ack_event", "pending", "accept", "reject");
    private static final Set<String> CHAT_OPERATIONS = Set.of("send_message", "message_history",
            "claim_message_event", "ack_message_event");
    private final SupabaseClients clients;
    public SupabaseConsultationRepository(SupabaseClients clients) { this.clients = clients; }

    @Override public JsonNode call(String operation, UUID actor, Map<String, Object> arguments) {
        if (!OPERATIONS.contains(operation) && !CHAT_OPERATIONS.contains(operation) && !"profile".equals(operation))
            throw new IllegalArgumentException("unsupported consultation operation");
        Map<String, Object> body = new HashMap<>();
        body.put("p_operation", operation);
        body.put("p_actor", actor);
        body.put("p_arguments", arguments);
        // Explicit exception to ordinary asUser forwarding: migration 063 exposes only this
        // service_role-only RPC, with actor/ownership checks inside one database transaction.
        // No generic table query or caller-controlled RPC name is available through this port.
        String rpc = "ranked_directory".equals(operation) ? "consultation_ranked_directory_api"
                : "profile".equals(operation) ? "consultation_profile_api"
                : CHAT_OPERATIONS.contains(operation) ? "consultation_chat_api" : "consultation_request_api";
        return clients.asAdmin().post().uri("/rest/v1/rpc/" + rpc)
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
    }
}
