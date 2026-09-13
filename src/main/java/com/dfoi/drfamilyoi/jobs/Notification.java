package com.dfoi.drfamilyoi.jobs;

import java.util.Objects;
import java.util.Map;

/** One push. {@code data} values must be strings — FCM rejects numbers, and the failure comes back as an opaque 400. */
public record Notification(String token, String title, String body, Map<String, String> data) {

    /** The FCM v1 message body. Pure, so the shape is testable without a network. */
    public Map<String, Object> toMessage() {
        return Map.of("message", Map.of(
                "token", token,
                "notification", Map.of("title", title, "body", body),
                "data", data == null ? Map.of() : data,
                "android", Map.of(
                        "priority", "HIGH",
                        // Taps land on the "today" screen; the client maps this channel.
                        "notification", Map.of("channel_id", "medication_reminders"))));
    }

    public Notification {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(body, "body");
        data = data == null ? Map.of() : Map.copyOf(data);
    }
}
