package com.dfoi.drfamilyoi.jobs;

import java.util.Objects;
import java.util.Map;

/**
 * One push. {@code data} values must be strings — FCM rejects numbers, and the failure comes back as an opaque 400.
 *
 * @param channel the Android channel the app created for it: {@link #REMINDERS} rings like an alarm, a family
 *                invite has its own ({@code FamilyInviteService.CHANNEL})
 */
public record Notification(String token, String title, String body, Map<String, String> data, String channel) {

    public static final String REMINDERS = "medication_reminders";

    public Notification(String token, String title, String body, Map<String, String> data) {
        this(token, title, body, data, REMINDERS);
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
        if (isDataOnly()) {
            return Map.of("message", Map.of("token", token, "data", data, "android", Map.of("priority", "HIGH")));
        }
        return Map.of("message", Map.of(
                "token", token,
                "notification", Map.of("title", title, "body", body),
                "data", data == null ? Map.of() : data,
                "android", Map.of(
                        "priority", "HIGH",
                        // The app creates every channel at startup (push_notification_service.dart).
                        "notification", Map.of("channel_id", channel))));
    }

    public Notification {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(body, "body");
        data = data == null ? Map.of() : Map.copyOf(data);
        channel = channel == null ? REMINDERS : channel;
    }
}
