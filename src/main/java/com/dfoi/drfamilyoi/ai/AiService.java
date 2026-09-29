package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * {@code POST /ai/chat} — the assistant behind S28, and the endpoint that holds
 * a real secret.
 *
 * Why it is on the server: the LLM provider key is metered money and cannot
 * ship in an APK. That is the whole justification. The health-profile lookup
 * could happen on the client — it happens here only because the prompt is
 * built here, and it goes through the caller's own token, so RLS still decides
 * what this endpoint can see.
 *
 * Stateless: the client sends the transcript. There is no table for AI chats.
 */
@Service
public class AiService {

    private static final Logger log = LoggerFactory.getLogger(AiService.class);
    private static final ParameterizedTypeReference<List<HealthProfile>> PROFILES = new ParameterizedTypeReference<>() {};

    private final AiProperties props;
    private final SupabaseClients supabase;
    private final SpendCap cap;
    private final GeminiClient gemini;
    private final ObjectMapper json;

    public AiService(AiProperties props, SupabaseClients supabase, SpendCap cap, GeminiClient gemini, ObjectMapper json) {
        this.props = props;
        this.supabase = supabase;
        this.cap = cap;
        this.gemini = gemini;
        this.json = json;
    }

    public String chat(Jwt jwt, JsonNode body) {
        // Checked per request, not at boot: a missing LLM key must not stop the
        // service from coming up and answering /health.
        if (!props.configured()) throw new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "ai is not configured");

        List<ChatMessage> messages = ChatMessage.parse(body);
        if (cap.overQuota(jwt.getSubject())) throw new HttpError(HttpStatus.TOO_MANY_REQUESTS, "too many requests");

        // No row is normal (the user has not filled S09 in yet) and the prompt
        // handles it. An actual error is not: answering a medication question
        // while silently blind to the user's allergies is the one failure worth
        // refusing — a PostgrestException here surfaces as a 502.
        List<HealthProfile> rows = supabase.asUser(jwt).get()
                .uri(u -> u.path("/rest/v1/health_profiles")
                        .queryParam("select", "date_of_birth,gender,weight_kg,height_cm,medical_data")
                        .queryParam("user_id", "eq." + jwt.getSubject())
                        .build())
                .retrieve().body(PROFILES);
        HealthProfile profile = rows == null || rows.isEmpty() ? null : rows.get(0);

        try {
            return gemini.ask(SystemPrompt.build(profile, List.of(), json), messages);
        } catch (RuntimeException e) {
            // The provider body can carry quota and key details — log it, never ship it.
            log.error("[ai/chat] {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "assistant unavailable");
        }
    }
}
