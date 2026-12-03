package com.dfoi.drfamilyoi.jobs;

import java.util.Objects;
import java.util.Map;
import java.util.HashMap;
import java.time.Duration;
import java.time.Instant;

/**
 * One push. {@code data} values must be strings — FCM rejects numbers, and the failure comes back as an opaque 400.
 *
 * @param channel the Android channel the app created for it: {@link #REMINDERS} rings like an alarm, a family
 *                invite has its own ({@code FamilyInviteService.CHANNEL})
 */
public record Notification(String token, String title, String body, Map<String, String> data, String channel,
                           Instant expiresAt) {

    public static final String REMINDERS = "medication_reminders";

    public Notification(String token, String title, String body, Map<String, String> data) {
        this(token, title, body, data, REMINDERS);
    }

    public Notification(String token, String title, String body, Map<String, String> data, String channel) {
        this(token, title, body, data, channel, null);
    }

    /**
     * No tray notification, only {@code data} for the app's handler — e.g. {@code CALL_ENDED}, which dismisses a
     * still-ringing incoming call instead of showing a second notification.
     */
    public static Notification dataOnly(String token, Map<String, String> data) {
        return new Notification(token, "", "", data, null);
    }

    public boolean isDataOnly() {
        return title.isEmpty() && body.isEmpty();
    }

    /** The FCM v1 message body. Pure, so the shape is testable without a network. */
    public Map<String, Object> toMessage() {
        return toMessage(Instant.now());
    }

    Map<String, Object> toMessage(Instant now) {
        if (isDataOnly()) {
            return Map.of("message", Map.of("token", token, "data", data, "android", Map.of("priority", "HIGH")));
        }
        Map<String, Object> android = new HashMap<>(Map.of("priority", "HIGH",
                "notification", Map.of("channel_id", channel)));
        Map<String, Object> message = new HashMap<>(Map.of(
                "token", token,
                "notification", Map.of("title", title, "body", body),
                "data", data,
                "android", android));
        if (expiresAt != null) {
            android.put("ttl", Math.max(0, Duration.between(now, expiresAt).toSeconds()) + "s");
            message.put("apns", Map.of("headers", Map.of("apns-expiration", Long.toString(expiresAt.getEpochSecond()))));
        }
        return Map.of("message", message);
    }

    public Notification {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(body, "body");
        data = data == null ? Map.of() : Map.copyOf(data);
        channel = channel == null ? REMINDERS : channel;
    }
}
