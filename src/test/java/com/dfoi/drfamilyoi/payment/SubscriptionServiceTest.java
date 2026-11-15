package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.service.BookingService;
import com.dfoi.drfamilyoi.service.ConsultationNotificationService;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** DFOI-331: the patient's pushes for a prepaid consultation, and leaving its payment screen unpaid. */
class SubscriptionServiceTest {

    static final String REST = "https://example.supabase.co/rest/v1/";
    static final String SESSION = "6f1c0a52-3c1e-4d55-9a7e-2b5f4f0d9a11";
    static final String PAY = "0b9e8c1d-6a4f-4f0e-8d3b-5c2a1e7f9d40";
    MockRestServiceServer db;
    FcmClient fcm = mock(FcmClient.class);
    Gateways gateways = mock(Gateways.class);
    PaymentGateway vnpay = mock(PaymentGateway.class);
    ConsultationNotificationService consultations = mock(ConsultationNotificationService.class);
    BookingService bookings = mock(BookingService.class);
    PaymentNotices notices = mock(PaymentNotices.class);
    SubscriptionService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients supabase = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        service = new SubscriptionService(supabase, gateways, PaymentGatewaysTest.PROPS, fcm, consultations, bookings, notices);
        when(fcm.send(any())).thenReturn(true);
        when(gateways.get("VNPAY")).thenReturn(Optional.of(vnpay));
        when(vnpay.configured()).thenReturn(true);
        when(vnpay.code()).thenReturn("VNPAY");
    }

    private void confirmAnswers(String json) {
        db.expect(once(), requestTo(REST + "rpc/confirm_payment"))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private void get(String table, String json) {
        db.expect(once(), requestTo(startsWith(REST + table + "?"))).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private Notification sent() {
        ArgumentCaptor<Notification> n = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(n.capture());
        return n.getValue();
    }

    private static String row(String status, Instant created) {
        return "[{\"id\":\"" + PAY + "\",\"patient_id\":\"pt\",\"reference\":\"DFOI77\",\"order_code\":77,\"amount\":60000,"
                + "\"status\":\"" + status + "\",\"purpose\":\"CONSULTATION\",\"gateway\":\"VNPAY\",\"created_at\":\"" + created + "\"}]";
    }

    @Test
    void anInstantRequestPaidTellsThePatientWhichPharmacistHasIt() {
        confirmAnswers("{\"outcome\":\"CONFIRMED\",\"purpose\":\"CONSULTATION\",\"paymentId\":\"" + PAY + "\","
                + "\"patientId\":\"pt\",\"pharmacistId\":\"ph\",\"sessionId\":\"" + SESSION + "\",\"notifySession\":true}");
        get("users", "[{\"fcm_token\":\"tok-p\"}]");
        get("payments", "[{\"amount\":60000}]");
        get("users", "[{\"full_name\":\"Trần Minh\"}]");

        assertEquals(PaymentGateway.Ack.OK, service.settle(new Callback("DFOI77", 60000, "t1", Callback.Outcome.PAID)));

        verify(consultations).trySession(UUID.fromString(SESSION));
        Notification n = sent();
        assertEquals("tok-p", n.token());
        assertEquals("Đã thanh toán 60.000₫", n.title());
        assertEquals("Yêu cầu tư vấn đã gửi tới dược sĩ Trần Minh.", n.body());
        assertEquals(Map.of("type", "CONSULTATION_PAID", "paymentId", PAY, "sessionId", SESSION), n.data());
        assertEquals("payments", n.channel());
        db.verify();
    }

    @Test
    void aBookingPaidSaysItWaitsForThePharmacist() {
        confirmAnswers("{\"outcome\":\"CONFIRMED\",\"purpose\":\"CONSULTATION\",\"paymentId\":\"" + PAY + "\","
                + "\"patientId\":\"pt\",\"pharmacistId\":\"ph\",\"bookingId\":\"b1\",\"notify\":{\"token\":\"tok-ph\","
                + "\"type\":\"BOOKING_REQUESTED\",\"patientName\":\"An\",\"startsAt\":\"2026-10-30T02:00:00+00:00\"}}");
        get("users", "[{\"fcm_token\":\"tok-p\"}]");
        get("payments", "[{\"amount\":90000}]");

        service.settle(new Callback("DFOI77", 90000, "t1", Callback.Outcome.PAID));

        verify(bookings).notifyRequested(any(), eq("b1"));
        Notification n = sent();
        assertEquals("Đã thanh toán 90.000₫", n.title());
        assertEquals("Lịch hẹn 09:00 30/10 đã gửi, chờ dược sĩ xác nhận.", n.body());
        assertEquals(Map.of("type", "CONSULTATION_PAID", "paymentId", PAY, "bookingId", "b1"), n.data());
        db.verify();
    }

    @Test
    void aConfirmThatEndedInARefundSendsNoPaidPush() {
        confirmAnswers("{\"outcome\":\"CONFIRMED\",\"purpose\":\"CONSULTATION\",\"paymentId\":\"" + PAY + "\","
                + "\"patientId\":\"pt\",\"pharmacistId\":\"ph\",\"refundReason\":\"LATE_PAYMENT\"}");

        service.settle(new Callback("DFOI77", 60000, "t1", Callback.Outcome.PAID));

        verify(fcm, never()).send(any());
        verify(notices).drainQuietly(); // PAYMENT_REFUNDED comes from the outbox
        db.verify();
    }

    @Test
    void leavingAnUnpaidCheckoutCancelsItAfterAskingTheGateway() {
        get("payments", row("PENDING", Instant.now()));
        when(vnpay.query(any())).thenReturn(new Callback("DFOI77", 60000, null, Callback.Outcome.PENDING));
        db.expect(once(), requestTo(REST + "rpc/fail_payment"))
                .andExpect(jsonPath("$.p_reference").value("DFOI77"))
                .andExpect(jsonPath("$.p_status").value("CANCELLED"))
                .andExpect(jsonPath("$.p_reason").value(SubscriptionService.LEFT_UNPAID))
                .andRespond(withSuccess("\"CANCELLED\"", MediaType.APPLICATION_JSON));
        get("payments", row("CANCELLED", Instant.now()));

        assertEquals("CANCELLED", service.cancel("pt", PAY).get("status"));
        db.verify();
    }

    @Test
    void leavingRightAfterPayingConfirmsInsteadOfCancelling() {
        get("payments", row("PENDING", Instant.now()));
        when(vnpay.query(any())).thenReturn(new Callback("DFOI77", 60000, "t9", Callback.Outcome.PAID));
        confirmAnswers("{\"outcome\":\"CONFIRMED\",\"purpose\":\"CONSULTATION\",\"paymentId\":\"" + PAY + "\","
                + "\"patientId\":\"pt\",\"pharmacistId\":\"ph\",\"sessionId\":\"" + SESSION + "\",\"notifySession\":true}");
        get("users", "[{\"fcm_token\":null}]"); // no device: the paid push stops here
        get("payments", row("PAID", Instant.now()).replace("}]", ",\"session_id\":\"" + SESSION + "\"}]"));

        Map<String, Object> out = service.cancel("pt", PAY);

        assertEquals("PAID", out.get("status"));
        assertEquals(SESSION, out.get("sessionId"));
        db.verify();
    }

    @Test
    void cancelRefusesAMalformedId() {
        // DFOI-398: a subscription checkout can be cancelled too (PaymentControllerTest covers it).
        assertThrows(HttpError.class, () -> service.cancel("pt", "not-a-uuid"));
    }

    @Test
    void reconcileTellsThePatientAnAbandonedConsultationWasNeverSent() {
        get("payments", row("PENDING", Instant.now().minusSeconds(20 * 60)));
        when(vnpay.query(any())).thenReturn(new Callback("DFOI77", 60000, null, Callback.Outcome.PENDING));
        db.expect(once(), requestTo(REST + "rpc/fail_payment"))
                .andExpect(jsonPath("$.p_reason").value(SubscriptionService.NEVER_PAID))
                .andRespond(withSuccess("\"CANCELLED\"", MediaType.APPLICATION_JSON));
        get("users", "[{\"fcm_token\":\"tok-p\"}]");
        // The late-paid sweep also asks again about checkouts the patient left.
        db.expect(once(), request -> {
            String url = URLDecoder.decode(request.getURI().toString(), StandardCharsets.UTF_8);
            assertTrue(url.contains(SubscriptionService.NEVER_PAID) && url.contains(SubscriptionService.LEFT_UNPAID), url);
        }).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        Map<String, Object> out = service.reconcile();

        assertEquals(1, out.get("expired"));
        Notification n = sent();
        assertEquals("Thanh toán chưa hoàn tất", n.title());
        assertEquals(Map.of("type", "CONSULTATION_PAYMENT_EXPIRED", "paymentId", PAY), n.data());
        db.verify();
    }

    @Test
    void reconcileSaysNothingWhenACallbackSettledItFirst() {
        get("payments", row("PENDING", Instant.now().minusSeconds(20 * 60)));
        when(vnpay.query(any())).thenReturn(new Callback("DFOI77", 60000, null, Callback.Outcome.PENDING));
        db.expect(once(), requestTo(REST + "rpc/fail_payment"))
                .andRespond(withSuccess("\"PAID\"", MediaType.APPLICATION_JSON));
        get("payments", "[]");

        service.reconcile();

        verify(fcm, never()).send(any());
        db.verify();
    }

    // ---- DFOI-385: no downgrade while a higher plan is active ----

    private void activePlan(String code) {
        db.expect(once(), requestTo(REST + "rpc/active_package"))
                .andExpect(jsonPath("$.p_user").value("pt"))
                .andRespond(withSuccess("\"" + code + "\"", MediaType.APPLICATION_JSON));
    }

    @Test
    void aGoldUserCannotCheckOutTheLowerFamilyPlan() {
        activePlan("GOLD");

        HttpError e = assertThrows(HttpError.class, () -> service.checkout("pt", "FAMILY", "VNPAY", "YEARLY", "1.2.3.4"));

        assertEquals(HttpStatus.CONFLICT, e.getStatus());
        assertEquals("lower plan than active", e.getMessage());
        db.verify(); // no payment was created
    }

    @Test
    void anUpgradeOrRenewalStillReachesThePaymentStep() {
        for (String[] c : new String[][]{{"FAMILY", "GOLD"}, {"GOLD", "GOLD"}, {"FREE", "FAMILY"}}) {
            db.reset();
            activePlan(c[0]);
            db.expect(once(), requestTo(REST + "rpc/create_subscription_payment"))
                    .andExpect(jsonPath("$.p_package").value(c[1]))
                    .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                            .body("{\"code\":\"XX000\",\"message\":\"stop here\"}").contentType(MediaType.APPLICATION_JSON));

            assertThrows(PostgrestException.class, () -> service.checkout("pt", c[1], "VNPAY", null, "1.2.3.4"),
                    c[0] + " -> " + c[1]);
            db.verify();
        }
    }

    @Test
    void theDatabaseRefusalAfterARaceIsAlsoA409() {
        activePlan("FAMILY");
        db.expect(once(), requestTo(REST + "rpc/create_subscription_payment"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .body("{\"code\":\"P0001\",\"message\":\"conflict: lower plan than active\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        HttpError e = assertThrows(HttpError.class, () -> service.checkout("pt", "FAMILY", "VNPAY", null, "1.2.3.4"));

        assertEquals(HttpStatus.CONFLICT, e.getStatus());
        // Also a "conflict:" — must not be reported as DFOI-398's "checkout in progress".
        assertEquals("lower plan than active", e.getMessage());
        db.verify();
    }
}
