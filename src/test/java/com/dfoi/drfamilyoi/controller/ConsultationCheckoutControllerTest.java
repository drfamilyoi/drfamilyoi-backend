package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationFees;
import com.dfoi.drfamilyoi.payment.ConsultationCheckoutService;
import com.dfoi.drfamilyoi.payment.Gateways;
import com.dfoi.drfamilyoi.payment.PaymentGateway;
import com.dfoi.drfamilyoi.payment.PaymentProperties;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** DFOI-308: the prepaid checkout over a scripted PostgREST; pricing, holds and limits are 082's job. */
@WebMvcTest(ConsultationCheckoutController.class)
@Import({SecurityConfig.class, ConsultationCheckoutService.class, ConsultationFees.class, ConsultationExceptionHandler.class})
@EnableConfigurationProperties(PaymentProperties.class)
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "payments.payos-test-divisor=100",
})
class ConsultationCheckoutControllerTest {

    static final String USER = "00000000-0000-0000-0000-00000000000a";
    static final String PHARMACIST = "22222222-2222-2222-2222-222222222222";
    static final String PAYMENT = "11111111-1111-1111-1111-111111111111";
    static final String DB = "https://example.supabase.co/rest/v1";
    static final String CREATED = "2026-10-27T05:00:00.123456+00:00";
    static final String HOLD = "2026-10-27T05:05:00.123456+00:00";
    static final String STARTS = "2026-10-28T02:00:00+00:00";

    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean SupabaseClients supabase;
    @MockitoBean Gateways gateways;

    PaymentGateway gateway;
    MockRestServiceServer db;

    @BeforeEach
    void setUp() {
        gateway = mock(PaymentGateway.class);
        when(gateway.code()).thenReturn("VNPAY");
        when(gateway.configured()).thenReturn(true);
        when(gateways.get(anyString())).thenReturn(Optional.of(gateway));

        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
    }

