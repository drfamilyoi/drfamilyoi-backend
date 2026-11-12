package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** DFOI-376: one new quick-match request per patient per 15 s. */
class PlanCallCooldownTest {

    static final String PAT = "00000000-0000-0000-0000-00000000000a";
    static final String OTHER = "00000000-0000-0000-0000-00000000000b";
    final JsonMapper json = JsonMapper.builder().build();
    final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-12T03:00:00Z"));
    final Clock clock = new Clock() {
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now.get(); }
    };
    final ConsultationRpc rpc = mock(ConsultationRpc.class);
    final PlanCallService service = new PlanCallService(rpc, mock(FcmClient.class), clock);

    private void answers(boolean existing) {
        when(rpc.call(eq("plan_call_create"), any())).thenReturn(
                json.readTree("{\"id\":\"r1\",\"status\":\"OPEN\",\"existing\":" + existing + ",\"pharmacistTokens\":[]}"));
    }

    private void tick(long seconds) {
        now.set(now.get().plusSeconds(seconds));
    }

    @Test
    void blockedFor15sThenAllowed() {
        answers(false);
        service.create(PAT, null);
        tick(14);
        HttpError e = assertThrows(HttpError.class, () -> service.create(PAT, null));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, e.getStatus());
        tick(1);
        service.create(PAT, null);
        verify(rpc, times(2)).call(eq("plan_call_create"), any());
    }

    @Test
    void aChosenPharmacistShareTheSameClock() {
        answers(false);
        service.create(PAT, null);
        assertThrows(HttpError.class, () -> service.create(PAT, "00000000-0000-0000-0000-0000000000a1"));
    }

    @Test
    void anAlreadyOpenRequestComingBackDoesNotStartTheClock() {
        answers(true);
        service.create(PAT, null);
        service.create(PAT, null);
        verify(rpc, times(2)).call(eq("plan_call_create"), any());
    }

    @Test
    void eachPatientHasTheirOwnClock() {
        answers(false);
        service.create(PAT, null);
        service.create(OTHER, null);
        verify(rpc, times(2)).call(eq("plan_call_create"), any());
    }

    @Test
    void aRefusedCreateDoesNotStartTheClock() {
        when(rpc.call(eq("plan_call_create"), any())).thenThrow(new HttpError(HttpStatus.CONFLICT, "no plan calls left"))
                .thenReturn(json.readTree("{\"id\":\"r1\",\"status\":\"OPEN\",\"existing\":false}"));
        assertThrows(HttpError.class, () -> service.create(PAT, null));
        service.create(PAT, null);
    }
}
