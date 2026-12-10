package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class PayoutServiceTest {

    static final String RPC = "https://example.supabase.co/rest/v1/rpc/";
    MockRestServiceServer db;
    FcmClient fcm = mock(FcmClient.class);
    Inbox inbox = mock(Inbox.class);
    PayoutGateway gateway = mock(PayoutGateway.class);
    PayoutService payouts;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients supabase = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        payouts = new PayoutService(supabase, new ConsultationRpc(supabase), fcm, gateway, inbox);
        when(fcm.send(any())).thenReturn(true);
    }

    private static String claim(String id) {
        return "{\"payoutId\":\"" + id + "\",\"pharmacistId\":\"ph\",\"period\":\"2026-09-01\",\"netVnd\":73500,\"attempt\":1,"
                + "\"bank\":{\"bankBin\":\"970436\",\"accountNumber\":\"0123456789\",\"accountHolderName\":\"NGUYEN D\"}}";
    }

    @Test
    void transfersEachClaimAndLabelsSimulatedPayout() {
        db.expect(once(), requestTo(RPC + "claim_due_payouts"))
                .andRespond(withSuccess("{\"payouts\":[" + claim("po1") + "]}", MediaType.APPLICATION_JSON));
        when(gateway.transfer(any())).thenReturn(new PayoutGateway.Transfer("SBPO-po1"));
        db.expect(once(), requestTo(RPC + "complete_payout"))
                .andExpect(jsonPath("$.p_payout").value("po1")).andExpect(jsonPath("$.p_gateway_ref").value("SBPO-po1"))
                .andRespond(withSuccess("{\"changed\":true,\"netVnd\":73500,\"period\":\"2026-09-01\","
                        + "\"accountNumber\":\"0123456789\",\"token\":\"tok-d\"}", MediaType.APPLICATION_JSON));

        Map<String, Object> out = payouts.run();

        assertEquals(Map.of("claimed", 1, "paid", 1, "failed", 0, "escalated", 0, "unconfirmed", 0), out);
        ArgumentCaptor<PayoutGateway.Request> req = ArgumentCaptor.forClass(PayoutGateway.Request.class);
        verify(gateway).transfer(req.capture());
        assertEquals(new PayoutGateway.Request("po1", 73500, "970436", "0123456789", "NGUYEN D"), req.getValue());
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("Chi trả mô phỏng 73.500₫", sent.getValue().title());
        assertEquals("Đã ghi nhận chi trả mô phỏng cho thu nhập tháng 09/2026.", sent.getValue().body());
        assertEquals(Map.of("type", "PAYOUT_PAID", "payoutId", "po1"), sent.getValue().data());
        db.verify();
    }

    @Test
    void aFailedTransferIsRecordedAndRetriedTomorrow() {
        db.expect(once(), requestTo(RPC + "claim_due_payouts"))
                .andRespond(withSuccess("{\"payouts\":[" + claim("po2") + "]}", MediaType.APPLICATION_JSON));
        when(gateway.transfer(any())).thenThrow(new PayoutFailedException("sandbox transfer configured to fail"));
        db.expect(once(), requestTo(RPC + "fail_payout"))
                .andExpect(jsonPath("$.p_reason").value("sandbox transfer configured to fail"))
                .andRespond(withSuccess("{\"attempts\":1,\"escalated\":false,\"token\":\"tok-d\"}", MediaType.APPLICATION_JSON));

        assertEquals(Map.of("claimed", 1, "paid", 0, "failed", 1, "escalated", 0, "unconfirmed", 0), payouts.run());
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("Chưa chuyển được thu nhập", sent.getValue().title());
        assertTrue(sent.getValue().body().contains("thử lại vào ngày mai"));
        assertEquals("PAYOUT_FAILED", sent.getValue().data().get("type"));
        db.verify();
    }

    @Test
    void theThirdFailureTellsThePharmacistAdminWillHandleIt() {
        db.expect(once(), requestTo(RPC + "claim_due_payouts"))
                .andRespond(withSuccess("{\"payouts\":[" + claim("po3") + "]}", MediaType.APPLICATION_JSON));
        when(gateway.transfer(any())).thenThrow(new PayoutFailedException("x"));
        db.expect(once(), requestTo(RPC + "fail_payout"))
                .andRespond(withSuccess("{\"attempts\":3,\"escalated\":true,\"token\":\"tok-d\"}", MediaType.APPLICATION_JSON));

        assertEquals(1, payouts.run().get("escalated"));
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("Admin sẽ xử lý.", sent.getValue().body());
    }

    private static final String PAID_BODY = "{\"changed\":true,\"netVnd\":1,\"period\":\"2026-09-01\",\"accountNumber\":\"1234\",\"token\":\"t\"}";

    @Test
    void aCompletionFailureAfterASuccessfulTransferIsNeitherPaidNorFailed() {
        db.expect(once(), requestTo(RPC + "claim_due_payouts"))
                .andRespond(withSuccess("{\"payouts\":[" + claim("po4") + "]}", MediaType.APPLICATION_JSON));
        when(gateway.transfer(any())).thenReturn(new PayoutGateway.Transfer("SBPO-po4"));
        db.expect(once(), requestTo(RPC + "complete_payout")).andRespond(withServerError());

        assertEquals(Map.of("claimed", 1, "paid", 0, "failed", 0, "escalated", 0, "unconfirmed", 1), payouts.run());
        verifyNoInteractions(fcm);
        db.verify();   // fail_payout was never expected, so calling it would have thrown
    }

    @Test
    void oneFailingClaimDoesNotStopTheNext() {
        db.expect(once(), requestTo(RPC + "claim_due_payouts"))
                .andRespond(withSuccess("{\"payouts\":[" + claim("po5") + "," + claim("po6") + "]}", MediaType.APPLICATION_JSON));
        when(gateway.transfer(any())).thenThrow(new PayoutFailedException("down"))
                .thenReturn(new PayoutGateway.Transfer("SBPO-po6"));
        db.expect(once(), requestTo(RPC + "fail_payout"))
                .andRespond(withSuccess("{\"attempts\":1,\"escalated\":false,\"token\":\"\"}", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(RPC + "complete_payout")).andRespond(withSuccess(PAID_BODY, MediaType.APPLICATION_JSON));

        assertEquals(Map.of("claimed", 2, "paid", 1, "failed", 1, "escalated", 0, "unconfirmed", 0), payouts.run());
        db.verify();
    }

    @Test
    void completedPayoutWithEmptyTokenRecordsInInbox() {
        db.expect(once(), requestTo(RPC + "claim_due_payouts"))
                .andRespond(withSuccess("{\"payouts\":[" + claim("po10") + "]}", MediaType.APPLICATION_JSON));
        when(gateway.transfer(any())).thenReturn(new PayoutGateway.Transfer("SBPO-po10"));
        db.expect(once(), requestTo(RPC + "complete_payout"))
                .andRespond(withSuccess("{\"changed\":true,\"netVnd\":73500,\"period\":\"2026-09-01\","
                        + "\"accountNumber\":\"0123456789\",\"token\":\"\"}", MediaType.APPLICATION_JSON));

        assertEquals(1, payouts.run().get("paid"));
        verify(inbox).record(isNull(), isNull(), startsWith("Chi trả mô phỏng"), anyString(),
                argThat(m -> "PAYOUT_PAID".equals(m.get("type"))));
        verify(fcm, never()).send(any());
        db.verify();
    }

    @Test
    void aThrowingPushDoesNotBreakTheRun() {
        db.expect(once(), requestTo(RPC + "claim_due_payouts"))
                .andRespond(withSuccess("{\"payouts\":[" + claim("po7") + "]}", MediaType.APPLICATION_JSON));
        when(gateway.transfer(any())).thenReturn(new PayoutGateway.Transfer("SBPO-po7"));
        db.expect(once(), requestTo(RPC + "complete_payout")).andRespond(withSuccess(PAID_BODY, MediaType.APPLICATION_JSON));
        when(fcm.send(any())).thenThrow(new IllegalStateException("fcm down"));

        assertEquals(1, payouts.run().get("paid"));
    }

    @Test
    void anUnknownGatewayOutcomeIsNotFailedAndNotPushed() {
        db.expect(once(), requestTo(RPC + "claim_due_payouts"))
                .andRespond(withSuccess("{\"payouts\":[" + claim("po8") + "]}", MediaType.APPLICATION_JSON));
        when(gateway.transfer(any())).thenThrow(new IllegalStateException("read timed out"));

        assertEquals(Map.of("claimed", 1, "paid", 0, "failed", 0, "escalated", 0, "unconfirmed", 1), payouts.run());
        verifyNoInteractions(fcm);
        db.verify();   // neither fail_payout nor complete_payout was expected
    }

    @Test
    void nothingDueCallsNoGateway() {
        db.expect(once(), requestTo(RPC + "claim_due_payouts"))
                .andRespond(withSuccess("{\"payouts\":[]}", MediaType.APPLICATION_JSON));
        assertEquals(0, payouts.run().get("claimed"));
        verifyNoInteractions(gateway);
    }

    @Test
    void sandboxReferenceIsStablePerPayoutAndCanBeForcedToFail() {
        PayoutGateway ok = new SandboxPayoutGateway(false);
        PayoutGateway.Request r = new PayoutGateway.Request("po9", 1, "970436", "1", "A");
        assertEquals(ok.transfer(r), ok.transfer(r));
        assertEquals("SBPO-po9", ok.transfer(r).reference());
        org.junit.jupiter.api.Assertions.assertThrows(PayoutFailedException.class, () -> new SandboxPayoutGateway(true).transfer(r));
        org.junit.jupiter.api.Assertions.assertThrows(PayoutFailedException.class, () -> new SandboxPayoutGateway(false, false).transfer(r));
    }
}