    private String signedIn() {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(USER).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    private static String body(String gateway, String startsAt) {
        return "{\"pharmacistId\":\"" + PHARMACIST + "\",\"topic\":\" Đau đầu \",\"requestNote\":\"ghi chú\","
                + (startsAt == null ? "" : "\"startsAt\":\"" + startsAt + "\",") + "\"gateway\":\"" + gateway + "\"}";
    }

    private static String created(long amount, String hold) {
        return "{\"code\":0,\"httpStatus\":201,\"message\":\"OK\",\"data\":{\"paymentId\":\"" + PAYMENT + "\","
                + "\"reference\":\"DFOI42\",\"orderCode\":42,\"amount\":" + amount + ",\"createdAt\":\"" + CREATED + "\","
                + "\"fee\":{\"tier\":3,\"multiplier\":2.0,\"feeVnd\":60000},\"holdExpiresAt\":"
                + (hold == null ? "null" : "\"" + hold + "\"") + "}}";
    }

    @Test
    void aMissingTopicIs400BeforeTheDatabase() throws Exception {
        mvc.perform(post("/api/v1/consultations/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pharmacistId\":\"" + PHARMACIST + "\",\"gateway\":\"VNPAY\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(4001));
        db.verify();   // no expectation was set: any call would have failed
        verify(gateway, never()).checkout(any());
    }

    @Test
    void theRpcEnvelopeCodeIsTheHttpAnswer() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/create_consultation_payment"))
                .andRespond(withSuccess("{\"code\":4101,\"httpStatus\":409,\"message\":\"slot taken\",\"data\":null}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/consultations/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(body("VNPAY", STARTS)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(4101))
                .andExpect(jsonPath("$.message").value("slot taken"));
        db.verify();
        verify(gateway, never()).checkout(any());
    }

    @Test
    void aBookingCheckoutIs201WithTheGatewayUrlTheFeeAndTheHold() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/create_consultation_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_user").value(USER))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_pharmacist").value(PHARMACIST))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_topic").value("Đau đầu"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_note").value("ghi chú"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_starts_at").value(STARTS))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_gateway").value("VNPAY"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_charge_vnd").doesNotExist())
                .andRespond(withSuccess(created(60000, HOLD), MediaType.APPLICATION_JSON));
        when(gateway.checkout(any())).thenReturn(new PaymentGateway.Checkout("https://vnpay/pay?x", null));

        mvc.perform(post("/api/v1/consultations/checkout").header("Authorization", signedIn())
                        .header("X-Forwarded-For", "203.0.113.7, 10.0.0.1")
                        .contentType(MediaType.APPLICATION_JSON).content(body("vnpay", STARTS)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.paymentId").value(PAYMENT))
                .andExpect(jsonPath("$.data.reference").value("DFOI42"))
                .andExpect(jsonPath("$.data.amount").value(60000))
                .andExpect(jsonPath("$.data.fee.feeVnd").value(60000))
                .andExpect(jsonPath("$.data.fee.tier").value(3))
                .andExpect(jsonPath("$.data.holdExpiresAt").value(HOLD))
                .andExpect(jsonPath("$.data.gateway").value("VNPAY"))
                .andExpect(jsonPath("$.data.checkoutUrl").value("https://vnpay/pay?x"))
                .andExpect(jsonPath("$.data.qrCode").doesNotExist());
        db.verify();
        ArgumentCaptor<PaymentGateway.Order> order = ArgumentCaptor.forClass(PaymentGateway.Order.class);
        verify(gateway).checkout(order.capture());
        assertEquals(new PaymentGateway.Order("DFOI42", 42, 60000, Instant.parse("2026-10-27T05:00:00.123456Z"), "203.0.113.7"),
                order.getValue());
    }

    @Test
    void aGatewayThatFailsAtCheckoutIs502AndTheRowIsFailed() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/create_consultation_payment"))
                .andRespond(withSuccess(created(60000, null), MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(DB + "/rpc/fail_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reference").value("DFOI42"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_status").value("FAILED"))
                .andRespond(withSuccess("\"FAILED\"", MediaType.APPLICATION_JSON));
        when(gateway.code()).thenReturn("MOMO");
        when(gateway.checkout(any())).thenThrow(new IllegalStateException("momo create 13"));
        mvc.perform(post("/api/v1/consultations/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(body("MOMO", null)))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value(4202))
                .andExpect(jsonPath("$.message").value("gateway unavailable"));
        db.verify();
    }

    @Test
    void aClientSuppliedAmountIsIgnored() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/create_consultation_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.amount").doesNotExist())
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_amount").doesNotExist())
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_charge_vnd").doesNotExist())
                .andRespond(withSuccess(created(60000, null), MediaType.APPLICATION_JSON));
        when(gateway.checkout(any())).thenReturn(new PaymentGateway.Checkout("https://vnpay/pay?x", null));
        mvc.perform(post("/api/v1/consultations/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("VNPAY", null).replace("{", "{\"amount\":1,")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.amount").value(60000));
        db.verify();
        ArgumentCaptor<PaymentGateway.Order> order = ArgumentCaptor.forClass(PaymentGateway.Order.class);
        verify(gateway).checkout(order.capture());
        assertEquals(60000, order.getValue().amount());
    }

    @Test
    void whenFailPaymentItselfErrorsTheAnswerIsStill502() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/create_consultation_payment"))
                .andRespond(withSuccess(created(60000, null), MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(DB + "/rpc/fail_payment"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withServerError());
        when(gateway.checkout(any())).thenThrow(new IllegalStateException("boom"));
        mvc.perform(post("/api/v1/consultations/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(body("VNPAY", null)))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value(4202));
        db.verify();
    }

    @Test
    void theTopicLimitCountsCodePointsNotChars() throws Exception {
        mvc.perform(post("/api/v1/consultations/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("VNPAY", null).replace("\" Đau đầu \"", "\"" + "😀".repeat(201) + "\"")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(4001));
        db.expect(once(), requestTo(DB + "/rpc/create_consultation_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_topic").value("😀".repeat(200)))
                .andRespond(withSuccess(created(60000, null), MediaType.APPLICATION_JSON));
        when(gateway.checkout(any())).thenReturn(new PaymentGateway.Checkout("https://vnpay/pay?x", null));
        mvc.perform(post("/api/v1/consultations/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("VNPAY", null).replace("\" Đau đầu \"", "\"" + "😀".repeat(200) + "\"")))
                .andExpect(status().isCreated());
        db.verify();
    }

    @Test
    void anUnconfiguredGatewayIs503BeforeTheDatabase() throws Exception {
        when(gateway.configured()).thenReturn(false);
        mvc.perform(post("/api/v1/consultations/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(body("VNPAY", null)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(4201));
        when(gateways.get("PAYPAL")).thenReturn(Optional.empty());
        mvc.perform(post("/api/v1/consultations/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(body("PAYPAL", null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(4001));
        db.verify();
    }

    @Test
    void payosInTestModeChargesTheFeeOverTheDivisor() throws Exception {
        when(gateway.code()).thenReturn("PAYOS");
        db.expect(once(), requestTo(DB + "/rpc/consultation_fees"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_pharmacists[0]").value(PHARMACIST))
                .andRespond(withSuccess("[{\"pharmacist_id\":\"" + PHARMACIST + "\",\"tier\":3,\"multiplier\":2.0,"
                        + "\"fee_vnd\":60000}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(DB + "/rpc/create_consultation_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_gateway").value("PAYOS"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_charge_vnd").value(600))
                .andRespond(withSuccess(created(600, null), MediaType.APPLICATION_JSON));
        when(gateway.checkout(any())).thenReturn(new PaymentGateway.Checkout("https://pay.payos.vn/x", "0002"));
        mvc.perform(post("/api/v1/consultations/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(body("PAYOS", null)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.amount").value(600))
                .andExpect(jsonPath("$.data.fee.feeVnd").value(60000))
                .andExpect(jsonPath("$.data.qrCode").value("0002"));
        db.verify();
    }

    @Test
    void needsALogin() throws Exception {
        mvc.perform(post("/api/v1/consultations/checkout")
                        .contentType(MediaType.APPLICATION_JSON).content(body("VNPAY", null)))
                .andExpect(status().isUnauthorized());
        db.verify();
    }
}
