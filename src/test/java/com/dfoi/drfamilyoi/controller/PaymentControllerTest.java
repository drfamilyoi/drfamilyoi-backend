package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationFees;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.payment.Callback;
import com.dfoi.drfamilyoi.payment.Gateways;
import com.dfoi.drfamilyoi.payment.InvalidCallbackException;
import com.dfoi.drfamilyoi.payment.PaymentGateway;
import com.dfoi.drfamilyoi.payment.PaymentNotices;
import com.dfoi.drfamilyoi.payment.RefundJob;
import com.dfoi.drfamilyoi.payment.PaymentProperties;
import com.dfoi.drfamilyoi.payment.SubscriptionLifecycle;
import com.dfoi.drfamilyoi.payment.SubscriptionService;
import com.dfoi.drfamilyoi.service.BookingService;
import com.dfoi.drfamilyoi.service.ConsultationNotificationService;
import com.dfoi.drfamilyoi.service.PlanCallService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DFOI-51 end to end below the gateway: checkout, webhook settlement and the status poll, over a
 * scripted PostgREST. The gateway itself is a mock; its signing is PaymentGatewaysTest's job.
 */
@WebMvcTest(PaymentController.class)
@Import({SecurityConfig.class, SubscriptionService.class, SubscriptionLifecycle.class, BookingService.class, RefundJob.class})
@EnableConfigurationProperties(PaymentProperties.class)
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "payments.payos-test-divisor=100",
})
class PaymentControllerTest {

    static final String USER = "00000000-0000-0000-0000-00000000000a";
    static final String PAYMENT = "11111111-1111-1111-1111-111111111111";
    static final String DB = "https://example.supabase.co/rest/v1";
    static final String CREATED = "2026-10-09T05:00:00.123456+00:00";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    FcmClient fcm;
    @MockitoBean
    Inbox inbox;
    @MockitoBean
    Gateways gateways;
    @MockitoBean
    ReminderJob jobs;
    @MockitoBean
    ConsultationNotificationService notifications;
    @MockitoBean
    PlanCallService planCalls;
    @MockitoBean
    ConsultationFees fees;
    @MockitoBean
    PaymentNotices notices;

    PaymentGateway gateway;
    MockRestServiceServer db;

    @BeforeEach
    void setUp() {
        gateway = mock(PaymentGateway.class);
        when(gateway.code()).thenReturn("VNPAY");
        when(gateway.configured()).thenReturn(true);
        when(gateway.acknowledge(any())).thenAnswer(inv -> ResponseEntity.ok(Map.of("ack", inv.getArgument(0).toString())));
        when(gateways.get(anyString())).thenReturn(Optional.of(gateway));

        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
        when(fcm.send(any())).thenReturn(true);
        when(jobs.cronAuthorised(any())).thenAnswer(inv -> "s3cret".equals(inv.getArgument(0)));
    }

    private String signedIn() {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(USER).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    private static String paymentRow(String status, long amount) {
        return "[{\"id\":\"" + PAYMENT + "\",\"patient_id\":\"" + USER + "\",\"reference\":\"DFOI42\",\"order_code\":42,"
                + "\"amount\":" + amount + ",\"status\":\"" + status + "\",\"purpose\":\"SUBSCRIPTION\",\"package\":\"FAMILY\","
                + "\"gateway\":\"VNPAY\",\"created_at\":\"" + CREATED + "\"}]";
    }

    private static String confirmed(String outcome, String purpose, String extra) {
        return "{\"outcome\":\"" + outcome + "\",\"purpose\":\"" + purpose + "\",\"paymentId\":\"" + PAYMENT + "\","
                + "\"patientId\":\"" + USER + "\"" + extra + "}";
    }

    private void expectPushLookups() {
        db.expect(once(), requestTo(startsWith(DB + "/users")))
                .andRespond(withSuccess("[{\"fcm_token\":\"tok-a\"}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/subscriptions")))
                .andRespond(withSuccess("[{\"starts_at\":\"2026-10-09T05:00:00+00:00\",\"ends_at\":\"2026-11-09T05:00:00+00:00\","
                        + "\"package\":\"FAMILY\"}]", MediaType.APPLICATION_JSON));
    }

