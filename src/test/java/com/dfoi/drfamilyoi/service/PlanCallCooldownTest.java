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

/** DFOI-376: after a patient cancels a quick-match request, no new one for 30 seconds (Huy, 12/11: the clock starts at cancel). */
class PlanCallCooldownTest {

    static final String PAT = "00000000-0000-0000-0000-00000000000a";
    static final String OTHER = "00000000-0000-0000-0000-00000000000b";
    static final String REQ = "50000000-0000-0000-0000-000000000001";
    final JsonMapper json = JsonMapper.builder().build();
    final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-12T03:00:00Z"));
    final Clock clock = new Clock() {
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now.get(); }
    };
    final ConsultationRpc rpc = mock(ConsultationRpc.class);
    final PlanCallService service = new PlanCallService(rpc, mock(FcmClient.class), clock);

    {
        when(rpc.call(eq("plan_call_create"), any())).thenReturn(
                json.readTree("{\"id\":\"" + REQ + "\",\"status\":\"OPEN\",\"existing\":false,\"pharmacistTokens\":[]}"));
    }

    private void cancelAnswers(String status) {
        when(rpc.call(eq("plan_call_cancel"), any()))
                .thenReturn(json.readTree("{\"id\":\"" + REQ + "\",\"status\":\"" + status + "\"}"));
    }

    private void tick(long seconds) {
        now.set(now.get().plusSeconds(seconds));
    }

    @Test
    void creatingAgainWithoutCancellingIsNeverBlocked() {
        service.create(PAT, null);
        service.create(PAT, null);
        verify(rpc, times(2)).call(eq("plan_call_create"), any());
    }

    @Test
    void afterACancelBlockedFor30SecondsThenAllowed() {
        cancelAnswers("CANCELLED");
        service.create(PAT, null);
        tick(60); // the clock starts at cancel, not at create
        service.cancel(PAT, REQ);
        tick(29);
        HttpError e = assertThrows(HttpError.class, () -> service.create(PAT, null));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, e.getStatus());
        tick(1);
        service.create(PAT, null);
        verify(rpc, times(2)).call(eq("plan_call_create"), any());
    }

    @Test
    void aChosenPharmacistSharesTheSameClock() {
        cancelAnswers("CANCELLED");
        service.cancel(PAT, REQ);
        assertThrows(HttpError.class, () -> service.create(PAT, "00000000-0000-0000-0000-0000000000a1"));
    }

    @Test
    void aCancelThatFoundTheRequestAcceptedOrExpiredDoesNotStartTheClock() {
        cancelAnswers("ACCEPTED");
        service.cancel(PAT, REQ);
        service.create(PAT, null);
        cancelAnswers("EXPIRED");
        service.cancel(PAT, REQ);
        service.create(PAT, null);
        verify(rpc, times(2)).call(eq("plan_call_create"), any());
    }

    @Test
    void eachPatientHasTheirOwnClock() {
        cancelAnswers("CANCELLED");
        service.cancel(PAT, REQ);
        service.create(OTHER, null);
        verify(rpc, times(1)).call(eq("plan_call_create"), any());
    }
}
