package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** DFOI-492 (migration 168): "Tư vấn ngay" moves to the next pharmacist; the BE pushes whoever it moved to, once. */
class PlanCallHandoffTest {

    static final String PAT = "00000000-0000-0000-0000-00000000000a";
    static final String PHARM = "00000000-0000-0000-0000-00000000000b";
    static final String REQ = "50000000-0000-0000-0000-000000000001";
    final JsonMapper json = JsonMapper.builder().build();
    final ConsultationRpc rpc = mock(ConsultationRpc.class);
    final FcmClient fcm = mock(FcmClient.class);
    final PlanCallService service = new PlanCallService(rpc, fcm, Clock.systemUTC());

    @Test
    void quickCreateSendsPQuick() {
        when(rpc.call(eq("quoted_plan_call_create"), any())).thenReturn(
                json.readTree("{\"id\":\"" + REQ + "\",\"status\":\"OPEN\",\"pharmacistTokens\":[\"t1\"]}"));
        service.create(PAT, PHARM, "Đau đầu", null, List.of(), 3L, false, false, true);
        verify(rpc).call(eq("quoted_plan_call_create"), argThat((Map<String, Object> m) -> Boolean.TRUE.equals(m.get("p_quick"))));
        verify(fcm).send(argThat(n -> n.token().equals("t1") && n.expiresAt() != null));
    }

    @Test
    void directQuotedCreateOmitsPQuick() {
        when(rpc.call(eq("quoted_plan_call_create"), any())).thenReturn(
                json.readTree("{\"id\":\"" + REQ + "\",\"status\":\"OPEN\",\"pharmacistTokens\":[]}"));
        service.create(PAT, PHARM, "Đau đầu", null, List.of(), 3L, false, false);
        verify(rpc).call(eq("quoted_plan_call_create"), argThat((Map<String, Object> m) -> !m.containsKey("p_quick")));
    }

    @Test
    void continuedSearchPassesTheOriginalRequestToTheDatabase() {
        when(rpc.call(eq("continue_quoted_plan_call"), any())).thenReturn(json.readTree("""
                {"id":"%s","status":"OPEN","waitedSeconds":42,"pharmacistTokens":[]}
                """.formatted(PHARM)));
        var result = service.create(PAT, PHARM, "Đau đầu", null, List.of(), 3L, false, false, true, REQ);
        verify(rpc).call(eq("continue_quoted_plan_call"), argThat(args ->
                PAT.equals(args.get("p_actor")) && REQ.equals(args.get("p_previous")) && !args.containsKey("p_quick")));
        assertEquals(42, result.path("waitedSeconds").asInt());
    }

    @Test
    void detailOfAMovedQuickRequestPushesTheNewPharmacist() {
        when(rpc.call(eq("plan_call_detail"), any())).thenReturn(
                json.readTree("{\"id\":\"" + REQ + "\",\"status\":\"OPEN\",\"quick\":true,\"handoffs\":1}"));
        when(rpc.call(eq("claim_quick_offer_push"), any())).thenReturn(
                json.readTree("{\"requestId\":\"" + REQ + "\",\"pharmacistTokens\":[\"t2\"]}"));
        var r = service.detail(PAT, REQ);
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("t2", sent.getValue().token());
        assertEquals(PlanCallService.REQUEST, sent.getValue().data().get("type"));
        assertFalse(r.has("pharmacistTokens"), "tokens never reach the app");
    }

    @Test
    void detailOfANormalRequestDoesNotClaim() {
        when(rpc.call(eq("plan_call_detail"), any())).thenReturn(
                json.readTree("{\"id\":\"" + REQ + "\",\"status\":\"OPEN\",\"quick\":false,\"handoffs\":0}"));
        service.detail(PAT, REQ);
        verify(rpc, never()).call(eq("claim_quick_offer_push"), any());
    }

    @Test
    void workerDispatchesClaimedOffersWithTheirOriginalDeadline() {
        when(rpc.call("process_quick_offers", Map.of())).thenReturn(json.readTree("""
                [{"requestId":"%s","offerExpiresAt":"2026-12-03T06:00:30Z","pharmacistTokens":["t4"]}]
                """.formatted(REQ)));
        service.processQuickOffers();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("t4", sent.getValue().token());
        assertEquals(Instant.parse("2026-12-03T06:00:30Z"), sent.getValue().expiresAt());
    }

    @Test
    void rejectPushesWhoeverTheRequestMovedTo() {
        when(rpc.call(eq("plan_call_reject"), any())).thenReturn(json.readTree("{\"id\":\"" + REQ + "\",\"rejected\":true}"));
        when(rpc.call(eq("claim_quick_offer_push"), any())).thenReturn(
                json.readTree("{\"requestId\":\"" + REQ + "\",\"pharmacistTokens\":[\"t3\"]}"));
        service.reject(PHARM, REQ);
        verify(fcm).send(argThat(n -> n.token().equals("t3")));
    }

    @Test
    void aFailingClaimNeverFailsTheReject() {
        when(rpc.call(eq("plan_call_reject"), any())).thenReturn(json.readTree("{\"id\":\"" + REQ + "\",\"rejected\":true}"));
        when(rpc.call(eq("claim_quick_offer_push"), any())).thenThrow(new RuntimeException("down"));
        assertEquals(true, service.reject(PHARM, REQ).path("rejected").asBoolean());
    }
}
