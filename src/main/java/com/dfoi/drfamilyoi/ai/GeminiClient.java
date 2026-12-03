package com.dfoi.drfamilyoi.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The provider call. Gemini because the prototype masthead already says GEMINI.
 * Swapping it is this one class plus the env var name; do not build a provider
 * abstraction for a second provider nobody has asked for.
 */
@Component
public class GeminiClient {

    /** Without this a hung provider holds a worker until the platform gives up. */
    static final Duration TIMEOUT = Duration.ofSeconds(30);

    private static final Logger log = LoggerFactory.getLogger(GeminiClient.class);

    private final AiProperties props;
    private final RestClient http;
    /** The other route ({@code GEMINI_FALLBACK_URL}); null on the fallback client itself. */
    private final GeminiClient fallback;

    @Autowired
    public GeminiClient(AiProperties props, RestClient.Builder builder) {
        this(props, client(builder, props.geminiBaseUrl(), props.geminiProxySecret()),
                new GeminiClient(props, client(builder, props.geminiFallbackUrl(), props.geminiProxySecret()), null));
    }

    private GeminiClient(AiProperties props, RestClient http, GeminiClient fallback) {
        this.props = props;
        this.http = http;
        this.fallback = fallback;
    }

    /** The same client over the second route, for the app's one retry after a 502. */
    public GeminiClient fallback() {
        return fallback == null ? this : fallback;
    }

    private static RestClient client(RestClient.Builder builder, String baseUrl, String secret) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(TIMEOUT);
        boolean proxy = !AiProperties.GOOGLE.equals(baseUrl) && secret != null && !secret.isBlank();
        return builder.clone()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .defaultHeaders(h -> { if (proxy) h.set("x-proxy-secret", secret); })
                .build();
    }

    /**
     * One generateContent call with function calling forced: {@code mode ANY}
     * means the model must reply with a call to one of {@code allowed}.
     *
     * @return the candidate's {@code content}; the caller sends it back verbatim on the next call
     * @throws RuntimeException on any provider failure — the caller logs it and answers a generic 502
     */
    public JsonNode generate(String system, List<JsonNode> contents, JsonNode tools, List<String> allowed) {
        Map<String, Object> request = Map.of(
                "systemInstruction", Map.of("parts", List.of(Map.of("text", system))),
                "contents", contents,
                "tools", tools,
                // ponytail: fixed "low". Gemini 3's default "high" pushed an interaction
                // question past TIMEOUT in the evals; the Verifier, not the model's
                // thinking, is the safety net. Make it a property if it ever needs tuning.
                "generationConfig", Map.of("thinkingConfig", Map.of("thinkingLevel", "low")),
                "toolConfig", Map.of("functionCallingConfig", Map.of(
                        "mode", "ANY",
                        "allowedFunctionNames", allowed)));

        return post(request);
    }

    /**
     * One generateContent call over an inline image with structured output: the reply is
     * JSON in {@code schema}'s shape. No tools. Used by the prescription reader (DFOI-41).
     *
     * @return the JSON text of the reply
     * @throws RuntimeException on any provider failure, as {@link #generate}
     */
    public String readImage(String system, String prompt, String mimeType, byte[] image, Map<String, Object> schema) {
        Map<String, Object> request = Map.of(
                "systemInstruction", Map.of("parts", List.of(Map.of("text", system))),
                "contents", List.of(Map.of("role", "user", "parts", List.of(
                        Map.of("inlineData", Map.of("mimeType", mimeType,
                                "data", Base64.getEncoder().encodeToString(image))),
                        Map.of("text", prompt)))),
                // Copying text off a photo, not reasoning: low thinking. No temperature: deprecated
                // since 21/07/2026, ignored by Gemini 4 (out-of-range values are a 400).
                "generationConfig", Map.of(
                        "responseMimeType", "application/json",
                        "responseSchema", schema,
                        "thinkingConfig", Map.of("thinkingLevel", "low")));
        return post(request).path("parts").path(0).path("text").asString("");
    }

    private JsonNode post(Map<String, Object> request) {
        JsonNode body = http.post()
                .uri("/v1beta/models/{model}:generateContent", props.geminiModel())
                .header("x-goog-api-key", props.geminiApiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    throw new IllegalStateException("gemini " + res.getStatusCode().value() + ": "
                            + new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8));
                })
                .body(JsonNode.class);

        // Token counts per call, so the real cost shows up in the Render logs.
        if (body != null) log.info("gemini {} usage {}", props.geminiModel(), body.path("usageMetadata"));

        String blocked = blockReason(body);
        if (blocked != null) throw new GeminiBlocked(blocked);
        JsonNode content = body == null ? null : body.path("candidates").path(0).path("content");
        // No parts and no safety reason: a finish reason we did not ask about.
        // Treat it as a failure rather than showing the user an empty bubble.
        if (content == null || content.path("parts").isEmpty()) {
            throw new IllegalStateException("gemini returned no content: " + body);
        }
        return content;
    }

    private static final Set<String> SAFETY_FINISH = Set.of("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII");

    /** Google's safety code when it refused this request, else null. */
    static String blockReason(JsonNode body) {
        if (body == null) return null;
        String prompt = body.path("promptFeedback").path("blockReason").asString("");
        if (!prompt.isEmpty()) return prompt;
        JsonNode candidate = body.path("candidates").path(0);
        String finish = candidate.path("finishReason").asString("");
        return candidate.path("content").path("parts").isEmpty() && SAFETY_FINISH.contains(finish) ? finish : null;
    }
}
