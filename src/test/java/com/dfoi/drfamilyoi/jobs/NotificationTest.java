package com.dfoi.drfamilyoi.jobs;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class NotificationTest {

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
