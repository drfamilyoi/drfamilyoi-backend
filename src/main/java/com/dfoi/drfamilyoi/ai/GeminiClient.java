package com.dfoi.drfamilyoi.ai;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * The provider call. Gemini because the prototype masthead already says GEMINI.
 * Swapping it is this one class plus the env var name; do not build a provider
 * abstraction for a second provider nobody has asked for.
 */
@Component
public class GeminiClient {

    /** Without this a hung provider holds a worker until the platform gives up. */
    static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final AiProperties props;
    private final RestClient http;

    public GeminiClient(AiProperties props, RestClient.Builder builder) {
        this.props = props;
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(TIMEOUT);
        this.http = builder.clone()
                .baseUrl("https://generativelanguage.googleapis.com")
                .requestFactory(factory)
                .build();
    }

    /** @throws RuntimeException on any provider failure — the caller logs it and answers a generic 502 */
    public String ask(String system, List<ChatMessage> messages) {
        Map<String, Object> request = Map.of(
                "system_instruction", Map.of("parts", List.of(Map.of("text", system))),
                "contents", messages.stream().map(m -> Map.of(
                        "role", m.role().equals("assistant") ? "model" : "user",
                        "parts", List.of(Map.of("text", m.content())))).toList());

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

        JsonNode text = body == null ? null : body.path("candidates").path(0).path("content").path("parts").path(0).path("text");
        // Empty means a safety block or a finish reason we did not ask about. Treat
        // it as a failure rather than showing the user an empty bubble.
        if (text == null || !text.isString() || text.asString().isEmpty()) {
            throw new IllegalStateException("gemini returned no text: " + body);
        }
        return text.asString();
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
                "toolConfig", Map.of("functionCallingConfig", Map.of(
                        "mode", "ANY",
                        "allowedFunctionNames", allowed)));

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

        JsonNode content = body == null ? null : body.path("candidates").path(0).path("content");
        // No parts means a safety block or a finish reason we did not ask about.
        // Treat it as a failure rather than showing the user an empty bubble.
        if (content == null || content.path("parts").isEmpty()) {
            throw new IllegalStateException("gemini returned no content: " + body);
        }
        return content;
    }
}
