package com.dfoi.drfamilyoi.jobs;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class NotificationTest {
    @Test
    @SuppressWarnings("unchecked")
    void offerDeliveryExpiresOnBothPlatforms() {
        Instant now = Instant.parse("2026-12-03T06:00:00Z");
        Instant deadline = now.plusSeconds(30);
        var n = new Notification("token", "Offer", "Open the request", Map.of(), "consultations", deadline);
        Map<String, Object> message = (Map<String, Object>) n.toMessage(now.plusSeconds(5)).get("message");
        assertEquals("HIGH", ((Map<?, ?>) message.get("android")).get("priority"));
        assertEquals("25s", ((Map<?, ?>) message.get("android")).get("ttl"));
        assertEquals(Map.of("headers", Map.of("apns-expiration", Long.toString(deadline.getEpochSecond()))),
                message.get("apns"));
    }


    @Test
    @SuppressWarnings("unchecked")
    void dataOnlyHasNoTrayNotification() {
        Map<String, Object> message = (Map<String, Object>) Notification
                .dataOnly("tok", Map.of("type", "CALL_ENDED", "callId", "c")).toMessage().get("message");
        assertFalse(message.containsKey("notification"));
        assertEquals(Map.of("type", "CALL_ENDED", "callId", "c"), message.get("data"));
        assertEquals(Map.of("priority", "HIGH"), message.get("android"));
        assertEquals("tok", message.get("token"));
    }
}
