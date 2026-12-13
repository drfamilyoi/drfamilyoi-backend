package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.call.ZegoCallback;
import com.dfoi.drfamilyoi.call.ZegoProperties;
import com.dfoi.drfamilyoi.call.ZegoTokenTest;
import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.service.CallService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Migration 072's endpoints over a scripted PostgREST: token issue, push, refusals, ZegoCloud callback. */
@WebMvcTest(CallController.class)
@Import({SecurityConfig.class, ConsultationRpc.class, CallService.class})
@EnableConfigurationProperties(ZegoProperties.class)
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "zego.app-id=1234567890",
        "zego.server-secret=0123456789abcdef0123456789abcdef", // fake
        "zego.callback-secret=fake-callback-secret",
})
class CallControllerTest {

    static final String PAT = "00000000-0000-0000-0000-00000000000a";
    static final String PH = "00000000-0000-0000-0000-0000000000a1";
    static final String SESSION = "10000000-0000-0000-0000-000000000001";
    static final String CALL = "40000000-0000-0000-0000-000000000001";
    static final String RPC = "https://example.supabase.co/rest/v1/rpc/";
    static final String SECRET = "0123456789abcdef0123456789abcdef";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    FcmClient fcm;
    @MockitoBean
    ReminderJob jobs;
    @MockitoBean
    Inbox inbox;

