package com.dfoi.drfamilyoi.jobs;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Pure error parsing only: no service-account credentials, OAuth or FCM call. */
class FcmClientErrorTest {
    final FcmClient client=new FcmClient(mock(JobsProperties.class),new ObjectMapper(),RestClient.builder());
    @Test void onlyExplicitUnregisteredMeansDeadToken() {
        assertTrue(client.isUnregistered("{\"error\":{\"details\":[{\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\",\"errorCode\":\"UNREGISTERED\"}]}}"));
        assertFalse(client.isUnregistered("{\"error\":{\"code\":404,\"status\":\"NOT_FOUND\"}}"));
        assertFalse(client.isUnregistered("{\"error\":{\"details\":[{\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\",\"errorCode\":\"INVALID_ARGUMENT\"}]}}"));
        assertFalse(client.isUnregistered("not json"));assertFalse(client.isUnregistered(null));
    }
    @Test void retryAfterIsSafeAndFailuresAreSanitized() {
        assertEquals(120,FcmClient.retryAfterSeconds("120"));assertEquals(0,FcmClient.retryAfterSeconds("bad"));
        assertEquals(0,FcmClient.retryAfterSeconds(null));assertEquals(0,FcmClient.retryAfterSeconds("-1"));
        assertEquals(0,FcmClient.retryAfterSeconds("Mon, 01 Jan 2001 00:00:00 GMT"));
        assertEquals("fcm send failed (HTTP 503)",new FcmClient.RetryableFailure(503,10).getMessage());
    }
}
