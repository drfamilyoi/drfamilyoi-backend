package com.dfoi.drfamilyoi.dto.request;

import com.dfoi.drfamilyoi.exception.HttpError;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/** One turn of the transcript the client sends. {@code role} is {@code user} or {@code assistant}. */
public record ChatMessage(String role, String content) {

    static final int MAX_MESSAGES = 20;
    static final int MAX_CHARS = 4000;

    /**
     * Validates the request body at the trust boundary. Every refusal is a 400
     * with a message that says what is wrong, because the client is ours.
     */
    public static List<ChatMessage> parse(JsonNode body) {
        JsonNode raw = body == null ? null : body.get("messages");
        if (raw == null || !raw.isArray()) throw HttpError.badRequest("messages must be an array");
        if (raw.isEmpty()) throw HttpError.badRequest("messages must not be empty");
        if (raw.size() > MAX_MESSAGES) throw HttpError.badRequest("at most " + MAX_MESSAGES + " messages");

        List<ChatMessage> out = new ArrayList<>(raw.size());
        for (JsonNode m : raw) {
            String role = m.isObject() && m.get("role") != null && m.get("role").isString() ? m.get("role").asString() : null;
            JsonNode content = m.isObject() ? m.get("content") : null;
            if (!"user".equals(role) && !"assistant".equals(role)) {
                throw HttpError.badRequest("each message needs role \"user\" or \"assistant\"");
            }
            if (content == null || !content.isString() || content.asString().isBlank()) {
                throw HttpError.badRequest("each message needs non-empty string content");
            }
            if (content.asString().length() > MAX_CHARS) {
                throw HttpError.badRequest("message over " + MAX_CHARS + " characters");
            }
            out.add(new ChatMessage(role, content.asString()));
        }
        // A trailing assistant turn means the client is asking the model to talk
        // to itself — usually a replay bug, and it bills us for it.
        if (!out.get(out.size() - 1).role().equals("user")) {
            throw HttpError.badRequest("last message must be from the user");
        }
        return out;
    }
}
