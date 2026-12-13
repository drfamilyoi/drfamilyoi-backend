package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationFees;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** DFOI-232: the controller + service over a scripted PostgREST; the RPC's own rules are 068's job. */
@WebMvcTest(BookingController.class)
@Import({SecurityConfig.class, BookingService.class, ConsultationFees.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class BookingControllerTest {

    static final String USER = "00000000-0000-0000-0000-00000000000a";
    static final String PHARMACIST = "22222222-2222-2222-2222-222222222222";
    static final String BOOKING = "33333333-3333-3333-3333-333333333333";
    static final String RPC = "https://example.supabase.co/rest/v1/rpc/consultation_booking_api";
    static final String FEES = "https://example.supabase.co/rest/v1/rpc/consultation_fees";
    static final String BODY = "{\"pharmacistId\":\"" + PHARMACIST + "\",\"startsAt\":\"2026-10-14T09:30:00+07:00\",\"topic\":\" Đau đầu \"}";

    @Autowired MockMvc mvc;
    @Autowired BookingService bookingService;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean SupabaseClients supabase;
    @MockitoBean FcmClient fcm;
    @MockitoBean Inbox inbox;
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

    static final String PLAN_RPC = "https://example.supabase.co/rest/v1/rpc/plan_booking_create";

    @Test
    void createWithAPlanCallBooksAndPushesThePharmacist() throws Exception {
        db.expect(once(), requestTo(PLAN_RPC))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_actor").value(USER))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.topic").value("Đau đầu"))
                .andRespond(withSuccess(ok("{\"booking\":" + booking("REQUESTED")
                        + ",\"quota\":{\"source\":\"TRIAL\",\"remaining\":1},"
                        + "\"notify\":{\"token\":\"tok-ph\",\"type\":\"BOOKING_REQUESTED\"}}"), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.booking.id").value(BOOKING))
                .andExpect(jsonPath("$.data.quota.source").value("TRIAL"))
                .andExpect(jsonPath("$.data.notify").doesNotExist());
        db.verify();
        Notification n = pushed();
        assertEquals("tok-ph", n.token());
        assertEquals("Yêu cầu đặt lịch mới", n.title());
        assertEquals("An · 09:30 14/10", n.body());
        assertEquals("bookings", n.channel());
        assertEquals("BOOKING_REQUESTED", n.data().get("type"));
        assertEquals(BOOKING, n.data().get("bookingId"));
    }

    @Test
    void createWithABlankNotifyTokenRecordsInboxOnly() throws Exception {
        db.expect(once(), requestTo(PLAN_RPC)).andRespond(withSuccess(ok("{\"booking\":" + booking("REQUESTED")
                + ",\"notify\":{\"token\":\"\",\"type\":\"BOOKING_REQUESTED\"}}"), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isCreated());
        verify(inbox).record(any(), any(), anyString(), anyString(), any());
        verify(fcm, never()).send(any());
    }

    @Test
    void createRejectsInvalidFieldsWithoutCallingTheDatabase() throws Exception {
        String auth = signedIn();
        String when = "2026-10-14T09:30:00+07:00";
        String head = "{\"pharmacistId\":\"" + PHARMACIST + "\",\"startsAt\":\"" + when + "\"";
        String[] bodies = {
                head.replace(when, "tomorrow") + ",\"topic\":\"a\"}",
                head + ",\"topic\":\"  \"}",
                head + ",\"topic\":\"" + "a".repeat(201) + "\"}",
                head + ",\"topic\":\"a\",\"requestNote\":\"" + "a".repeat(2001) + "\"}",
                head + ",\"topic\":5}",
                head + ",\"topic\":\"a\",\"requestNote\":true}",
                head.replace("\"" + PHARMACIST + "\"", "7") + ",\"topic\":\"a\"}",
                head.replace("\"" + when + "\"", "7") + ",\"topic\":\"a\"}",
        };
        for (String body : bodies) {
            mvc.perform(post("/api/v1/bookings").header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        db.verify();
    }

    static final String FILE = "3f5b2c1e-9d4a-4c6b-8e7f-1a2b3c4d5e6f";

    @Test
    void createPassesAttachmentIdsToTheDatabase() throws Exception {
        db.expect(once(), requestTo(PLAN_RPC))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.attachmentIds[0]").value(FILE))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.attachmentIds.length()").value(1))
                .andRespond(withSuccess(ok("{\"booking\":" + booking("REQUESTED")
                        + ",\"notify\":{\"token\":\"tok-ph\"}}"), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("}", ",\"attachmentIds\":[\"" + FILE + "\",\"" + FILE + "\"]}")))
                .andExpect(status().isCreated());
        db.verify();
    }

    @Test
    void createWithoutAttachmentIdsSendsNoKey() throws Exception {
        db.expect(once(), requestTo(PLAN_RPC))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.attachmentIds").doesNotExist())
                .andRespond(withSuccess(ok("{\"booking\":" + booking("REQUESTED")
                        + ",\"notify\":{\"token\":\"tok-ph\"}}"), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(BODY.replace("}", ",\"attachmentIds\":[]}")))
                .andExpect(status().isCreated());
        db.verify();
    }

    @Test
    void createRejectsBadAttachmentIdsWithoutCallingTheDatabase() throws Exception {
        String auth = signedIn();
        String six = String.join(",", java.util.Collections.nCopies(6, "\"" + FILE + "\""));
        for (String ids : new String[]{"\"" + FILE + "\"", "[\"x\"]", "[5]", "[" + six + "]"}) {
            mvc.perform(post("/api/v1/bookings").header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(BODY.replace("}", ",\"attachmentIds\":" + ids + "}")))
                    .andExpect(status().isBadRequest());
        }
        db.verify();
    }

    @Test
    void createWithNoCallsLeftIsStill4002() throws Exception {
        db.expect(once(), requestTo(PLAN_RPC)).andRespond(withSuccess(
                "{\"code\":4002,\"httpStatus\":403,\"message\":\"payment required\"}", MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(4002))
                .andExpect(jsonPath("$.message").value("payment required"));
        verify(fcm, never()).send(any());
    }

    @Test
    void createRejectsABadBodyWithoutCallingTheDatabase() throws Exception {
        String auth = signedIn();
        for (String body : new String[]{"{}", "{\"pharmacistId\":\"x\",\"startsAt\":\"2026-10-14T09:30:00+07:00\",\"topic\":\"a\"}"}) {
            mvc.perform(post("/api/v1/bookings").header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        db.verify();
    }

    @Test
    void slotsCarryThePharmacistsFee() throws Exception {
        db.expect(once(), requestTo(RPC))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_operation").value("slots"))
                .andRespond(withSuccess(ok("{\"pharmacistId\":\"" + PHARMACIST + "\",\"slotMinutes\":30,\"days\":[],"
                        + "\"serverNow\":\"2026-10-14T00:00:00+00:00\"}"), MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(FEES))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_pharmacists[0]").value(PHARMACIST))
                .andRespond(withSuccess("[{\"pharmacist_id\":\"" + PHARMACIST + "\",\"tier\":null,\"multiplier\":null,"
                        + "\"fee_vnd\":45000}]", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/bookings/slots").param("pharmacistId", PHARMACIST).header("Authorization", signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.slotMinutes").value(30))
                .andExpect(jsonPath("$.data.fee.tier").doesNotExist())
                .andExpect(jsonPath("$.data.fee.multiplier").doesNotExist())
                .andExpect(jsonPath("$.data.fee.feeVnd").value(45000));
        db.verify();
    }

    @Test
    void closedPagePassesValidatedCursorAndReturnsTheNextCursor() throws Exception {
        db.expect(once(), requestTo("https://example.supabase.co/rest/v1/rpc/consultation_closed_booking_page"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_actor").value(USER))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_sort").value("createdAt"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_after").value(BOOKING))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_limit").value(24))
                .andRespond(withSuccess(ok("{\"items\":[],\"nextCursor\":\"" + PHARMACIST + "\"}"),
                        MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/bookings/closed").param("sort", "createdAt")
                        .param("cursor", BOOKING).header("Authorization", signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nextCursor").value(PHARMACIST));
        db.verify();
    }

    @Test
    void closedPageRejectsAnOversizedLimitAndInvalidCursor() throws Exception {
        mvc.perform(get("/api/v1/bookings/closed").param("limit", "51")
                        .header("Authorization", signedIn()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/bookings/closed").param("cursor", "invalid")
                        .header("Authorization", signedIn()))
                .andExpect(status().isBadRequest());
        db.verify();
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
        verify(inbox).record(isNull(), isNull(), eq("Lịch hẹn đã được xác nhận"), anyString(),
                argThat(m -> "BOOKING_CONFIRMED".equals(m.get("type"))));
    }

    @Test
    void notifyRequestedWithoutTokenRecordsInInbox() {
        bookingService.notifyRequested(JsonMapper.builder().build().readTree(
                "{\"patientName\":\"Lan\",\"startsAt\":\"2026-10-14T02:30:00+00:00\"}"), BOOKING);
        verify(inbox).record(isNull(), isNull(), eq("Yêu cầu đặt lịch mới"), anyString(),
                argThat(m -> "BOOKING_REQUESTED".equals(m.get("type"))));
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

    static final String PROPOSAL = "44444444-4444-4444-8444-444444444444";
    static final String CHANGE = "https://example.supabase.co/rest/v1/rpc/consultation_booking_change";

    @Test
    void cancelTrimsTheReasonAndPushesTheOtherSideWithItsRole() throws Exception {
        db.expect(once(), requestTo(CHANGE))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_operation").value("cancel"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_actor").value(USER))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.id").value(BOOKING))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.reason").value("Bận việc"))
                .andRespond(withSuccess(ok("{\"booking\":" + booking("CANCELLED")
                        + ",\"notify\":{\"token\":\"tok-ph\",\"type\":\"BOOKING_CANCELLED\",\"role\":\"PHARMACIST\","
                        + "\"actorName\":\"An\",\"startsAt\":\"2026-10-14T02:30:00+00:00\",\"reason\":\"Bận việc\"}}"),
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/cancel").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"  Bận việc \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.booking.status").value("CANCELLED"))
                .andExpect(jsonPath("$.data.notify").doesNotExist());
        db.verify();
        Notification n = pushed();
        assertEquals("tok-ph", n.token());
        assertEquals("Lịch hẹn đã bị huỷ", n.title());
        assertEquals("An đã huỷ lịch 09:30 14/10 · Bận việc", n.body());
        assertEquals("bookings", n.channel());
        assertEquals("BOOKING_CANCELLED", n.data().get("type"));
        assertEquals("PHARMACIST", n.data().get("role"));
        assertEquals(BOOKING, n.data().get("bookingId"));
    }

    @Test
    void rescheduleSendsTheInstantAndPushesTheProposal() throws Exception {
        db.expect(once(), requestTo(CHANGE))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_operation").value("reschedule"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.startsAt").value("2026-10-15T03:00:00Z"))
                .andRespond(withSuccess(ok("{\"booking\":" + booking("CONFIRMED")
                        + ",\"notify\":{\"token\":\"tok-pa\",\"type\":\"BOOKING_CHANGE_PROPOSED\",\"role\":\"PATIENT\","
                        + "\"actorName\":\"Bình\",\"startsAt\":\"2026-10-15T03:00:00+00:00\"}}"), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/reschedule").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"startsAt\":\"2026-10-15T10:00:00+07:00\"}"))
                .andExpect(status().isOk());
        db.verify();
        Notification n = pushed();
        assertEquals("Đề nghị đổi giờ hẹn", n.title());
        assertEquals("Bình đề nghị chuyển sang 10:00 15/10. Bạn cần trả lời.", n.body());
        assertEquals("BOOKING_CHANGE_PROPOSED", n.data().get("type"));
        assertEquals("PATIENT", n.data().get("role"));
    }

    @Test
    void badChangeInputNeverReachesTheDatabase() throws Exception {
        String auth = signedIn();
        for (String body : new String[]{"{}", "{\"accept\":true}", "{\"accept\":false,\"proposalId\":\"bad\"}",
                "{\"accept\":\"yes\"}", "{\"accept\":1}"}) {
            mvc.perform(post("/api/v1/bookings/" + BOOKING + "/reschedule/answer").header("Authorization", auth)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/reschedule/withdraw").header("Authorization", auth))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/reschedule").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content("{\"startsAt\":\"tomorrow\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/cancel").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"" + "a".repeat(501) + "\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/bookings/not-a-uuid/cancel").header("Authorization", auth))
                .andExpect(status().isBadRequest());
        db.verify();
        verify(fcm, never()).send(any());
    }

    @Test
    void withdrawWithoutNotifySendsNothing() throws Exception {
        db.expect(once(), requestTo(CHANGE))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_operation").value("withdraw"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.proposalId").value(PROPOSAL))
                .andRespond(withSuccess(ok("{\"booking\":" + booking("CONFIRMED") + "}"), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/reschedule/withdraw").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"proposalId\":\"" + PROPOSAL + "\"}"))
                .andExpect(status().isOk());
        db.verify();
        verify(fcm, never()).send(any());
        verify(inbox, never()).record(any(), any(), anyString(), anyString(), any());
    }

    @Test
    void aPendingChangeConflictKeepsItsCode() throws Exception {
        db.expect(once(), requestTo(CHANGE))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_operation").value("reschedule"))
                .andRespond(withSuccess("{\"code\":4106,\"httpStatus\":409,\"message\":\"a change is already pending\"}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/reschedule").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"startsAt\":\"2026-10-15T10:00:00+07:00\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(4106));
        db.verify();
    }

    @Test
    void aStaleProposalConflictKeepsItsCode() throws Exception {
        db.expect(once(), requestTo(CHANGE))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.proposalId").value(PROPOSAL))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.accept").value(true))
                .andRespond(withSuccess("{\"code\":4107,\"httpStatus\":409,\"message\":\"proposal changed\"}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/bookings/" + BOOKING + "/reschedule/answer").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"accept\":true,\"proposalId\":\"" + PROPOSAL + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(4107));
        db.verify();
        verify(fcm, never()).send(any());
    }
}
