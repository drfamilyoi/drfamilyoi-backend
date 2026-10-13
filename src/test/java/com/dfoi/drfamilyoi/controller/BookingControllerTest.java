package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.service.BookingService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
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

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** DFOI-232: the controller + service over a scripted PostgREST; the RPC's own rules are 068's job. */
@WebMvcTest(BookingController.class)
@Import({SecurityConfig.class, BookingService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class BookingControllerTest {

    static final String USER = "00000000-0000-0000-0000-00000000000a";
    static final String PHARMACIST = "22222222-2222-2222-2222-222222222222";
    static final String BOOKING = "33333333-3333-3333-3333-333333333333";
    static final String RPC = "https://example.supabase.co/rest/v1/rpc/consultation_booking_api";
    static final String BODY = "{\"pharmacistId\":\"" + PHARMACIST + "\",\"startsAt\":\"2026-10-14T09:30:00+07:00\",\"topic\":\" Đau đầu \"}";

    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean SupabaseClients supabase;
    @MockitoBean FcmClient fcm;
    @MockitoBean ReminderJob jobs;

    MockRestServiceServer db;

    @BeforeEach
    void setUp() {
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

    private static String booking(String status) {
        return "{\"id\":\"" + BOOKING + "\",\"patientName\":\"An\",\"pharmacistName\":\"Bình\","
                + "\"startsAt\":\"2026-10-14T02:30:00+00:00\",\"status\":\"" + status + "\",\"rejectReason\":\"Bận\"}";
    }

    private static String ok(String data) {
        return "{\"code\":0,\"httpStatus\":200,\"message\":\"OK\",\"data\":" + data + "}";
    }

    private Notification pushed() {
        ArgumentCaptor<Notification> n = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(n.capture());
        return n.getValue();
    }

    @Test
    void createReturns201PushesThePharmacistAndNeverLeaksTheToken() throws Exception {
        db.expect(once(), requestTo(RPC))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_operation").value("create"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_actor").value(USER))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.startsAt").value("2026-10-14T02:30:00Z"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.topic").value("Đau đầu"))
                .andRespond(withSuccess(ok("{\"booking\":" + booking("REQUESTED")
                        + ",\"notify\":{\"token\":\"tok-secret\",\"type\":\"BOOKING_REQUESTED\"}}"), MediaType.APPLICATION_JSON));

        mvc.perform(post("/api/v1/bookings").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.booking.id").value(BOOKING))
                .andExpect(content().string(not(containsString("notify"))))
                .andExpect(content().string(not(containsString("tok-secret"))));
        db.verify();
        Notification n = pushed();
        assertEquals("tok-secret", n.token());
        assertEquals("Yêu cầu đặt lịch mới", n.title());
        assertEquals("An · 09:30 14/10", n.body());
        assertEquals("bookings", n.channel());
        assertEquals("BOOKING_REQUESTED", n.data().get("type"));
        assertEquals(BOOKING, n.data().get("bookingId"));
    }

    @Test
    void aTakenSlotIsA409WithTheRpcCode() throws Exception {
        db.expect(once(), requestTo(RPC)).andRespond(withSuccess(
                "{\"code\":4101,\"httpStatus\":409,\"message\":\"slot taken\",\"data\":null}", MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(4101));
        verify(fcm, never()).send(any());
    }

    @Test
    void badInputIsRefusedBeforeTheDatabase() throws Exception {
        String auth = signedIn();
        for (String body : new String[]{
                "{\"pharmacistId\":\"nope\",\"startsAt\":\"2026-10-14T09:30:00+07:00\",\"topic\":\"x\"}",
                "{\"pharmacistId\":\"" + PHARMACIST + "\",\"startsAt\":\"tomorrow\",\"topic\":\"x\"}",
                "{\"pharmacistId\":\"" + PHARMACIST + "\",\"startsAt\":\"2026-10-14T09:30:00+07:00\",\"topic\":\"   \"}"}) {
            mvc.perform(post("/api/v1/bookings").header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(4001));
        }
        db.verify();   // no expectation was set: any call would have failed
    }

    @Test
    void rejectReasonOver500IsRefused() throws Exception {
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/reject").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"" + "a".repeat(501) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(4001));
        db.verify();
    }

    @Test
    void rejectPushesTheReasonToThePatient() throws Exception {
        db.expect(once(), requestTo(RPC))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_operation").value("reject"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.reason").value("Bận"))
                .andRespond(withSuccess(ok("{\"booking\":" + booking("REJECTED")
                        + ",\"notify\":{\"token\":\"tok\",\"type\":\"BOOKING_REJECTED\"}}"), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/reject").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Bận\"}"))
                .andExpect(status().isOk());
        Notification n = pushed();
        assertEquals("Lịch hẹn bị từ chối", n.title());
        assertEquals("Bình · 09:30 14/10 · Bận", n.body());
    }

    @Test
    void acceptWithABlankTokenSendsNothing() throws Exception {
        db.expect(once(), requestTo(RPC)).andRespond(withSuccess(ok("{\"booking\":" + booking("CONFIRMED")
                + ",\"notify\":{\"token\":\" \",\"type\":\"BOOKING_CONFIRMED\"}}"), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/accept").header("Authorization", signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.booking.status").value("CONFIRMED"));
        verify(fcm, never()).send(any());
    }

    @Test
    void joinReturnsTheSessionId() throws Exception {
        db.expect(once(), requestTo(RPC))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_operation").value("join"))
                .andRespond(withSuccess(ok("{\"sessionId\":\"" + PHARMACIST + "\",\"booking\":" + booking("CONFIRMED") + "}"),
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/join").header("Authorization", signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionId").value(PHARMACIST));
    }

    @Test
    void aBrokenPushDoesNotFailTheRequest() throws Exception {
        when(fcm.send(any())).thenThrow(new IllegalStateException("fcm down"));
        db.expect(once(), requestTo(RPC)).andRespond(withSuccess(ok("{\"booking\":" + booking("CONFIRMED")
                + ",\"notify\":{\"token\":\"tok\",\"type\":\"BOOKING_CONFIRMED\"}}"), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/accept").header("Authorization", signedIn()))
                .andExpect(status().isOk());
        verify(fcm).send(any());
    }

    @Test
    void expiryJobNeedsTheCronSecretThenPushesOnePerEntry() throws Exception {
        mvc.perform(post("/jobs/bookings/expiry"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorised"));
        db.verify();

        db.expect(once(), requestTo(RPC))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_operation").value("sweep"))
                .andRespond(withSuccess(ok("{\"expired\":2,\"notify\":["
                        + "{\"bookingId\":\"" + BOOKING + "\",\"token\":\"t1\",\"type\":\"BOOKING_EXPIRED\","
                        + "\"startsAt\":\"2026-10-14T02:30:00+00:00\",\"pharmacistName\":\"Bình\"},"
                        + "{\"bookingId\":\"" + PHARMACIST + "\",\"token\":\"t2\",\"type\":\"BOOKING_EXPIRED\","
                        + "\"startsAt\":\"2026-10-14T03:00:00+00:00\",\"pharmacistName\":\"Bình\"}]}"), MediaType.APPLICATION_JSON));
        mvc.perform(post("/jobs/bookings/expiry").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expired").value(2))
                .andExpect(jsonPath("$.notified").value(2));
        db.verify();
        ArgumentCaptor<Notification> n = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, times(2)).send(n.capture());
        assertEquals("Bình chưa phản hồi lịch 09:30 14/10", n.getAllValues().get(0).body());
        assertEquals("Yêu cầu đặt lịch đã hết hạn", n.getAllValues().get(0).title());
    }
}
