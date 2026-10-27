package com.dfoi.drfamilyoi.consultation;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * DFOI-308 (D19): what a consultation with each pharmacist costs, from {@code consultation_fees(uuid[])} (082).
 * The price is the database's; this only reshapes it for the directory, the profile and the slots.
 */
@Component
public class ConsultationFees {
    private static final Logger log = LoggerFactory.getLogger(ConsultationFees.class);
    private final SupabaseClients supabase;

    public ConsultationFees(SupabaseClients supabase) { this.supabase = supabase; }

    /** id → {@code {tier, multiplier, feeVnd}}; a pharmacist without a price (not approved, suspended) is absent. */
    public Map<String, JsonNode> of(Collection<String> pharmacistIds) {
        if (pharmacistIds.isEmpty()) return Map.of();
        JsonNode rows;
        try {
            rows = supabase.asAdmin().post().uri("/rest/v1/rpc/consultation_fees")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("p_pharmacists", List.copyOf(pharmacistIds)))
                    .retrieve().body(JsonNode.class);
        } catch (RuntimeException e) {
            log.warn("[consultations/fees] {}", e.toString());
            throw new ConsultationFailure(502, 4008, "consultation service unavailable");
        }
        Map<String, JsonNode> out = new HashMap<>();
        if (rows == null) return out;
        for (JsonNode row : rows) {
            ObjectNode fee = JsonNodeFactory.instance.objectNode();
            fee.set("tier", row.path("tier"));
            fee.set("multiplier", row.path("multiplier"));
            fee.set("feeVnd", row.path("fee_vnd"));
            out.put(row.path("pharmacist_id").asString(""), fee);
        }
        return out;
    }
}
