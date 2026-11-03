package com.dfoi.drfamilyoi.jobs;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * DFOI-361: one row in {@code notifications} (089) per server notification, so a dismissed or never-delivered
 * push can be read again. {@link FcmClient} records every visible push it sends; a sender that skips the push for
 * want of a token calls {@link #record} itself, which is what lets accounts without a token have an inbox.
 * Broadcasts are recorded by a trigger on broadcast_deliveries, not here. Never throws.
 */
@Component
public class Inbox {
    private static final Logger log = LoggerFactory.getLogger(Inbox.class);
    static final Set<String> EPHEMERAL = Set.of("INCOMING_CALL", "CALL_ENDED", "CALL_ANSWERED", "CONSULTATION_MESSAGE", "CONSULT_MESSAGE", "BROADCAST");

    private final SupabaseClients supabase;

    public Inbox(SupabaseClients supabase) { this.supabase = supabase; }

    /** @param userId recipient when known; null → 089 resolves it from {@code data} ids or the token */
    public void record(String userId, String token, String title, String body, Map<String, String> data) {
        String type = data == null ? null : data.get("type");
        if (type == null || EPHEMERAL.contains(type) || title == null || title.isBlank()) return;
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("p_user", userId);
        args.put("p_type", type);
        args.put("p_title", title);
        args.put("p_body", body);
        args.put("p_data", data);
        args.put("p_token", token);
        try {
            supabase.asAdmin().post().uri("/rest/v1/rpc/record_notification")
                    .contentType(MediaType.APPLICATION_JSON).body(args).retrieve().toBodilessEntity();
        } catch (RuntimeException e) {
            log.warn("[inbox] {} not recorded: {}", type, e.getClass().getSimpleName());
        }
    }

    public void recordPush(Notification n) {
        if (n.isDataOnly()) return;
        record(null, n.token(), n.title(), n.body(), n.data());
    }
}
