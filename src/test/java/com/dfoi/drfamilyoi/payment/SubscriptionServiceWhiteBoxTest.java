package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.service.BookingService;
import com.dfoi.drfamilyoi.service.ConsultationNotificationService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * White-box tests (Report 5, F141–F142): the branches of {@code status}, {@code reconcile} and {@code settle}
 * that the DFOI-331 tests do not reach — the 10-second query delay, the 15-second throttle, gateways that are
 * missing or unconfigured, every reconcile counter, the late-paid sweep and each database refusal.
 */
class SubscriptionServiceWhiteBoxTest {

    static final String REST = SubscriptionServiceTest.REST;
    static final String PAY = SubscriptionServiceTest.PAY;
    MockRestServiceServer db;
    FcmClient fcm = mock(FcmClient.class);
    Gateways gateways = mock(Gateways.class);
    PaymentGateway vnpay = mock(PaymentGateway.class);
    PaymentNotices notices = mock(PaymentNotices.class);
    SubscriptionService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients supabase = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        service = new SubscriptionService(supabase, gateways, PaymentGatewaysTest.PROPS, fcm,
                mock(ConsultationNotificationService.class), mock(BookingService.class), notices);
        when(fcm.send(any())).thenReturn(true);
        when(gateways.get("VNPAY")).thenReturn(Optional.of(vnpay));
        when(gateways.get("MOMO")).thenReturn(Optional.empty());
        when(vnpay.configured()).thenReturn(true);
        when(vnpay.code()).thenReturn("VNPAY");
    }

    private void get(String table, String json) {
        db.expect(once(), requestTo(startsWith(REST + table + "?"))).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private void rpc(String function, String json) {
        db.expect(once(), requestTo(REST + "rpc/" + function)).andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private void rpcRefuses(String function, String message) {
        db.expect(once(), requestTo(REST + "rpc/" + function))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .body("{\"code\":\"P0001\",\"message\":\"" + message + "\"}").contentType(MediaType.APPLICATION_JSON));
    }

    private static String subscription(String status, Instant created) {
        return row("SUBSCRIPTION", "VNPAY", status, created);
    }

    private static String row(String purpose, String gateway, String status, Instant created) {
        return "[{\"id\":\"" + PAY + "\",\"patient_id\":\"pt\",\"reference\":\"DFOI88\",\"order_code\":88,\"amount\":179000,"
                + "\"status\":\"" + status + "\",\"purpose\":\"" + purpose + "\",\"package\":\"FAMILY\",\"gateway\":\"" + gateway
                + "\",\"created_at\":\"" + created + "\"}]";
    }

    private static Callback report(Callback.Outcome outcome) {
        return new Callback("DFOI88", 179000, "t1", outcome);
    }

    // ---------------- F141 · SubscriptionService.status ----------------

    @Test
    void statusRejectsAnIdThatIsNotAUuid() {
        HttpError e = assertThrows(HttpError.class, () -> service.status("pt", "123"));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
        verifyNoInteractions(vnpay);
    }

    @Test
    void statusOfSomeoneElsesPaymentIsNotFound() {
        get("payments", "[]");
        HttpError e = assertThrows(HttpError.class, () -> service.status("pt", PAY));
        assertEquals(HttpStatus.NOT_FOUND, e.getStatus());
        db.verify();
    }

    @Test
    void aPaymentYoungerThanTenSecondsIsNotAskedAbout() {
        get("payments", subscription("PENDING", Instant.now()));
        assertEquals("PENDING", service.status("pt", PAY).get("status"));
        verify(vnpay, never()).query(any());
        db.verify();
    }

    @Test
    void aLateCallbackIsReplacedByAskingTheGatewayAndThePeriodIsReturned() {
        Instant created = Instant.now().minusSeconds(30);
        get("payments", subscription("PENDING", created));
        when(vnpay.query(any())).thenReturn(report(Callback.Outcome.PAID));
        rpc("confirm_payment", "{\"outcome\":\"ALREADY_CONFIRMED\"}");
        get("payments", subscription("PAID", created));
        get("subscriptions", "[{\"starts_at\":\"2026-11-15\",\"ends_at\":\"2026-12-15\",\"package\":\"FAMILY\"}]");

        Map<String, Object> out = service.status("pt", PAY);

        assertEquals("PAID", out.get("status"));
        assertEquals("2026-11-15", out.get("startsAt"));
        assertEquals("2026-12-15", out.get("endsAt"));
        db.verify();
    }

    @Test
    void aSecondPollWithinFifteenSecondsDoesNotAskTheGatewayAgain() {
        Instant created = Instant.now().minusSeconds(30);
        when(vnpay.query(any())).thenReturn(report(Callback.Outcome.PENDING));
        get("payments", subscription("PENDING", created));
        get("payments", subscription("PENDING", created)); // re-read after the (pending) query
        get("payments", subscription("PENDING", created));

        service.status("pt", PAY);
        service.status("pt", PAY);

        verify(vnpay, times(1)).query(any());
        db.verify();
    }

    @Test
    void aGatewayErrorDuringThePollStillAnswersPending() {
        get("payments", subscription("PENDING", Instant.now().minusSeconds(30)));
        when(vnpay.query(any())).thenThrow(new IllegalStateException("sandbox down"));

        assertEquals("PENDING", service.status("pt", PAY).get("status"));
        db.verify();
    }

    @Test
    void aPaidSubscriptionWithoutItsPeriodRowAnswersNullDates() {
        get("payments", subscription("PAID", Instant.now().minusSeconds(30)));
        get("subscriptions", "[]");

        Map<String, Object> out = service.status("pt", PAY);

        assertNull(out.get("startsAt"));
        assertNull(out.get("endsAt"));
        verify(vnpay, never()).query(any());
        db.verify();
    }

    // ---------------- F142 · SubscriptionService.reconcile / settle ----------------

    @Test
    void reconcileSkipsUnknownGatewaysAndPaymentsYoungerThanTenSeconds() {
        get("payments", "[" + row("SUBSCRIPTION", "MOMO", "PENDING", Instant.now().minusSeconds(600)).replaceAll("^\\[|]$", "")
                + "," + subscription("PENDING", Instant.now()).replaceAll("^\\[|]$", "") + "]");
        get("payments", "[]");

        Map<String, Object> out = service.reconcile();

        assertEquals(0, out.get("checked"));
        verify(vnpay, never()).query(any());
        db.verify();
    }

    @Test
    void anUnpaidSubscriptionIsLeftOpenForTwoHours() {
        get("payments", subscription("PENDING", Instant.now().minusSeconds(30 * 60)));
        when(vnpay.query(any())).thenReturn(report(Callback.Outcome.PENDING));
        get("payments", "[]");

        Map<String, Object> out = service.reconcile();

        assertEquals(1, out.get("checked"));
        assertEquals(1, out.get("pending"));
        assertEquals(0, out.get("expired"));
        db.verify(); // fail_payment was not called
    }

    @Test
    void anUnpaidSubscriptionOlderThanTwoHoursIsClosedWithoutAPush() {
        get("payments", subscription("PENDING", Instant.now().minusSeconds(3 * 3600)));
        when(vnpay.query(any())).thenReturn(report(Callback.Outcome.PENDING));
        rpc("fail_payment", "\"CANCELLED\"");
        get("payments", "[]");

        assertEquals(1, service.reconcile().get("expired"));
        verify(fcm, never()).send(any()); // only a consultation's patient is told
        db.verify();
    }

    @Test
    void aFailingQueryStillClosesAnAbandonedSubscription() {
        // DFOI-494: VNPay's query failed on every run and left unpaid checkouts PENDING forever.
        get("payments", subscription("PENDING", Instant.now().minusSeconds(3 * 3600)));
        when(vnpay.query(any())).thenThrow(new IllegalStateException("vnpay querydr 99"));
        rpc("fail_payment", "\"CANCELLED\"");
        get("payments", "[]");

        Map<String, Object> out = service.reconcile();

        assertEquals(1, out.get("expired"));
        assertEquals(1, out.get("errors"));
        assertEquals("VNPAY DFOI88: vnpay querydr 99", out.get("lastError"));
        db.verify();
    }

    @Test
    void aFailingQueryLeavesARecentCheckoutOpen() {
        get("payments", subscription("PENDING", Instant.now().minusSeconds(30 * 60)));
        when(vnpay.query(any())).thenThrow(new IllegalStateException("timeout"));
        get("payments", "[]");

        Map<String, Object> out = service.reconcile();

        assertEquals(0, out.get("expired"));
        assertEquals(1, out.get("errors"));
        db.verify(); // fail_payment was not called
    }

    @Test
    void aCheckoutOlderThanTheWindowIsClosedWithoutAskingTheGateway() {
        get("payments", subscription("PENDING", Instant.now().minus(java.time.Duration.ofDays(20))));
        rpc("fail_payment", "\"CANCELLED\"");
        get("payments", "[]");

        Map<String, Object> out = service.reconcile();

        assertEquals(1, out.get("expired"));
        assertEquals(0, out.get("checked"));
        verify(vnpay, never()).query(any());
        verify(fcm, never()).send(any());
        db.verify();
    }

    @Test
    void reconcileCountsPaidFailedAndErrors() {
        Instant old = Instant.now().minusSeconds(60);
        String three = "[" + String.join(",",
                subscription("PENDING", old).replaceAll("^\\[|]$", ""),
                subscription("PENDING", old).replaceAll("^\\[|]$", ""),
                subscription("PENDING", old).replaceAll("^\\[|]$", "")) + "]";
        get("payments", three);
        when(vnpay.query(any()))
                .thenReturn(report(Callback.Outcome.PAID))
                .thenReturn(report(Callback.Outcome.FAILED))
                .thenThrow(new IllegalStateException("timeout"));
        rpc("confirm_payment", "{\"outcome\":\"ALREADY_CONFIRMED\"}");
        rpc("fail_payment", "\"FAILED\"");
        get("payments", "[]");

        Map<String, Object> out = service.reconcile();

        assertEquals(3, out.get("checked"));
        assertEquals(1, out.get("paid"));
        assertEquals(1, out.get("failed"));
        assertEquals(1, out.get("errors"));
        db.verify();
    }

    @Test
    void anUnexpectedConfirmOutcomeIsAnErrorNotAPayment() {
        get("payments", subscription("PENDING", Instant.now().minusSeconds(60)));
        when(vnpay.query(any())).thenReturn(report(Callback.Outcome.PAID));
        rpc("confirm_payment", "{\"outcome\":\"SOMETHING_ELSE\"}");
        get("payments", "[]");

        Map<String, Object> out = service.reconcile();

        assertEquals(0, out.get("paid"));
        assertEquals(1, out.get("errors"));
        db.verify();
    }

    @Test
    void aPaymentPaidAfterItWasClosedIsConfirmedByTheLateSweep() {
        get("payments", "[]");
        get("payments", subscription("CANCELLED", Instant.now().minusSeconds(3 * 3600)));
        when(vnpay.query(any())).thenReturn(report(Callback.Outcome.PAID));
        rpc("confirm_payment", "{\"outcome\":\"ALREADY_CONFIRMED\"}");

        assertEquals(1, service.reconcile().get("latePaid"));
        db.verify();
    }

    @Test
    void aClosedPaymentStillUnpaidAtTheGatewayStaysClosed() {
        get("payments", "[]");
        get("payments", subscription("CANCELLED", Instant.now().minusSeconds(3 * 3600)));
        when(vnpay.query(any())).thenReturn(report(Callback.Outcome.CANCELLED));

        Map<String, Object> out = service.reconcile();

        assertEquals(0, out.get("latePaid"));
        assertEquals(0, out.get("errors"));
        db.verify(); // no confirm_payment, no fail_payment
    }

    @Test
    void aPendingReportNeedsNoDatabaseWrite() {
        assertEquals(PaymentGateway.Ack.OK, service.settle(report(Callback.Outcome.PENDING)));
        db.verify();
    }

    @Test
    void settleMapsEachDatabaseRefusalToItsAck() {
        rpcRefuses("confirm_payment", "payment not found");
        assertEquals(PaymentGateway.Ack.UNKNOWN_ORDER, service.settle(report(Callback.Outcome.PAID)));
        db.verify();

        db.reset();
        rpcRefuses("confirm_payment", "amount mismatch: expected 179000");
        assertEquals(PaymentGateway.Ack.BAD_AMOUNT, service.settle(report(Callback.Outcome.PAID)));
        db.verify();

        db.reset();
        rpcRefuses("fail_payment", "invalid: not pending");
        assertEquals(PaymentGateway.Ack.ERROR, service.settle(report(Callback.Outcome.CANCELLED)));
        db.verify();
    }
}
