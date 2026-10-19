package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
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

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SubscriptionLifecycleTest {

    static final String RPC = "https://example.supabase.co/rest/v1/rpc/";
    static final String BOOKING = """
            {"bookingId":"B1","startsAt":"2026-10-20T02:00:00+00:00","patientName":"Bà Lan","patientToken":"tok-p",
             "pharmacistName":"DS Mai","pharmacistToken":"tok-ph"}""";

    private final FcmClient fcm = mock(FcmClient.class);
    private MockRestServiceServer db;
    private SubscriptionLifecycle lifecycle;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients clients = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(fcm.send(any())).thenReturn(true);
        lifecycle = new SubscriptionLifecycle(clients, fcm);
    }

    @Test
    void expiryPushesTheDowngradedUserAndBothSidesOfEachCancelledBooking() {
        db.expect(requestTo(RPC + "claim_subscription_expiries")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"expired\":[{\"userId\":\"U\",\"package\":\"GOLD\",\"packageName\":\"Gold Health\","
                        + "\"currentName\":\"Miễn phí\",\"token\":\"tok-u\"}],\"bookings\":[" + BOOKING + "]}",
                        MediaType.APPLICATION_JSON));
        assertEquals(Map.of("expired", 1, "notified", 1, "bookingsCancelled", 1), lifecycle.expire());

        ArgumentCaptor<Notification> n = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, times(3)).send(n.capture());
        List<Notification> sent = n.getAllValues();
        assertEquals("tok-u", sent.get(0).token());
        assertEquals("Gói Gold Health đã hết hạn", sent.get(0).title());
        assertEquals("payments", sent.get(0).channel());
        assertEquals(Map.of("type", "SUBSCRIPTION_EXPIRED"), sent.get(0).data());
        assertEquals("tok-p", sent.get(1).token());
        assertEquals("DS Mai · 09:00 20/10 · Gói Gold đã kết thúc", sent.get(1).body());
        assertEquals("tok-ph", sent.get(2).token());
        assertEquals("Bà Lan · 09:00 20/10 · bệnh nhân không còn gói Gold", sent.get(2).body());
        assertEquals(Map.of("type", "BOOKING_CANCELLED", "bookingId", "B1", "role", "PHARMACIST"), sent.get(2).data());
        assertEquals(Map.of("type", "BOOKING_CANCELLED", "bookingId", "B1", "role", "PATIENT"), sent.get(1).data());
        assertEquals("bookings", sent.get(2).channel());
        db.verify();
    }

    @Test
    void previewIsADryRunAndNeverReturnsTokensOrOtherPeoplesBookings() {
        db.expect(requestTo(RPC + "cancel_subscription"))
                .andExpect(content().json("{\"p_user\":\"U\",\"p_reason\":null,\"p_dry_run\":true}"))
                .andRespond(withSuccess("{\"subscriptions\":[{\"packageName\":\"Gold Health\"}],\"lockedMembers\":[\"An\"],"
                        + "\"frozenGroups\":[\"Nhà Quận 3\"],\"bookings\":[" + BOOKING + "],\"token\":\"tok-u\"}",
                        MediaType.APPLICATION_JSON));
        Map<String, Object> out = lifecycle.preview("U");
        assertEquals(Map.of("packages", List.of("Gold Health"), "lockedMembers", List.of("An"),
                "frozenGroups", List.of("Nhà Quận 3"), "bookingsCancelled", 1), out);
        assertFalse(out.toString().contains("tok-"));
        verify(fcm, never()).send(any());
    }

    @Test
    void cancelPushesTheUserAndTheBookingsThenReturnsTheImpact() {
        db.expect(requestTo(RPC + "cancel_subscription"))
                .andExpect(content().json("{\"p_user\":\"U\",\"p_reason\":\"đổi ý\",\"p_dry_run\":false}"))
                .andRespond(withSuccess("{\"subscriptions\":[{\"packageName\":\"Gold Health\"}],\"lockedMembers\":[],"
                        + "\"frozenGroups\":[],\"bookings\":[" + BOOKING + "],\"token\":\"tok-u\"}", MediaType.APPLICATION_JSON));
        assertEquals(1, lifecycle.cancel("U", "đổi ý").get("bookingsCancelled"));
        ArgumentCaptor<Notification> n = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, times(3)).send(n.capture());
        assertEquals("Đã huỷ gói Gold Health", n.getAllValues().get(0).title());
        assertEquals("tok-p", n.getAllValues().get(1).token());
        assertEquals("bookings", n.getAllValues().get(1).channel());
        assertEquals(Map.of("type", "BOOKING_CANCELLED", "bookingId", "B1", "role", "PATIENT"), n.getAllValues().get(1).data());
        assertEquals("tok-ph", n.getAllValues().get(2).token());
        assertEquals(Map.of("type", "BOOKING_CANCELLED", "bookingId", "B1", "role", "PHARMACIST"), n.getAllValues().get(2).data());
        assertEquals(Map.of("type", "SUBSCRIPTION_CANCELLED"), n.getAllValues().get(0).data());
    }

    @Test
    void nothingToCancelIs409AndSendsNothing() {
        db.expect(requestTo(RPC + "cancel_subscription")).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"P0001\",\"message\":\"conflict: no active subscription\"}"));
        HttpError e = assertThrows(HttpError.class, () -> lifecycle.cancel("U", null));
        assertEquals(HttpStatus.CONFLICT, e.getStatus());
        verify(fcm, never()).send(any());
    }

    @Test
    void aReasonOver500CharactersIsRejectedBeforeTheDatabase() {
        HttpError e = assertThrows(HttpError.class, () -> lifecycle.cancel("U", "x".repeat(501)));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
        db.verify(); // no request expected, none made
    }

    @Test
    void aFailingPushAfterTheCancelCommittedStillReturnsTheImpact() {
        when(fcm.send(any())).thenThrow(new RuntimeException("fcm down"));
        db.expect(requestTo(RPC + "cancel_subscription"))
                .andRespond(withSuccess("{\"subscriptions\":[{\"packageName\":\"Gold Health\"}],\"lockedMembers\":[],"
                        + "\"frozenGroups\":[],\"bookings\":[" + BOOKING + "],\"token\":\"tok-u\"}", MediaType.APPLICATION_JSON));
        Map<String, Object> out = lifecycle.cancel("U", null);
        assertEquals(List.of("Gold Health"), out.get("packages"));
        assertEquals(1, out.get("bookingsCancelled"));
    }

    @Test
    void cancelTitleJoinsDistinctPackageNames() {
        db.expect(requestTo(RPC + "cancel_subscription"))
                .andRespond(withSuccess("{\"subscriptions\":[{\"packageName\":\"Gia đình\"},{\"packageName\":\"Gold Health\"},"
                        + "{\"packageName\":\"Gold Health\"}],\"lockedMembers\":[],\"frozenGroups\":[],\"bookings\":[],"
                        + "\"token\":\"tok-u\"}", MediaType.APPLICATION_JSON));
        lifecycle.cancel("U", null);
        ArgumentCaptor<Notification> n = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(n.capture());
        assertEquals("Đã huỷ gói Gia đình, Gold Health", n.getValue().title());
    }

    @Test
    void anInvalidErrorFromTheDatabaseIs400() {
        db.expect(requestTo(RPC + "cancel_subscription")).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"P0001\",\"message\":\"invalid: reason too long\"}"));
        HttpError e = assertThrows(HttpError.class, () -> lifecycle.cancel("U", "x"));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
    }

    @Test
    void aBlankTokenIsNotCountedAsNotified() {
        db.expect(requestTo(RPC + "claim_subscription_expiries"))
                .andRespond(withSuccess("{\"expired\":[{\"userId\":\"U\",\"packageName\":\"Gold Health\","
                        + "\"currentName\":\"Miễn phí\",\"token\":\"  \"},{\"userId\":\"V\",\"packageName\":\"Gia đình\","
                        + "\"currentName\":\"Miễn phí\",\"token\":null}],\"bookings\":[]}", MediaType.APPLICATION_JSON));
        assertEquals(Map.of("expired", 2, "notified", 0, "bookingsCancelled", 0), lifecycle.expire());
        verify(fcm, never()).send(any());
    }
}
