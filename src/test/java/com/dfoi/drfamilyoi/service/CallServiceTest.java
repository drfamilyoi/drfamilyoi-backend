package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.call.ZegoProperties;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** Without ZegoCloud keys: 503 before the database is touched, so no call row exists that nobody can join. */
class CallServiceTest {

    static final String PAT = "00000000-0000-0000-0000-00000000000a";
    static final String ID = "10000000-0000-0000-0000-000000000001";

    @Test
    void unconfiguredAnswers503AndWritesNothing() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        CallService calls = new CallService(rpc, fcm, new ZegoProperties(null, null, null));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(HttpError.class,
                () -> calls.start(PAT, ID, "VOICE")).getStatus());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(HttpError.class,
                () -> calls.join(PAT, ID)).getStatus());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(HttpError.class,
                () -> calls.callback(Map.of("event", "room_login"))).getStatus());
        verifyNoInteractions(rpc, fcm);
    }

    @Test
    void aSecretOfTheWrongLengthIsNotConfigured() {
        assertEquals(false, new ZegoProperties(1L, "too-short", "x").configured());
        assertEquals(true, new ZegoProperties(1L, "0123456789abcdef0123456789abcdef", null).configured());
    }
}