    /** DFOI-331 patient push: their token, the amount, and for an instant request the pharmacist's name. */
    private void expectPaidPushLookups(boolean instant) {
        db.expect(once(), requestTo(startsWith(DB + "/users?select=fcm_token")))
                .andRespond(withSuccess("[{\"fcm_token\":\"tok-p\"}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/payments?select=amount")))
                .andRespond(withSuccess("[{\"amount\":60000}]", MediaType.APPLICATION_JSON));
        if (instant) {
            db.expect(once(), requestTo(startsWith(DB + "/users?select=full_name")))
                    .andRespond(withSuccess("[{\"full_name\":\"Trần Minh\"}]", MediaType.APPLICATION_JSON));
        }
    }

    // ---- checkout --------------------------------------------------------------------------------

    @Test
    void checkoutPricesInTheDatabaseAndReturnsTheGatewayUrl() throws Exception {
        freePlan(); // DFOI-385: checkout first reads the user's own active plan
        db.expect(once(), requestTo(DB + "/rpc/create_subscription_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_user").value(USER))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_package").value("FAMILY"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_gateway").value("VNPAY"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_charge_vnd").doesNotExist())
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_period").value("MONTHLY"))
                .andRespond(withSuccess("[{\"id\":\"" + PAYMENT + "\",\"reference\":\"DFOI42\",\"order_code\":42,"
                        + "\"amount\":399999,\"created_at\":\"" + CREATED + "\"}]", MediaType.APPLICATION_JSON));
        when(gateway.checkout(any())).thenReturn(new PaymentGateway.Checkout("https://vnpay/pay?x", null));

        mvc.perform(post("/subscriptions/checkout").header("Authorization", signedIn())
                        .header("X-Forwarded-For", "203.0.113.7, 10.0.0.1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"package\":\"family\",\"gateway\":\"vnpay\",\"amount\":1}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentId").value(PAYMENT))
                .andExpect(jsonPath("$.amount").value(399999))
                .andExpect(jsonPath("$.checkoutUrl").value("https://vnpay/pay?x"));
        db.verify();
        ArgumentCaptor<PaymentGateway.Order> order = ArgumentCaptor.forClass(PaymentGateway.Order.class);
        verify(gateway).checkout(order.capture());
        assertEquals(new PaymentGateway.Order("DFOI42", 42, 399999, Instant.parse("2026-10-09T05:00:00.123456Z"), "203.0.113.7"),
                order.getValue());
    }

    @Test
    void payosChargesThePriceOverTheTestDivisor() throws Exception {
        when(gateway.code()).thenReturn("PAYOS");
        freePlan(); // DFOI-385: checkout first reads the user's own active plan
        db.expect(once(), requestTo(DB + "/subscription_packages?select=price_vnd,yearly_price_vnd&code=eq.FAMILY"))
                .andRespond(withSuccess("[{\"price_vnd\":399999,\"yearly_price_vnd\":null}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(DB + "/rpc/create_subscription_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_charge_vnd").value(3999))
                .andRespond(withSuccess("[{\"id\":\"" + PAYMENT + "\",\"reference\":\"DFOI42\",\"order_code\":42,"
                        + "\"amount\":3999,\"created_at\":\"" + CREATED + "\"}]", MediaType.APPLICATION_JSON));
        when(gateway.checkout(any())).thenReturn(new PaymentGateway.Checkout("https://pay.payos.vn/x", "0002"));
        mvc.perform(post("/subscriptions/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"package\":\"FAMILY\",\"gateway\":\"PAYOS\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.qrCode").value("0002"));
        db.verify();
    }

    @Test
    void yearlyGoldCheckoutPassesThePeriodAndPayosDividesTheYearlyPrice() throws Exception {
        when(gateway.code()).thenReturn("PAYOS");
        freePlan(); // DFOI-385: checkout first reads the user's own active plan
        db.expect(once(), requestTo(DB + "/subscription_packages?select=price_vnd,yearly_price_vnd&code=eq.GOLD"))
                .andRespond(withSuccess("[{\"price_vnd\":399000,\"yearly_price_vnd\":3990000}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(DB + "/rpc/create_subscription_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_package").value("GOLD"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_period").value("YEARLY"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_charge_vnd").value(39900))
                .andRespond(withSuccess("[{\"id\":\"" + PAYMENT + "\",\"reference\":\"DFOI43\",\"order_code\":43,"
                        + "\"amount\":39900,\"created_at\":\"" + CREATED + "\"}]", MediaType.APPLICATION_JSON));
        when(gateway.checkout(any())).thenReturn(new PaymentGateway.Checkout("https://pay.payos.vn/y", "0002"));
        mvc.perform(post("/subscriptions/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"package\":\"gold\",\"gateway\":\"PAYOS\",\"period\":\"yearly\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.package").value("GOLD"))
                .andExpect(jsonPath("$.period").value("YEARLY"));
        db.verify();
    }

    @Test
    void anUnknownPeriodIsRefusedBeforeTheDatabase() throws Exception {
        mvc.perform(post("/subscriptions/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"package\":\"FAMILY\",\"gateway\":\"VNPAY\",\"period\":\"WEEKLY\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("period must be MONTHLY or YEARLY"));
        db.verify();
    }

    @Test
    void freeOrUnknownPackageAndUnknownGatewayAreRefusedBeforeTheDatabase() throws Exception {
        String auth = signedIn();
        mvc.perform(post("/subscriptions/checkout").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"package\":\"FREE\",\"gateway\":\"VNPAY\"}"))
                .andExpect(status().isBadRequest());
        when(gateways.get("PAYPAL")).thenReturn(Optional.empty());
        mvc.perform(post("/subscriptions/checkout").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"package\":\"FAMILY\",\"gateway\":\"paypal\"}"))
                .andExpect(status().isBadRequest());
        when(gateway.configured()).thenReturn(false);
        mvc.perform(post("/subscriptions/checkout").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"package\":\"FAMILY\",\"gateway\":\"VNPAY\"}"))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(post("/subscriptions/checkout")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"package\":\"FAMILY\",\"gateway\":\"VNPAY\"}"))
                .andExpect(status().isUnauthorized());
        db.verify();   // nothing reached PostgREST
    }

    @Test
    void aGatewayThatFailsAtCheckoutLeavesTheRowFailedNotPending() throws Exception {
        freePlan(); // DFOI-385: checkout first reads the user's own active plan
        db.expect(once(), requestTo(DB + "/rpc/create_subscription_payment"))
                .andRespond(withSuccess("[{\"id\":\"" + PAYMENT + "\",\"reference\":\"DFOI42\",\"order_code\":42,"
                        + "\"amount\":399999,\"created_at\":\"" + CREATED + "\"}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(DB + "/rpc/fail_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reference").value("DFOI42"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_status").value("FAILED"))
                .andRespond(withSuccess("\"FAILED\"", MediaType.APPLICATION_JSON));
        when(gateway.checkout(any())).thenThrow(new IllegalStateException("momo create 13"));
        mvc.perform(post("/subscriptions/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"package\":\"FAMILY\",\"gateway\":\"MOMO\"}"))
                .andExpect(status().isBadGateway());
        db.verify();
    }

    @Test
    void aSecondOpenCheckoutIs409AndReachesNoGateway() throws Exception {
        freePlan(); // DFOI-385: checkout first reads the user's own active plan
        db.expect(once(), requestTo(DB + "/rpc/create_subscription_payment"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"conflict: checkout in progress " + PAYMENT + "\"}"));
        mvc.perform(post("/subscriptions/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"package\":\"FAMILY\",\"gateway\":\"VNPAY\"}"))
                .andExpect(status().isConflict())
                .andExpect(content().json("{\"error\":\"checkout in progress\"}", true));
        db.verify();
        verify(gateway, never()).checkout(any());
    }

    // ---- webhook ---------------------------------------------------------------------------------

    @Test
    void aBadSignatureActivatesNothing() throws Exception {
        when(gateway.verify(anyMap(), anyMap())).thenThrow(new InvalidCallbackException("vnpay: bad signature"));
        mvc.perform(get("/payments/webhook/vnpay").param("vnp_TxnRef", "DFOI42"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"ack\":\"BAD_SIGNATURE\"}"));
        db.verify();
        verify(fcm, never()).send(any());
    }

    @Test
    void aSubscriptionConfirmStillPushesSubscriptionActivated() throws Exception {
        when(gateway.verify(anyMap(), anyMap())).thenReturn(new Callback("DFOI42", 199999, "T1", Callback.Outcome.PAID));
        db.expect(ExpectedCount.never(), requestTo(DB + "/rpc/activate_subscription"));
        db.expect(once(), requestTo(DB + "/rpc/confirm_payment"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reference").value("DFOI42"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_amount").value(199999))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_gateway_txn").value("T1"))
                .andRespond(withSuccess(confirmed("CONFIRMED", "SUBSCRIPTION", ",\"subscriptionId\":\"sub-1\""),
                        MediaType.APPLICATION_JSON));
        expectPushLookups();

        mvc.perform(post("/payments/webhook/momo").contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"DFOI42\"}"))
                .andExpect(content().json("{\"ack\":\"OK\"}"));
        db.verify();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("tok-a", sent.getValue().token());
        assertEquals("Gói Gia đình là số 1 đã kích hoạt", sent.getValue().title());
        assertEquals("Thanh toán thành công. Hiệu lực đến 09/11/2026.", sent.getValue().body());
        assertEquals(SubscriptionService.TYPE, sent.getValue().data().get("type"));
        verify(notifications, never()).trySession(any());
    }

    @Test
    void aConsultationConfirmPushesThePharmacistTheNewRequestAndThePatientItWentOut() throws Exception {
        String session = "22222222-2222-2222-2222-222222222222";
        when(gateway.verify(anyMap(), anyMap())).thenReturn(new Callback("DFOI42", 60000, "T1", Callback.Outcome.PAID));
        db.expect(once(), requestTo(DB + "/rpc/confirm_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reference").value("DFOI42"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_amount").value(60000))
                .andRespond(withSuccess(confirmed("CONFIRMED", "CONSULTATION", ",\"sessionId\":\"" + session + "\""),
                        MediaType.APPLICATION_JSON));
        expectPaidPushLookups(true);
        mvc.perform(get("/payments/webhook/vnpay")).andExpect(content().json("{\"ack\":\"OK\"}"));
        db.verify();
        verify(notifications).trySession(UUID.fromString(session));   // the pharmacist's push
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("tok-p", sent.getValue().token());
        assertEquals("Đã thanh toán 60.000₫", sent.getValue().title());
        assertEquals("Yêu cầu tư vấn đã gửi tới dược sĩ Trần Minh.", sent.getValue().body());
        assertEquals(Map.of("type", "CONSULTATION_PAID", "paymentId", PAYMENT, "sessionId", session), sent.getValue().data());
        assertEquals(SubscriptionService.CHANNEL, sent.getValue().channel());
    }

    @Test
    void aBookingConfirmPushesBookingRequested() throws Exception {
        String booking = "33333333-3333-3333-3333-333333333333";
        when(gateway.verify(anyMap(), anyMap())).thenReturn(new Callback("DFOI42", 60000, "T1", Callback.Outcome.PAID));
        db.expect(once(), requestTo(DB + "/rpc/confirm_payment"))
                .andRespond(withSuccess(confirmed("CONFIRMED", "CONSULTATION", ",\"bookingId\":\"" + booking + "\","
                        + "\"notify\":{\"token\":\"tok-d\",\"type\":\"BOOKING_REQUESTED\",\"patientName\":\"Lan\","
                        + "\"startsAt\":\"2026-10-28T02:00:00+00:00\"}"), MediaType.APPLICATION_JSON));
        expectPaidPushLookups(false);
        mvc.perform(get("/payments/webhook/vnpay")).andExpect(content().json("{\"ack\":\"OK\"}"));
        db.verify();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, times(2)).send(sent.capture());
        Notification pharmacist = sent.getAllValues().get(0), patient = sent.getAllValues().get(1);
        assertEquals("tok-d", pharmacist.token());
        assertEquals("Yêu cầu đặt lịch mới", pharmacist.title());
        assertEquals("Lan · 09:00 28/10", pharmacist.body());   // VN time
        assertEquals("BOOKING_REQUESTED", pharmacist.data().get("type"));
        assertEquals(booking, pharmacist.data().get("bookingId"));
        assertEquals("tok-p", patient.token());
        assertEquals("Lịch hẹn 09:00 28/10 đã gửi, chờ dược sĩ xác nhận.", patient.body());
        assertEquals(Map.of("type", "CONSULTATION_PAID", "paymentId", PAYMENT, "bookingId", booking), patient.data());
        verify(notifications, never()).trySession(any());
    }

    @Test
    void aConfirmThatEndedInARefundPushesNothingHere() throws Exception {
        when(gateway.verify(anyMap(), anyMap())).thenReturn(new Callback("DFOI42", 60000, "T1", Callback.Outcome.PAID));
        db.expect(once(), requestTo(DB + "/rpc/confirm_payment"))
                .andRespond(withSuccess(confirmed("CONFIRMED", "CONSULTATION", ",\"refundReason\":\"PHARMACIST_UNAVAILABLE\""),
                        MediaType.APPLICATION_JSON));
        mvc.perform(get("/payments/webhook/vnpay")).andExpect(content().json("{\"ack\":\"OK\"}"));
        db.verify();
        verify(fcm, never()).send(any());
        verify(notifications, never()).trySession(any());
    }

    @Test
    void aFailedBookingPushStillAcknowledgesThePayment() throws Exception {
        when(gateway.verify(anyMap(), anyMap())).thenReturn(new Callback("DFOI42", 60000, "T1", Callback.Outcome.PAID));
        when(fcm.send(any())).thenThrow(new IllegalStateException("fcm down"));
        db.expect(once(), requestTo(DB + "/rpc/confirm_payment"))
                .andRespond(withSuccess(confirmed("CONFIRMED", "CONSULTATION", ",\"bookingId\":\"33333333-3333-3333-3333-333333333333\","
                        + "\"notify\":{\"token\":\"tok-d\",\"type\":\"BOOKING_REQUESTED\"}"), MediaType.APPLICATION_JSON));
        expectPaidPushLookups(false);
        mvc.perform(get("/payments/webhook/vnpay")).andExpect(content().json("{\"ack\":\"OK\"}"));
        db.verify();
        verify(fcm, times(2)).send(any());   // the pharmacist's and the patient's, both failed
    }

    @Test
    void aRepeatedCallbackIsAcknowledgedWithoutActivatingAgain() throws Exception {
        when(gateway.verify(anyMap(), anyMap())).thenReturn(new Callback("DFOI42", 60000, "T1", Callback.Outcome.PAID));
        db.expect(once(), requestTo(DB + "/rpc/confirm_payment"))
                .andRespond(withSuccess(confirmed("ALREADY_CONFIRMED", "CONSULTATION", ""), MediaType.APPLICATION_JSON));
        mvc.perform(get("/payments/webhook/vnpay"))
                .andExpect(content().json("{\"ack\":\"ALREADY_CONFIRMED\"}"));
        db.verify();
        verify(fcm, never()).send(any());
        verify(notifications, never()).trySession(any());
    }

    @Test
    void aWrongAmountIsRefusedByTheDatabaseAndActivatesNothing() throws Exception {
        when(gateway.verify(anyMap(), anyMap())).thenReturn(new Callback("DFOI42", 1000, "T1", Callback.Outcome.PAID));
        db.expect(once(), requestTo(DB + "/rpc/confirm_payment"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"amount mismatch: expected 199999, got 1000\"}"));
        mvc.perform(get("/payments/webhook/vnpay"))
                .andExpect(content().json("{\"ack\":\"BAD_AMOUNT\"}"));
        db.verify();
        verify(fcm, never()).send(any());
    }

    @Test
    void anUnknownOrderIsAcknowledgedSoTheGatewayStopsRetrying() throws Exception {
        when(gateway.verify(anyMap(), anyMap())).thenReturn(new Callback("DFOI123", 3000, "T", Callback.Outcome.PAID));
        db.expect(once(), requestTo(DB + "/rpc/confirm_payment"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"payment not found\"}"));
        mvc.perform(post("/payments/webhook/payos").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(content().json("{\"ack\":\"UNKNOWN_ORDER\"}"));
        db.verify();
    }

    @Test
    void aCancelledPaymentIsRecordedAsCancelled() throws Exception {
        when(gateway.verify(anyMap(), anyMap())).thenReturn(new Callback("DFOI42", 399999, "", Callback.Outcome.CANCELLED));
        db.expect(once(), requestTo(DB + "/rpc/fail_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_status").value("CANCELLED"))
                .andRespond(withSuccess("\"CANCELLED\"", MediaType.APPLICATION_JSON));
        mvc.perform(get("/payments/webhook/vnpay")).andExpect(content().json("{\"ack\":\"OK\"}"));
        db.verify();
    }

    @Test
    void anUnknownGatewayIs404() throws Exception {
        when(gateways.get("paypal")).thenReturn(Optional.empty());
        mvc.perform(post("/payments/webhook/paypal").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
    }

    // ---- status poll -----------------------------------------------------------------------------

    @Test
    void someoneElsesPaymentIs404() throws Exception {
        db.expect(once(), requestTo(startsWith(DB + "/payments")))
                .andExpect(queryParam("id", "eq." + PAYMENT))
                .andExpect(queryParam("patient_id", "eq." + USER))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        mvc.perform(get("/payments/" + PAYMENT).header("Authorization", signedIn()))
                .andExpect(status().isNotFound());
        db.verify();
    }

    @Test
    void aLatePendingPaymentIsSettledByAskingTheGateway() throws Exception {
        when(gateway.query(any())).thenReturn(new Callback("DFOI42", 399999, "T9", Callback.Outcome.PAID));
        // read (PENDING) → confirm → push → re-read (PAID) → subscription
        db.expect(once(), requestTo(startsWith(DB + "/payments?select")))
                .andExpect(queryParam("id", "eq." + PAYMENT))
                .andRespond(withSuccess(paymentRow("PENDING", 399999), MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(DB + "/rpc/confirm_payment"))
                .andRespond(withSuccess(confirmed("CONFIRMED", "SUBSCRIPTION", ""), MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/users")))
                .andRespond(withSuccess("[{\"fcm_token\":\"\"}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/payments?select")))
                .andExpect(queryParam("id", "eq." + PAYMENT))
                .andRespond(withSuccess(paymentRow("PAID", 399999), MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/subscriptions")))
                .andRespond(withSuccess("[{\"starts_at\":\"2026-10-09T05:00:00+00:00\",\"ends_at\":\"2026-11-09T05:00:00+00:00\"}]",
                        MediaType.APPLICATION_JSON));

        mvc.perform(get("/payments/" + PAYMENT).header("Authorization", signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.endsAt").value("2026-11-09T05:00:00+00:00"))
                .andExpect(jsonPath("$.purpose").value("SUBSCRIPTION"));
        db.verify();
    }

    @Test
    void theStatusOfAConsultationPaymentCarriesItsSessionAndRefund() throws Exception {
        db.expect(once(), requestTo(startsWith(DB + "/payments?select")))
                .andExpect(queryParam("select", containsString("purpose,session_id,booking_id,refund_reason,refunded_at")))
                .andRespond(withSuccess("[{\"id\":\"" + PAYMENT + "\",\"patient_id\":\"" + USER + "\",\"reference\":\"DFOI42\","
                        + "\"order_code\":42,\"amount\":60000,\"status\":\"REFUND_PENDING\",\"purpose\":\"CONSULTATION\","
                        + "\"package\":null,\"gateway\":\"VNPAY\",\"session_id\":\"s-1\",\"booking_id\":null,"
                        + "\"refund_reason\":\"REJECTED\",\"refunded_at\":null,\"created_at\":\"" + CREATED + "\"}]",
                        MediaType.APPLICATION_JSON));
        // no subscriptions lookup: not a subscription
        mvc.perform(get("/payments/" + PAYMENT).header("Authorization", signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REFUND_PENDING"))
                .andExpect(jsonPath("$.purpose").value("CONSULTATION"))
                .andExpect(jsonPath("$.sessionId").value("s-1"))
                .andExpect(jsonPath("$.bookingId").isEmpty())
                .andExpect(jsonPath("$.refundReason").value("REJECTED"))
                .andExpect(jsonPath("$.refundedAt").isEmpty())
                .andExpect(jsonPath("$.startsAt").doesNotExist());
        db.verify();
    }

    // ---- reconcile job ---------------------------------------------------------------------------

    private static String row(String ref, String created) {
        return row(ref, created, "SUBSCRIPTION");
    }

    private static String row(String ref, String created, String purpose) {
        return "{\"id\":\"" + PAYMENT + "\",\"patient_id\":\"" + USER + "\",\"reference\":\"" + ref + "\",\"order_code\":42,"
                + "\"amount\":399999,\"status\":\"PENDING\",\"purpose\":\"" + purpose + "\",\"package\":"
                + ("SUBSCRIPTION".equals(purpose) ? "\"FAMILY\"" : "null") + ",\"gateway\":\"VNPAY\","
                + "\"created_at\":\"" + created + "\"}";
    }

    @Test
    void reconcileNeedsTheCronSecret() throws Exception {
        mvc.perform(post("/jobs/payments/reconcile")).andExpect(status().isUnauthorized());
        mvc.perform(post("/jobs/payments/reconcile").header("X-Cron-Secret", "nope")).andExpect(status().isUnauthorized());
        db.verify();
    }

    @Test
    void reconcileSettlesWhatTheGatewayKnowsWithoutTheApp() throws Exception {
        String recent = Instant.now().minusSeconds(300).toString();
        db.expect(once(), requestTo(startsWith(DB + "/payments?select")))
                .andExpect(queryParam("status", "eq.PENDING"))
                .andExpect(queryParam("select", containsString("purpose")))
                .andRespond(withSuccess("[" + row("DFOI42", recent) + "," + row("DFOI43", CREATED) + ","
                        + row("DFOI44", recent) + "," + row("DFOI45", recent) + "]", MediaType.APPLICATION_JSON));
        when(gateway.query(any())).thenAnswer(inv -> {
            String ref = inv.<PaymentGateway.Order>getArgument(0).reference();
            return switch (ref) {
                case "DFOI42" -> new Callback(ref, 399999, "T9", Callback.Outcome.PAID);   // paid after the app stopped asking
                case "DFOI43", "DFOI45" -> new Callback(ref, 399999, "", Callback.Outcome.PENDING);
                default -> throw new IllegalStateException("vnpay querydr 99");
            };
        });
        // DFOI42 → activated
        db.expect(once(), requestTo(DB + "/rpc/confirm_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reference").value("DFOI42"))
                .andRespond(withSuccess(confirmed("CONFIRMED", "SUBSCRIPTION", ""), MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/users")))
                .andRespond(withSuccess("[{\"fcm_token\":\"\"}]", MediaType.APPLICATION_JSON));
        // DFOI43: days old and still unpaid → closed without asking the gateway (DFOI-494), so it stops showing as waiting
        db.expect(once(), requestTo(DB + "/rpc/fail_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reference").value("DFOI43"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_status").value("CANCELLED"))
                .andRespond(withSuccess("\"CANCELLED\"", MediaType.APPLICATION_JSON));
        // DFOI45: young and unpaid → left alone; DFOI44: the gateway errored → counted, the next run retries
        expectNoClosedConsultations();

        mvc.perform(post("/jobs/payments/reconcile").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checked").value(3))   // DFOI43 is past the window: not asked
                .andExpect(jsonPath("$.paid").value(1))
                .andExpect(jsonPath("$.expired").value(1))
                .andExpect(jsonPath("$.pending").value(1))
                .andExpect(jsonPath("$.errors").value(1))
                .andExpect(jsonPath("$.lastError").value("VNPAY DFOI44: vnpay querydr 99"));
        db.verify();
    }

    @Test
    void reconcileCancelsAnUnpaidConsultationAfter15MinutesButNotASubscription() throws Exception {
        String sixteenMinutes = Instant.now().minusSeconds(16 * 60).toString();
        db.expect(once(), requestTo(startsWith(DB + "/payments?select")))
                .andExpect(queryParam("status", "eq.PENDING"))
                .andRespond(withSuccess("[" + row("DFOI50", sixteenMinutes, "CONSULTATION") + ","
                        + row("DFOI51", sixteenMinutes, "SUBSCRIPTION") + "]", MediaType.APPLICATION_JSON));
        when(gateway.query(any())).thenAnswer(inv ->
                new Callback(inv.<PaymentGateway.Order>getArgument(0).reference(), 399999, "", Callback.Outcome.PENDING));
        db.expect(once(), requestTo(DB + "/rpc/fail_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reference").value("DFOI50"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_status").value("CANCELLED"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reason").value("expired: never paid at the gateway"))
                .andRespond(withSuccess("\"CANCELLED\"", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/users?select=fcm_token")))
                .andRespond(withSuccess("[{\"fcm_token\":\"tok-p\"}]", MediaType.APPLICATION_JSON));
        expectNoClosedConsultations();

        mvc.perform(post("/jobs/payments/reconcile").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checked").value(2))
                .andExpect(jsonPath("$.expired").value(1))
                .andExpect(jsonPath("$.pending").value(1));
        db.verify();
        // DFOI-331: the patient left without paying and is told the request never went out.
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("tok-p", sent.getValue().token());
        assertEquals(Map.of("type", "CONSULTATION_PAYMENT_EXPIRED", "paymentId", PAYMENT), sent.getValue().data());
    }

    @Test
    void cancelNeedsALoginAndClosesTheCallersUnpaidConsultation() throws Exception {
        mvc.perform(post("/payments/" + PAYMENT + "/cancel")).andExpect(status().isUnauthorized());
        String pending = paymentRow("PENDING", 60000).replace("SUBSCRIPTION", "CONSULTATION");
        db.expect(once(), requestTo(startsWith(DB + "/payments?select")))
                .andExpect(queryParam("patient_id", "eq." + USER))
                .andRespond(withSuccess(pending, MediaType.APPLICATION_JSON));
        when(gateway.query(any())).thenReturn(new Callback("DFOI42", 60000, "", Callback.Outcome.PENDING));
        db.expect(once(), requestTo(DB + "/rpc/fail_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_status").value("CANCELLED"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reason").value("cancelled: patient left the payment screen"))
                .andRespond(withSuccess("\"CANCELLED\"", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/payments?select")))
                .andRespond(withSuccess(pending.replace("PENDING", "CANCELLED"), MediaType.APPLICATION_JSON));
        mvc.perform(post("/payments/" + PAYMENT + "/cancel").header("Authorization", signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        db.verify();
    }

    @Test
    void cancelClosesTheCallersOpenSubscriptionCheckoutUnlessTheGatewaySaysItWasPaid() throws Exception {
        String pending = paymentRow("PENDING", 60000);
        db.expect(once(), requestTo(startsWith(DB + "/payments?select")))
                .andRespond(withSuccess(pending, MediaType.APPLICATION_JSON));
        when(gateway.query(any())).thenReturn(new Callback("DFOI42", 60000, "", Callback.Outcome.PENDING));
        db.expect(once(), requestTo(DB + "/rpc/fail_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_status").value("CANCELLED"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reason").value("cancelled: patient left the payment screen"))
                .andRespond(withSuccess("\"CANCELLED\"", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/payments?select")))
                .andRespond(withSuccess(pending.replace("PENDING", "CANCELLED"), MediaType.APPLICATION_JSON));
        mvc.perform(post("/payments/" + PAYMENT + "/cancel").header("Authorization", signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        db.verify();
    }

    private void expectNoClosedConsultations() {
        db.expect(once(), requestTo(startsWith(DB + "/payments?select")))
                .andExpect(queryParam("status", "eq.CANCELLED"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
    }

    @Test
    void reconcileAsksAgainAboutAConsultationItClosedAndRefundsALatePayment() throws Exception {
        String hourAgo = Instant.now().minusSeconds(3600).toString();
        db.expect(once(), requestTo(startsWith(DB + "/payments?select")))
                .andExpect(queryParam("status", "eq.PENDING"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        // Only payments this job closed itself, or the user left unpaid (DFOI-331/398), of either purpose.
        // A payment the gateway itself cancelled is never asked about again.
        db.expect(once(), request -> {
                    String url = java.net.URLDecoder.decode(request.getURI().toString(), java.nio.charset.StandardCharsets.UTF_8);
                    assertEquals(true, url.contains("failure_reason=in.(\"expired: never paid at the gateway\","
                            + "\"cancelled: patient left the payment screen\")"), url);
                })
                .andExpect(queryParam("status", "eq.CANCELLED"))
                .andExpect(request -> assertEquals(false, request.getURI().toString().contains("purpose="),
                        request.getURI().toString()))
                .andExpect(queryParam("created_at", startsWith("gte.")))
                .andRespond(withSuccess("[" + row("DFOI60", hourAgo, "CONSULTATION") + ","
                        + row("DFOI61", hourAgo, "CONSULTATION") + "]", MediaType.APPLICATION_JSON));
        when(gateway.query(any())).thenAnswer(inv -> {
            String ref = inv.<PaymentGateway.Order>getArgument(0).reference();
            return ref.equals("DFOI60")
                    ? new Callback(ref, 399999, "T7", Callback.Outcome.PAID)      // paid on the page after we closed it
                    : new Callback(ref, 399999, "", Callback.Outcome.PENDING);
        });
        db.expect(once(), requestTo(DB + "/rpc/confirm_payment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reference").value("DFOI60"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_amount").value(399999))
                .andRespond(withSuccess(confirmed("CONFIRMED", "CONSULTATION", ",\"refundReason\":\"LATE_PAYMENT\""),
                        MediaType.APPLICATION_JSON));

        mvc.perform(post("/jobs/payments/reconcile").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checked").value(0))
                .andExpect(jsonPath("$.latePaid").value(1))
                .andExpect(jsonPath("$.errors").value(0));
        db.verify();   // DFOI61 (still unpaid) reached no confirm_payment
        verify(fcm, never()).send(any());
    }

    @Test
    void anUnknownPackageIsRefusedBeforeTheDatabase() throws Exception {
        mvc.perform(post("/subscriptions/checkout").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"package\":\"PLATINUM\",\"gateway\":\"VNPAY\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("package must be FAMILY or GOLD"));
        db.verify();
    }

    @Test
    void theReturnPageNeedsNoLoginAndProvesNothing() throws Exception {
        mvc.perform(get("/payments/return").param("vnp_ResponseCode", "00"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("quay lại ứng dụng")));
        db.verify();
    }

    // ---- DFOI-233 / DFOI-295 ---------------------------------------------------------------------

    @Test
    void expiryJobNeedsTheCronSecret() throws Exception {
        mvc.perform(post("/jobs/subscriptions/expiry")).andExpect(status().isUnauthorized());
    }

    @Test
    void expiryJobRunsTheClaim() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/claim_subscription_expiries"))
                .andRespond(withSuccess("{\"expired\":[],\"bookings\":[]}", MediaType.APPLICATION_JSON));
        mvc.perform(post("/jobs/subscriptions/expiry").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expired").value(0));
        db.verify();
    }

    @Test
    void cancelPreviewNeedsALogin() throws Exception {
        mvc.perform(get("/subscriptions/cancel-preview")).andExpect(status().isUnauthorized());
    }

    @Test
    void cancelSendsTheReasonAsTyped() throws Exception {
        String response = """
                {"subscriptions":[{"packageName":"Gold Health"}],"endsAt":"2026-11-01T02:00:00Z",
                 "changed":true,"lockedMembers":[],"frozenGroups":[],"bookings":[],"token":null}
                """;
        db.expect(once(), requestTo(DB + "/rpc/cancel_subscription"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_user").value(USER))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_dry_run").value(true))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(DB + "/rpc/cancel_subscription"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_user").value(USER))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reason").value("Đổi ý"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_dry_run").value(false))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        mvc.perform(post("/subscriptions/cancel").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"reason":"Đổi ý"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.packages[0]").value("Gold Health"))
                .andExpect(jsonPath("$.endsAt").value("2026-11-01T02:00:00Z"));
        db.verify();
    }

    @Test
    void expiryJobWithAWrongSecretIs401() throws Exception {
        mvc.perform(post("/jobs/subscriptions/expiry").header("X-Cron-Secret", "nope")).andExpect(status().isUnauthorized());
    }

    @Test
    void cancelWithANonStringReasonIs400() throws Exception {
        for (String body : new String[]{"{\"reason\":{\"a\":1}}", "{\"reason\":5}"}) {
            mvc.perform(post("/subscriptions/cancel").header("Authorization", signedIn())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void cancelWithNothingActiveIs409() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/cancel_subscription"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"conflict: no active subscription\"}"));
        mvc.perform(post("/subscriptions/cancel").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict());
        db.verify();
    }

    // ---- refunds job (DFOI-308 D5) -------------------------------------------------------------

    @Test
    void refundsJobNeedsTheCronSecret() throws Exception {
        mvc.perform(post("/jobs/payments/refunds").header("X-Cron-Secret", "nope")).andExpect(status().isUnauthorized());
        db.verify();
    }

    @Test
    void refundsJobLeavesARowWhoseCompletionFailedWithoutFailingTheRefund() throws Exception {
        when(notices.drainQuietly()).thenReturn(1);
        db.expect(once(), requestTo(DB + "/rpc/claim_refunds"))
                .andRespond(withSuccess("{\"refunds\":[{\"paymentId\":\"a1\",\"reference\":\"DFOI7\",\"attempt\":1},"
                        + "{\"paymentId\":\"a2\",\"reference\":\"DFOI8\",\"attempt\":2}]}", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(DB + "/rpc/complete_refund"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_payment").value("a1"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_gateway_ref").value("SBRF-DFOI7-1"))
                .andRespond(withSuccess("{\"changed\":true}", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(DB + "/rpc/complete_refund"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_payment").value("a2"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        mvc.perform(post("/jobs/payments/refunds").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.claimed").value(2))
                .andExpect(jsonPath("$.refunded").value(1))
                .andExpect(jsonPath("$.failed").value(0))
                .andExpect(jsonPath("$.escalated").value(0))
                .andExpect(jsonPath("$.notified").value(1));
        db.verify();
    }

    @Test
    void aConfirmedPaymentDrainsTheOutbox() throws Exception {
        String session = "22222222-2222-2222-2222-222222222222";
        when(gateway.verify(anyMap(), anyMap())).thenReturn(new Callback("DFOI42", 60000, "T1", Callback.Outcome.PAID));
        db.expect(once(), requestTo(DB + "/rpc/confirm_payment"))
                .andRespond(withSuccess(confirmed("CONFIRMED", "CONSULTATION", ",\"sessionId\":\"" + session + "\""),
                        MediaType.APPLICATION_JSON));
        expectPaidPushLookups(true);
        mvc.perform(get("/payments/webhook/vnpay")).andExpect(content().json("{\"ack\":\"OK\"}"));
        db.verify();
        verify(notices).drainQuietly();
    }

    private void freePlan() {
        db.expect(once(), requestTo(DB + "/rpc/active_package"))
                .andRespond(withSuccess("\"FREE\"", MediaType.APPLICATION_JSON));
    }
}
