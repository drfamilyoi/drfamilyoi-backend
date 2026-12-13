package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.consultation.ConsultationFailure;
import com.dfoi.drfamilyoi.consultation.ConsultationFees;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.service.BookingService;
import com.dfoi.drfamilyoi.service.ConsultationNotificationService;
import com.dfoi.drfamilyoi.service.PlanCallService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Migration 130: paid quick match. Checkout without a pharmacist, the pushes once the gateway confirms, and the
 * plan request id on the payment-status poll the app waits on.
 */
class PaidQuickMatchTest {

    static final String REST = "https://example.supabase.co/rest/v1/";
    static final String USER = "1d2c3b4a-5e6f-4a7b-8c9d-0e1f2a3b4c5d";
    static final String PAY = "0b9e8c1d-6a4f-4f0e-8d3b-5c2a1e7f9d40";
    static final String REQ = "7f0e1d2c-3b4a-4596-8a7b-6c5d4e3f2a10";
    MockRestServiceServer db;
    SupabaseClients supabase;
    Gateways gateways = mock(Gateways.class);
    PaymentGateway payos = mock(PaymentGateway.class);
    FcmClient fcm = mock(FcmClient.class);

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        supabase = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(gateways.get(any())).thenReturn(Optional.empty());
        when(gateways.get("PAYOS")).thenReturn(Optional.of(payos));
        when(payos.code()).thenReturn("PAYOS");
        when(payos.configured()).thenReturn(true);
        when(fcm.send(any())).thenReturn(true);
    }

    private static Jwt jwt() {
        return Jwt.withTokenValue("t").header("alg", "none").subject(USER).build();
    }

    private static Map<String, Object> quickBody() {
        Map<String, Object> b = new HashMap<>();
        b.put("topic", "Đau đầu");
        b.put("gateway", "PAYOS");
        return b;
    }

    private static final String CREATED = "{\"code\":0,\"data\":{\"paymentId\":\"p1\",\"reference\":\"DFOI5\",\"orderCode\":5,"
            + "\"amount\":50000,\"fee\":{\"feeVnd\":50000},\"holdExpiresAt\":null,\"createdAt\":\"2026-11-18T03:00:00Z\"}}";

    @Test
    void checkoutWithoutAPharmacistIsAQuickMatch() {
        ConsultationCheckoutService service = new ConsultationCheckoutService(supabase, gateways, PaymentGatewaysTest.PROPS,
                mock(ConsultationFees.class));
        db.expect(once(), requestTo(REST + "rpc/create_consultation_payment"))
                .andExpect(content().string(containsString("\"p_pharmacist\":null")))
                .andExpect(jsonPath("$.p_starts_at").doesNotExist())
                .andRespond(withSuccess(CREATED, MediaType.APPLICATION_JSON));
        when(payos.checkout(any())).thenReturn(new PaymentGateway.Checkout("https://pay.payos.vn/x", "qr"));

        Map<String, Object> out = service.checkout(jwt(), quickBody(), "1.2.3.4");

        assertEquals("p1", out.get("paymentId"));
        assertEquals("https://pay.payos.vn/x", out.get("checkoutUrl"));
        db.verify();
    }

    @Test
    void staleQuotedCheckoutReturnsTheNewPriceWithoutOpeningTheGateway() {
        ConsultationCheckoutService service = new ConsultationCheckoutService(supabase, gateways, PaymentGatewaysTest.PROPS,
                mock(ConsultationFees.class));
        db.expect(once(), requestTo(REST + "rpc/create_quoted_consultation_payment"))
                .andExpect(jsonPath("$.p_pharmacist").value(REQ))
                .andExpect(jsonPath("$.p_version").value(1))
                .andExpect(jsonPath("$.p_attempt").value(PAY))
                .andRespond(withSuccess("""
                        {"code":4204,"httpStatus":409,"message":"consultation price changed",
                         "data":{"feeVnd":40000,"priceVersion":2}}
                        """, MediaType.APPLICATION_JSON));
        Map<String, Object> b = quickBody();
        b.put("pharmacistId", REQ);
        b.put("priceVersion", 1);
        b.put("attemptId", PAY);
        var failure = assertThrows(ConsultationFailure.class, () -> service.checkout(jwt(), b, "1.2.3.4"));
        assertEquals(4204, failure.code());
        assertEquals(409, failure.status());
        assertEquals(40000, ((tools.jackson.databind.JsonNode) failure.data()).path("feeVnd").asInt());
        verify(payos, never()).checkout(any());
        db.verify();
    }

    @Test
    void aBookingWithoutAPharmacistIsRefusedBeforeTheDatabase() {
        ConsultationCheckoutService service = new ConsultationCheckoutService(supabase, gateways, PaymentGatewaysTest.PROPS,
                mock(ConsultationFees.class));
        Map<String, Object> b = quickBody();
        b.put("startsAt", "2026-11-20T09:30:00+07:00");
        ConsultationFailure f = assertThrows(ConsultationFailure.class, () -> service.checkout(jwt(), b, "1.2.3.4"));
        assertEquals(400, f.status());
        assertEquals("canonical UUID required", f.getMessage());
        db.verify();
    }

    @Test
    void payosTestModeDividesTheMatchedPriceWhenThereIsNoPharmacist() {
        PaymentProperties p = PaymentGatewaysTest.PROPS;
        PaymentProperties testMode = new PaymentProperties(p.publicBaseUrl(), p.vnpayTmnCode(), p.vnpayHashSecret(),
                p.vnpayPayUrl(), p.vnpayApiUrl(), p.momoPartnerCode(), p.momoAccessKey(), p.momoSecretKey(), p.momoApiUrl(),
                p.payosClientId(), p.payosApiKey(), p.payosChecksumKey(), p.payosApiUrl(), 100L, false, false);
        ConsultationFees fees = mock(ConsultationFees.class);
        ConsultationCheckoutService service = new ConsultationCheckoutService(supabase, gateways, testMode, fees);
        db.expect(once(), requestTo(REST + "rpc/consultation_price_quote")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"code\":0,\"data\":{\"feeVnd\":50000}}", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(REST + "rpc/create_consultation_payment"))
                .andExpect(jsonPath("$.p_charge_vnd").value(500))
                .andRespond(withSuccess(CREATED, MediaType.APPLICATION_JSON));
        when(payos.checkout(any())).thenReturn(new PaymentGateway.Checkout("https://pay.payos.vn/x", "qr"));

        service.checkout(jwt(), quickBody(), "1.2.3.4");

        verifyNoInteractions(fees);
        db.verify();
    }

    private SubscriptionService subscriptions() {
        return new SubscriptionService(supabase, gateways, PaymentGatewaysTest.PROPS, fcm,
                mock(ConsultationNotificationService.class), mock(BookingService.class), mock(PaymentNotices.class));
    }

    @Test
    void aConfirmedQuickMatchPushesEveryOnDutyPharmacistThenThePatient() {
        SubscriptionService service = subscriptions();
        db.expect(once(), requestTo(REST + "rpc/confirm_payment"))
                .andRespond(withSuccess("{\"outcome\":\"CONFIRMED\",\"purpose\":\"CONSULTATION\",\"paymentId\":\"" + PAY
                        + "\",\"patientId\":\"" + USER + "\",\"pharmacistId\":null,\"planRequestId\":\"" + REQ
                        + "\",\"pharmacistTokens\":[\"tok-a\",\"tok-b\"]}", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(REST + "users?"))).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"fcm_token\":\"tok-patient\"}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(REST + "payments?"))).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"amount\":50000}]", MediaType.APPLICATION_JSON));

        assertEquals(PaymentGateway.Ack.OK, service.settle(new Callback("DFOI5", 50000, "t1", Callback.Outcome.PAID)));

        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, times(3)).send(sent.capture());
        List<Notification> all = sent.getAllValues();
        assertEquals(List.of("tok-a", "tok-b", "tok-patient"), all.stream().map(Notification::token).toList());
        assertEquals(Map.of("type", PlanCallService.REQUEST, "requestId", REQ), all.get(0).data());
        assertEquals(ConsultationNotificationService.CHANNEL, all.get(0).channel());
        assertEquals(REQ, all.get(2).data().get("planRequestId"));
        assertEquals(SubscriptionService.CONSULTATION_PAID, all.get(2).data().get("type"));
        db.verify();
    }

    @Test
    void aRankedPaidRequestClaimsItsOfferBeforeNotifyingThePatient() {
        SubscriptionService service = subscriptions();
        PlanCallService plans = mock(PlanCallService.class);
        service.setPlanCalls(plans);
        db.expect(once(), requestTo(REST + "rpc/confirm_payment"))
                .andRespond(withSuccess("""
                        {"outcome":"CONFIRMED","purpose":"CONSULTATION","paymentId":"%s",
                         "patientId":"%s","planRequestId":"%s","quickOffer":true,"pharmacistTokens":["legacy"]}
                        """.formatted(PAY, USER, REQ), MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(REST + "users?")))
                .andRespond(withSuccess("[{\"fcm_token\":\"tok-patient\"}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(REST + "payments?")))
                .andRespond(withSuccess("[{\"amount\":50000}]", MediaType.APPLICATION_JSON));

        assertEquals(PaymentGateway.Ack.OK, service.settle(new Callback("DFOI5", 50000, "t1", Callback.Outcome.PAID)));

        verify(plans).claimAndPushQuickOffer(REQ);
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("tok-patient", sent.getValue().token());
        db.verify();
    }

    @Test
    void thePaymentStatusCarriesThePlanRequest() {
        SubscriptionService service = subscriptions();
        db.expect(once(), requestTo(startsWith(REST + "payments?"))).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":\"" + PAY + "\",\"patient_id\":\"" + USER + "\",\"reference\":\"DFOI5\","
                        + "\"order_code\":5,\"amount\":50000,\"status\":\"PAID\",\"purpose\":\"CONSULTATION\",\"gateway\":\"PAYOS\","
                        + "\"created_at\":\"" + Instant.now() + "\",\"plan_request_id\":\"" + REQ + "\"}]",
                        MediaType.APPLICATION_JSON));

        Map<String, Object> out = service.status(USER, PAY);

        assertEquals("PAID", out.get("status"));
        assertEquals(REQ, out.get("planRequestId"));
        assertEquals(null, out.get("sessionId"));
        db.verify();
    }
}
