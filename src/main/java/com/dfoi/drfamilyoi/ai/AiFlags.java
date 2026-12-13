package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Chat questions Admin should look at (migration 131, {@code ai_flagged_messages}): a drugging
 * question caught by {@link SafetyRules#drugging} ({@code RULE}) or one Gemini refused
 * ({@code PROVIDER}). The app saves the chat history itself, so the row keeps its own copy of
 * the question. Best effort: a failed write is logged, the user still gets the fixed reply.
 */
@Component
public class AiFlags {

    static final int MAX_MESSAGE = 2000;
    private static final Logger log = LoggerFactory.getLogger(AiFlags.class);

    private final SupabaseClients supabase;

    public AiFlags(SupabaseClients supabase) {
        this.supabase = supabase;
    }

    /** @param source {@code RULE} or {@code PROVIDER}; @param reason the rule name or Google's code */
    public void record(String userId, String source, String reason, String message, String model) {
        try {
            String text = message.length() > MAX_MESSAGE ? message.substring(0, MAX_MESSAGE) : message;
            supabase.asAdmin().post().uri("/rest/v1/ai_flagged_messages")
                    .header("Prefer", "return=minimal")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("user_id", userId, "source", source, "reason", reason, "message", text,
                            "model", model == null ? "" : model))
                    .retrieve().toBodilessEntity();
        } catch (RuntimeException e) {
            log.error("[ai/flags] write failed user={} reason={}: {}", userId, reason, e.getMessage());
        }
    }
}
