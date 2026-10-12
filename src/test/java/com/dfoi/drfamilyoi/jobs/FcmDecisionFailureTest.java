package com.dfoi.drfamilyoi.jobs;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Decision delivery classification only: no credentials, OAuth, Firebase or Supabase calls. */
class FcmDecisionFailureTest {
    final FcmClient client = new FcmClient(mock(JobsProperties.class), new ObjectMapper(), RestClient.builder());

    @Test void explicitFirebaseUnregisteredDetailIsDead() {
        assertTrue(client.isUnregistered("{\"error\":{\"details\":[{\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\",\"errorCode\":\"UNREGISTERED\"}]}}"));
    }
    @Test void genericPayloadOrProjectFailureDoesNotEndDecisionRetry() {
        assertFalse(client.isUnregistered("{\"error\":{\"code\":400,\"status\":\"INVALID_ARGUMENT\"}}"));
        assertFalse(client.isUnregistered("{\"error\":{\"code\":404,\"status\":\"NOT_FOUND\"}}"));
        assertFalse(client.isUnregistered("{\"error\":{\"details\":[{\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\",\"errorCode\":\"INVALID_ARGUMENT\"}]}}"));
        assertFalse(client.isUnregistered("{\"error\":{\"details\":[{\"@type\":\"untrusted.Error\",\"errorCode\":\"UNREGISTERED\"}]}}"));
    }
    @Test void unknownResponseRemainsRetryable() {
        assertFalse(client.isUnregistered(null));
        assertFalse(client.isUnregistered("not json"));
        assertFalse(client.isUnregistered("{}"));
    }
}
