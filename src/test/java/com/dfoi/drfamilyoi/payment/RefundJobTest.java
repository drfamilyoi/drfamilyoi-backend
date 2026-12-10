package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RefundJobTest {

    static final String RPC = "https://example.supabase.co/rest/v1/rpc/";

    @Test
    void aGatewayFailureGoesToFailRefundAndNeverToCompleteRefund() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients supabase = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        PaymentProperties props = new PaymentProperties("https://be.example", null, null, "u", "u", null, null, null, "u",
                null, null, null, "u", null, true, false);
        RefundJob job = new RefundJob(supabase, props, mock(PaymentNotices.class));

        db.expect(once(), requestTo(RPC + "claim_refunds"))
                .andRespond(withSuccess("{\"refunds\":[{\"paymentId\":\"a1\",\"reference\":\"DFOI7\",\"attempt\":1}]}",
                        MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(RPC + "fail_refund")).andExpect(jsonPath("$.p_payment").value("a1"))
                .andRespond(withSuccess("{\"attempts\":1,\"escalated\":false}", MediaType.APPLICATION_JSON));

        Map<String, Object> out = job.run();
        assertEquals(1, out.get("failed"));
        assertEquals(0, out.get("refunded"));
        db.verify();
    }

    @Test
    void withoutSimulationEveryClaimFailsIntoTheRetryLadder() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients supabase = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        PaymentProperties props = new PaymentProperties("https://be.example", null, null, "u", "u", null, null, null, "u",
                null, null, null, "u", null, false, false);
        RefundJob job = new RefundJob(supabase, props, mock(PaymentNotices.class));
        job.simulateSettlement = false;

        db.expect(once(), requestTo(RPC + "claim_refunds")).andExpect(jsonPath("$.p_limit").value(20))
                .andRespond(withSuccess("{\"refunds\":[{\"paymentId\":\"a1\",\"reference\":\"DFOI7\",\"attempt\":3}]}",
                        MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(RPC + "fail_refund"))
                .andExpect(jsonPath("$.p_error").value("refund gateway not configured"))
                .andRespond(withSuccess("{\"attempts\":3,\"escalated\":true}", MediaType.APPLICATION_JSON));

        Map<String, Object> out = job.run();
        assertEquals(1, out.get("escalated"));
        db.verify();
    }
}