    MockRestServiceServer db;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
        when(fcm.send(any())).thenReturn(true);
        when(jobs.cronAuthorised(any())).thenAnswer(inv -> "s3cret".equals(inv.getArgument(0)));
    }

    private String as(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    @Test
    void callLogIsTheDatabasesAnswerForAParticipant() throws Exception {
        db.expect(once(), requestTo(RPC + "consultation_calls"))
                .andExpect(jsonPath("$.p_actor").value(PAT))
                .andExpect(jsonPath("$.p_session").value(SESSION))
                .andRespond(withSuccess("{\"calls\":[{\"callId\":\"" + CALL + "\",\"type\":\"VIDEO\","
                        + "\"outcome\":\"COMPLETED\",\"connectedSeconds\":332}],\"totalConnectedSeconds\":332,\"count\":1}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/consultations/" + SESSION + "/calls").header("Authorization", as(PAT)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.totalConnectedSeconds").value(332))
                .andExpect(MockMvcResultMatchers.jsonPath("$.calls[0].outcome").value("COMPLETED"));
        db.verify();
    }

    @Test
    void extendIsTheDatabasesAnswer() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_extend"))
                .andExpect(jsonPath("$.p_actor").value(PAT))
                .andExpect(jsonPath("$.p_session").value(SESSION))
                .andRespond(withSuccess("{\"calls\":[],\"count\":0,\"totalConnectedSeconds\":0,"
                        + "\"plan\":{\"units\":2,\"limitSeconds\":600,\"usedSeconds\":250,\"canExtend\":false}}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/consultations/" + SESSION + "/extend").header("Authorization", as(PAT)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.plan.limitSeconds").value(600));
        db.verify();
    }

    @Test
    void planCallJobNeedsTheCronSecretAndNotifiesBothSidesForFreeIdleTimeout() throws Exception {
        mvc.perform(post("/jobs/plan-calls")).andExpect(status().isUnauthorized());
        db.expect(once(), requestTo(RPC + "claim_plan_call_timeouts"))
                .andRespond(withSuccess("{\"endedCalls\":[{\"callId\":\"" + CALL + "\",\"sessionId\":\"" + SESSION
                        + "\",\"tokens\":[\"tok-a\",\"tok-b\"]}],\"endedSessions\":[{\"sessionId\":\"" + SESSION
                        + "\",\"reason\":\"FREE_IDLE_TIMEOUT\",\"patientTokens\":[\"tok-a\"],\"pharmacistTokens\":[\"tok-b\"]}]}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/jobs/plan-calls").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isOk());
        db.verify();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        // CALL_ENDED is data-only (no inbox); CONSULT_ENDED pushes skip the inbox, which gets one row per side.
        verify(fcm, org.mockito.Mockito.times(2)).send(sent.capture());
        assertTrue(sent.getAllValues().stream().allMatch(n -> "CALL_ENDED".equals(n.data().get("type"))));
        ArgumentCaptor<Notification> ended = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, org.mockito.Mockito.times(2)).send(ended.capture(), org.mockito.ArgumentMatchers.eq(false));
        for (String role : new String[] {"PATIENT", "PHARMACIST"}) {
            assertTrue(ended.getAllValues().stream().anyMatch(n -> "CONSULT_ENDED".equals(n.data().get("type"))
                    && role.equals(n.data().get("role")) && n.body().contains("5 phút không có cuộc gọi")));
            verify(inbox).record(org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(),
                    anyString(), org.mockito.ArgumentMatchers.contains("5 phút không có cuộc gọi"),
                    org.mockito.ArgumentMatchers.argThat(d -> role.equals(d.get("role"))));
        }
    }

    @Test
    void callLogOfSomeoneElsesSessionIs403() throws Exception {
        db.expect(once(), requestTo(RPC + "consultation_calls"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"forbidden: not a participant\"}"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/consultations/" + SESSION + "/calls").header("Authorization", as(PAT)))
                .andExpect(status().isForbidden());
        db.verify();
    }

    @Test
    void unauthenticatedIsRefused() throws Exception {
        mvc.perform(post("/api/v1/consultations/" + SESSION + "/calls")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/calls/" + CALL + "/join")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/calls/" + CALL + "/end")).andExpect(status().isUnauthorized());
    }

    @Test
    void startForwardsTheCallerIssuesARoomTokenAndRingsTheOtherSide() throws Exception {
        db.expect(once(), requestTo(RPC + "call_start"))
                .andExpect(jsonPath("$.p_actor").value(PAT))
                .andExpect(jsonPath("$.p_session").value(SESSION))
                .andExpect(jsonPath("$.p_type").value("VIDEO"))
                .andRespond(withSuccess("""
                        {"call_id":"%s","session_id":"%s","type":"VIDEO",
                         "caller_name":"Nguyễn Thị Lan","callee_token":"tok-ph"}""".formatted(CALL, SESSION),
                        MediaType.APPLICATION_JSON));
        String body = mvc.perform(post("/api/v1/consultations/" + SESSION + "/calls").header("Authorization", as(PAT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"VIDEO\"}"))
                .andExpect(status().isCreated())
                .andExpect(MockMvcResultMatchers.jsonPath("$.callId").value(CALL))
                .andExpect(MockMvcResultMatchers.jsonPath("$.roomId").value(CALL))
                .andExpect(MockMvcResultMatchers.jsonPath("$.sessionId").value(SESSION))
                .andExpect(MockMvcResultMatchers.jsonPath("$.appId").value(1234567890))
                .andExpect(MockMvcResultMatchers.jsonPath("$.userId").value(PAT))
                .andExpect(MockMvcResultMatchers.jsonPath("$.type").value("VIDEO"))
                .andReturn().getResponse().getContentAsString();
        db.verify();
        String token = JsonMapper.builder().build().readTree(body).path("token").asString();
        var info = ZegoTokenTest.decrypt(ZegoTokenTest.unpack(token), SECRET);
        assertEquals(PAT, info.path("user_id").asString());
        assertTrue(info.path("payload").asString().contains("\"room_id\":\"" + CALL + "\""));

        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        Notification n = sent.getValue();
        assertEquals("tok-ph", n.token());
        assertEquals("calls", n.channel());
        assertEquals("Cuộc gọi đến", n.title());
        assertEquals("Nguyễn Thị Lan đang gọi video cho bạn", n.body());
        assertEquals("INCOMING_CALL", n.data().get("type"));
        assertEquals(CALL, n.data().get("callId"));
        assertEquals(SESSION, n.data().get("sessionId"));
        assertEquals("VIDEO", n.data().get("callType"));
        assertEquals("Nguyễn Thị Lan", n.data().get("callerName"));
    }

    @Test
    void aFailedPushNeverFailsTheCall() throws Exception {
        when(fcm.send(any())).thenThrow(new IllegalStateException("fcm down"));
        db.expect(once(), requestTo(RPC + "call_start")).andRespond(withSuccess("""
                {"call_id":"%s","session_id":"%s","type":"VOICE",
                 "caller_name":"DS Mai","callee_token":"tok-pat"}""".formatted(CALL, SESSION),
                MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/consultations/" + SESSION + "/calls").header("Authorization", as(PH))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"VOICE\"}"))
                .andExpect(status().isCreated());
    }

    @Test
    void refusalsKeepTheirMeaning() throws Exception {
        db.expect(once(), requestTo(RPC + "call_start"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"forbidden: session is not active\"}"));
        mvc.perform(post("/api/v1/consultations/" + SESSION + "/calls").header("Authorization", as(PAT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"VOICE\"}"))
                .andExpect(status().isForbidden())
                .andExpect(MockMvcResultMatchers.jsonPath("$.error")
                        .value("session is not active"));

        db.reset();
        db.expect(once(), requestTo(RPC + "call_join"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"conflict: call has ended\"}"));
        mvc.perform(post("/api/v1/calls/" + CALL + "/join").header("Authorization", as(PH)))
                .andExpect(status().isConflict());
        verify(fcm, never()).send(any());
    }

    @Test
    void unreachableCalleeNamesTheRole() throws Exception {
        db.expect(once(), requestTo(RPC + "call_start"))
                .andRespond(withSuccess("{\"call_id\":\"" + CALL + "\",\"session_id\":\"" + SESSION + "\",\"type\":\"VOICE\","
                        + "\"callee_id\":\"" + PH + "\",\"callee_role\":\"PHARMACIST\",\"callee_token\":null,\"callee_tokens\":[]}",
                        MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(RPC + "call_end")).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/consultations/" + SESSION + "/calls").header("Authorization", as(PAT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"VOICE\"}"))
                .andExpect(status().is(422))
                .andExpect(MockMvcResultMatchers.jsonPath("$.error").value("callee unreachable PHARMACIST"));
        db.verify();
    }

    @Test
    void busyCalleeIs409WithTheRole() throws Exception {
        db.expect(once(), requestTo(RPC + "call_start"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"conflict: callee busy PATIENT\"}"));
        mvc.perform(post("/api/v1/consultations/" + SESSION + "/calls").header("Authorization", as(PH))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"VOICE\"}"))
                .andExpect(status().isConflict())
                .andExpect(MockMvcResultMatchers.jsonPath("$.error").value("callee busy PATIENT"));
        verify(fcm, never()).send(any());
    }

    @Test
    void endWithReasonBusyTellsTheOtherSide() throws Exception {
        db.expect(once(), requestTo(RPC + "call_end"))
                .andRespond(withSuccess("{\"call_id\":\"" + CALL + "\",\"ended\":true,\"end_tokens\":[\"tok-caller\"]}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/calls/" + CALL + "/end").header("Authorization", as(PH))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"deviceId\":\"device-ph-A1\",\"reason\":\"BUSY\"}"))
                .andExpect(status().isOk());
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("BUSY", sent.getValue().data().get("reason"));
    }

    @Test
    void badIdsNeverReachTheDatabase() throws Exception {
        mvc.perform(post("/api/v1/consultations/nope/calls").header("Authorization", as(PAT))
                .contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"VOICE\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/calls/nope/join").header("Authorization", as(PAT))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/calls/nope/end").header("Authorization", as(PAT))).andExpect(status().isBadRequest());
        db.verify();
    }

    @Test
    void joinIssuesATokenForTheJoiner() throws Exception {
        db.expect(once(), requestTo(RPC + "call_join"))
                .andExpect(jsonPath("$.p_actor").value(PH))
                .andExpect(jsonPath("$.p_call").value(CALL))
                .andRespond(withSuccess("""
                        {"call_id":"%s","session_id":"%s","type":"VOICE"}""".formatted(CALL, SESSION),
                        MediaType.APPLICATION_JSON));
        String body = mvc.perform(post("/api/v1/calls/" + CALL + "/join").header("Authorization", as(PH)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.userId").value(PH))
                .andExpect(MockMvcResultMatchers.jsonPath("$.roomId").value(CALL))
                .andReturn().getResponse().getContentAsString();
        String token = JsonMapper.builder().build().readTree(body).path("token").asString();
        var info = ZegoTokenTest.decrypt(ZegoTokenTest.unpack(token), SECRET);
        assertEquals(PH, info.path("user_id").asString());
        verify(fcm, never()).send(any());
    }

    @Test
    void endPushesDataOnlyOnceAndAnswersTheEndTime() throws Exception {
        db.expect(once(), requestTo(RPC + "call_end"))
                .andExpect(jsonPath("$.p_actor").value(PH))
                .andRespond(withSuccess("""
                        {"call_id":"%s","ended_at":"2026-10-14T03:00:00+00:00","ended":true,
                         "other_token":"tok-pat"}""".formatted(CALL), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/calls/" + CALL + "/end").header("Authorization", as(PH)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.callId").value(CALL))
                .andExpect(MockMvcResultMatchers.jsonPath("$.endedAt")
                        .value("2026-10-14T03:00:00+00:00"));
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertTrue(sent.getValue().isDataOnly());
        assertEquals("tok-pat", sent.getValue().token());
        assertEquals("CALL_ENDED", sent.getValue().data().get("type"));
        assertEquals(CALL, sent.getValue().data().get("callId"));

        db.reset();
        db.expect(once(), requestTo(RPC + "call_end")).andRespond(withSuccess("""
                {"call_id":"%s","ended_at":"2026-10-14T03:00:00+00:00","ended":false,
                 "other_token":null}""".formatted(CALL), MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/calls/" + CALL + "/end").header("Authorization", as(PAT)))
                .andExpect(status().isOk());
        verify(fcm).send(any()); // still the one from before
    }

    // ---- ZegoCloud callback ------------------------------------------------------------------

    static String signature(long ts) {
        return ZegoCallback.signature("fake-callback-secret", String.valueOf(ts), "350176");
    }

    @Test
    void callbackRecordsTheCalleesLoginAsJson() throws Exception {
        long ts = Instant.now().getEpochSecond();
        db.expect(once(), requestTo(RPC + "call_event"))
                .andExpect(jsonPath("$.p_call").value(CALL))
                .andExpect(jsonPath("$.p_user").value(PH))
                .andExpect(jsonPath("$.p_event").value("login"))
                .andExpect(jsonPath("$.p_at").value("2017-07-10T08:56:18.027Z"))
                .andRespond(withSuccess("null", MediaType.APPLICATION_JSON));
        mvc.perform(post("/zego/callback").contentType(MediaType.APPLICATION_JSON).content("""
                        {"event":"room_login","appid":"1234567890","timestamp":"%d","nonce":"350176","signature":"%s",
                         "room_id":"%s","room_name":"","room_seq":"6085791336856668982","user_account":"%s",
                         "user_nickname":"x","session_id":"792148503087288320","login_time":"1499676978027",
                         "user_role":"1","auth_level":"4","relogin":"0","user_update_seq":"1"}"""
                        .formatted(ts, signature(ts), CALL, PH)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(0));
        db.verify();
    }

    @Test
    void callbackUrlDecodesJsonValuesAndSkipsNulls() throws Exception {
        long ts = Instant.now().getEpochSecond();
        db.expect(once(), requestTo(RPC + "call_event"))
                .andExpect(jsonPath("$.p_event").value("login"))
                .andExpect(jsonPath("$.p_at").doesNotExist())
                .andRespond(withSuccess("null", MediaType.APPLICATION_JSON));
        mvc.perform(post("/zego/callback").contentType(MediaType.APPLICATION_JSON).content("""
                        {"event":"room%%5Flogin","timestamp":"%d","nonce":"350176","signature":"%s",
                         "room_id":"%s","user_account":"%s","login_time":null,"callback_data":null}"""
                        .formatted(ts, signature(ts), CALL, PH)))
                .andExpect(status().isOk());
        db.verify();
    }

    @Test
    void callbackAcceptsAFormPostedLogout() throws Exception {
        long ts = Instant.now().getEpochSecond();
        db.expect(once(), requestTo(RPC + "call_event"))
                .andExpect(jsonPath("$.p_event").value("logout"))
                .andExpect(jsonPath("$.p_user").value(PAT))
                .andRespond(withSuccess("null", MediaType.APPLICATION_JSON));
        mvc.perform(post("/zego/callback").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("event", "room_logout").param("timestamp", String.valueOf(ts)).param("nonce", "350176")
                        .param("signature", signature(ts)).param("room_id", CALL).param("user_account", PAT)
                        .param("login_time", "1663740623660").param("logout_time", "1663740627986").param("reason", "0"))
                .andExpect(status().isOk());
        db.verify();
    }

    @Test
    void callbackWithABadSignatureWritesNothing() throws Exception {
        long ts = Instant.now().getEpochSecond();
        mvc.perform(post("/zego/callback").contentType(MediaType.APPLICATION_JSON).content("""
                        {"event":"room_login","timestamp":"%d","nonce":"350176","signature":"%s",
                         "room_id":"%s","user_account":"%s","login_time":"1499676978027"}"""
                        .formatted(ts, "0".repeat(40), CALL, PH)))
                .andExpect(status().isUnauthorized());
        db.verify(); // no call_event
    }

    @Test
    void callbackForARoomThatIsNotACallIsAcknowledgedAndIgnored() throws Exception {
        long ts = Instant.now().getEpochSecond();
        mvc.perform(post("/zego/callback").contentType(MediaType.APPLICATION_JSON).content("""
                        {"event":"room_login","timestamp":"%d","nonce":"350176","signature":"%s",
                         "room_id":"rid_1242649","user_account":"%s","login_time":"1499676978027"}"""
                        .formatted(ts, signature(ts), PH)))
                .andExpect(status().isOk());
        db.verify();
    }
}
