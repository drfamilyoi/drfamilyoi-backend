package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.Map;

/**
 * DFOI-318: the plan's AI chat message limit, held in Supabase (migration 102). One message is
 * reserved before Gemini is called and given back when the answer fails, so only answered
 * messages count. Both calls are {@code service_role}: the counter is never in the client's reach.
 *
 * <p>Not the {@link SpendCap}: that one is the per-hour anti-abuse cap and stays in front of this.
 */
@Component
public class AiQuota {

    private static final Logger log = LoggerFactory.getLogger(AiQuota.class);

    private final SupabaseClients supabase;

    public AiQuota(SupabaseClients supabase) {
        this.supabase = supabase;
    }

    /**
     * {@code ai_quota_reserve}'s answer. {@code pool} OWN | GROUP | FREE, {@code period} DAY | WEEK,
     * {@code resetsAt} ISO-8601 (null for a Free window that has not started), {@code upgradeTo} the
     * next plan to offer or null on the highest one.
     */
    public record Reservation(boolean allowed, String usageId, String pool, String period, Integer limit,
                              Integer remaining, String resetsAt, String plan, String upgradeTo) {

        static Reservation from(JsonNode r) {
            return new Reservation(r.path("allowed").asBoolean(false), text(r, "usageId"), text(r, "pool"),
                    text(r, "period"), number(r, "limit"), number(r, "remaining"), text(r, "resetsAt"),
                    text(r, "plan"), text(r, "upgradeTo"));
        }

        private static String text(JsonNode r, String field) {
            JsonNode n = r.path(field);
            return n.isString() ? n.asString() : null;
        }

        private static Integer number(JsonNode r, String field) {
            JsonNode n = r.path(field);
            return n.isNumber() ? n.asInt() : null;
        }
    }

    /** Reserves one message for {@code userId}, or says why not. Throws when Supabase cannot answer. */
    public Reservation reserve(String userId) {
        JsonNode r = supabase.asAdmin().post().uri("/rest/v1/rpc/ai_quota_reserve")
                .contentType(MediaType.APPLICATION_JSON).body(Map.of("p_user", userId))
                .retrieve().body(JsonNode.class);
        if (r == null || r.isNull()) throw new IllegalStateException("ai_quota_reserve returned nothing");
        return Reservation.from(r);
    }

    /**
     * Gives a reserved message back (the answer failed). Never throws: it runs while another error
     * is on its way out, and that error is the one the caller must see.
     */
    public void giveBack(String usageId) {
        if (usageId == null) return;
        try {
            supabase.asAdmin().post().uri("/rest/v1/rpc/ai_quota_return")
                    .contentType(MediaType.APPLICATION_JSON).body(Map.of("p_usage", usageId))
                    .retrieve().toBodilessEntity();
        } catch (RuntimeException e) {
            log.warn("[ai/quota] message {} not given back: {}", usageId, e.getClass().getSimpleName());
        }
    }
}
