package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.service.PlanCallService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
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
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Migration 103's endpoints over a scripted PostgREST: create + broadcast push, reject, cancel, expiry, accept race. */
@WebMvcTest(PlanCallController.class)
@Import({SecurityConfig.class, ConsultationRpc.class, PlanCallService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class PlanCallControllerTest {

    static final String PAT = "00000000-0000-0000-0000-00000000000a";
    static final String PH1 = "00000000-0000-0000-0000-0000000000a1";
    static final String PH2 = "00000000-0000-0000-0000-0000000000a2";
    static final String REQ = "50000000-0000-0000-0000-000000000001";
    static final String SESSION = "10000000-0000-0000-0000-000000000001";
    static final String RPC = "https://example.supabase.co/rest/v1/rpc/";
    static final String BASE = "/api/v1/consultations/plan-calls";

    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean SupabaseClients supabase;
    @MockitoBean FcmClient fcm;

    MockRestServiceServer db;
    @Autowired PlanCallService planCalls;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
        when(fcm.send(any())).thenReturn(true);
        planCalls.resetCooldowns();
    }

    @Test
    void aNewRequestWithin1MinuteOfCancellingIs429BeforeTheDatabaseAndPushesNobody() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_cancel"))
                .andRespond(withSuccess("{\"id\":\"" + REQ + "\",\"status\":\"CANCELLED\"}", MediaType.APPLICATION_JSON));
        String auth = as(PAT);
        mvc.perform(post(BASE + "/" + REQ + "/cancel").header("Authorization", auth)).andExpect(status().isOk());
        mvc.perform(post(BASE).header("Authorization", auth))
                .andExpect(status().isTooManyRequests())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.error").value("too many requests"));
        db.verify(); // plan_call_create was never called
        verify(fcm, never()).send(any());
    }

    private String as(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    private static String refusal(String message) {
        return "{\"code\":\"P0001\",\"message\":\"" + message + "\"}";
    }

    @Test
    void createPushesEveryOnDutyPharmacistAndNeverReturnsTheirTokens() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_create"))
                .andExpect(jsonPath("$.p_actor").value(PAT))
                .andExpect(jsonPath("$.p_pharmacist").value(org.hamcrest.Matchers.nullValue()))
                .andRespond(withSuccess("{\"id\":\"" + REQ + "\",\"status\":\"OPEN\",\"remainingSeconds\":180,"
                        + "\"existing\":false,\"source\":\"GROUP_QUOTA\",\"pharmacistTokens\":[\"tok-1\",\"tok-2\"]}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post(BASE).header("Authorization", as(PAT)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("OPEN"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.pharmacistTokens").doesNotExist());
        db.verify();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, times(2)).send(sent.capture());
        for (Notification n : sent.getAllValues()) {
            assertEquals(PlanCallService.REQUEST, n.data().get("type"));
            assertEquals(REQ, n.data().get("requestId"));
            assertEquals("consultation_requests", n.channel());
        }
    }

    @Test
    void createSendsTheSheetsTopicNoteAndFilesTrimmed() throws Exception {
        String f1 = "60000000-0000-0000-0000-000000000001", f2 = "60000000-0000-0000-0000-000000000002";
        db.expect(once(), requestTo(RPC + "plan_call_create"))
                .andExpect(jsonPath("$.p_topic").value("Tương tác thuốc"))
                .andExpect(jsonPath("$.p_note").value("Đang uống Warfarin"))
                .andExpect(jsonPath("$.p_attachments[0]").value(f1))
                .andExpect(jsonPath("$.p_attachments[1]").value(f2))
                .andRespond(withSuccess("{\"id\":\"" + REQ + "\",\"status\":\"OPEN\",\"topic\":\"Tương tác thuốc\"}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post(BASE).header("Authorization", as(PAT)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"topic\":\"  Tương tác thuốc \",\"note\":\"Đang uống Warfarin\",\"attachmentIds\":[\""
                                + f1 + "\",\"" + f2 + "\"]}"))
                .andExpect(status().isOk());
        db.verify();
    }

    @Test
    void createWithoutATopicSendsNoNewArgumentsSoItWorksBefore110() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_create"))
                .andExpect(jsonPath("$.p_topic").doesNotExist())
                .andExpect(jsonPath("$.p_note").doesNotExist())
                .andExpect(jsonPath("$.p_attachments").doesNotExist())
                .andRespond(withSuccess("{\"id\":\"" + REQ + "\",\"status\":\"OPEN\"}", MediaType.APPLICATION_JSON));
        mvc.perform(post(BASE).header("Authorization", as(PAT))).andExpect(status().isOk());
        db.verify();
    }

    @Test
    void aBadSheetIs400BeforeTheDatabase() throws Exception {
        String auth = as(PAT);
        String six = "[" + String.join(",", java.util.Collections.nCopies(6, "\"60000000-0000-0000-0000-000000000001\"")) + "]";
        for (String body : new String[] {
                "{\"topic\":\"" + "x".repeat(201) + "\"}",
                "{\"topic\":\"x\",\"note\":\"" + "y".repeat(2001) + "\"}",
                "{\"topic\":\"x\",\"attachmentIds\":" + six + "}",
                "{\"topic\":\"x\",\"attachmentIds\":[\"not-a-uuid\"]}",
                "{\"topic\":5}",
                "{\"attachmentIds\":\"oops\"}"}) {
            mvc.perform(post(BASE).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        verify(fcm, never()).send(any());
    }

    @Test
    void createForAChosenPharmacistSendsItToTheDatabase() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_create"))
                .andExpect(jsonPath("$.p_pharmacist").value(PH1))
                .andRespond(withSuccess("{\"id\":\"" + REQ + "\",\"status\":\"OPEN\",\"pharmacistTokens\":[\"tok\"]}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post(BASE).header("Authorization", as(PAT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"pharmacistId\":\"" + PH1 + "\"}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.pharmacistTokens").doesNotExist());
        db.verify();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, times(1)).send(sent.capture());
        Notification n = sent.getValue();
        assertEquals("Yêu cầu gọi theo gói", n.title());
        assertEquals("Một bệnh nhân chọn bạn để tư vấn. Nhận trước khi hết 3 phút.", n.body());
        assertEquals("consultation_requests", n.channel());
        assertEquals(PlanCallService.REQUEST, n.data().get("type"));
        assertEquals(REQ, n.data().get("requestId"));
    }

    @Test
    void createWithAnEmptyBodyBroadcastsWithANullPharmacist() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_create"))
                .andExpect(jsonPath("$.p_pharmacist").value(org.hamcrest.Matchers.nullValue()))
                .andRespond(withSuccess("{\"id\":\"" + REQ + "\",\"status\":\"OPEN\",\"pharmacistTokens\":[\"tok\"]}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post(BASE).header("Authorization", as(PAT)).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());
        db.verify();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("Có người cần tư vấn ngay. Nhận trước khi hết 3 phút.", sent.getValue().body());
    }

    @Test
    void createWithANonStringPharmacistIdIs400() throws Exception {
        for (String body : new String[]{"{\"pharmacistId\":5}", "{\"pharmacistId\":true}", "{\"pharmacistId\":{}}"}) {
            mvc.perform(post(BASE).header("Authorization", as(PAT)).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        db.verify();
    }

    @Test
    void createWithABadPharmacistIdIs400() throws Exception {
        mvc.perform(post(BASE).header("Authorization", as(PAT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"pharmacistId\":\"x\"}"))
                .andExpect(status().isBadRequest());
        db.verify();
    }

    @Test
    void createWithNoCallsLeftIs409AndPushesNobody() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_create"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body(refusal("conflict: no plan calls left")));
        mvc.perform(post(BASE).header("Authorization", as(PAT)))
                .andExpect(status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.error").value("no plan calls left"));
        verify(fcm, never()).send(any());
    }

    @Test
    void pendingIsTheDatabasesFifoList() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_pending"))
                .andExpect(jsonPath("$.p_actor").value(PH1))
                .andExpect(jsonPath("$.p_limit").value(50))
                .andRespond(withSuccess("{\"items\":[{\"id\":\"" + REQ + "\",\"patientName\":\"A\"}]}", MediaType.APPLICATION_JSON));
        mvc.perform(get(BASE + "/pending").header("Authorization", as(PH1)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items[0].id").value(REQ));
        db.verify();
    }

    @Test
    void pendingRejectsAnOutOfRangeLimitBeforeTheDatabase() throws Exception {
        mvc.perform(get(BASE + "/pending?limit=500").header("Authorization", as(PH1))).andExpect(status().isBadRequest());
    }

    @Test
    void rejectHidesItForThatPharmacistOnly() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_reject"))
                .andExpect(jsonPath("$.p_actor").value(PH1))
                .andExpect(jsonPath("$.p_request").value(REQ))
                .andRespond(withSuccess("{\"id\":\"" + REQ + "\",\"rejected\":true}", MediaType.APPLICATION_JSON));
        // 168: a quick request would have moved on; this one did not, so nobody is pushed.
        db.expect(once(), requestTo(RPC + "claim_quick_offer_push"))
                .andExpect(jsonPath("$.p_request").value(REQ))
                .andRespond(withSuccess("{\"pharmacistTokens\":[]}", MediaType.APPLICATION_JSON));
        mvc.perform(post(BASE + "/" + REQ + "/reject").header("Authorization", as(PH1))).andExpect(status().isOk());
        db.verify();
        verify(fcm, never()).send(any());
    }

    @Test
    void cancelAndExpiryAreTheDatabasesState() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_cancel"))
                .andExpect(jsonPath("$.p_actor").value(PAT))
                .andRespond(withSuccess("{\"id\":\"" + REQ + "\",\"status\":\"CANCELLED\"}", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(RPC + "plan_call_detail"))
                .andRespond(withSuccess("{\"id\":\"" + REQ + "\",\"status\":\"EXPIRED\",\"remainingSeconds\":0}", MediaType.APPLICATION_JSON));
        String auth = as(PAT);
        mvc.perform(post(BASE + "/" + REQ + "/cancel").header("Authorization", auth))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("CANCELLED"));
        mvc.perform(get(BASE + "/" + REQ).header("Authorization", auth))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("EXPIRED"));
        db.verify();
    }

    @Test
    void firstAcceptWinsAndOnlyTheWinnerTellsThePatient() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_accept"))
                .andExpect(jsonPath("$.p_actor").value(PH1))
                .andRespond(withSuccess("{\"accepted\":true,\"sessionId\":\"" + SESSION + "\",\"patientTokens\":[\"tok-pat\"],"
                        + "\"request\":{\"id\":\"" + REQ + "\",\"status\":\"ACCEPTED\"}}", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(RPC + "plan_call_accept"))
                .andExpect(jsonPath("$.p_actor").value(PH2))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body(refusal("conflict: already taken")));
        mvc.perform(post(BASE + "/" + REQ + "/accept").header("Authorization", as(PH1)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.sessionId").value(SESSION))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.patientTokens").doesNotExist());
        mvc.perform(post(BASE + "/" + REQ + "/accept").header("Authorization", as(PH2)))
                .andExpect(status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.error").value("already taken"));
        db.verify();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, timeout(1000).times(1)).send(sent.capture());
        assertEquals(PlanCallService.ACCEPTED, sent.getValue().data().get("type"));
        assertEquals(SESSION, sent.getValue().data().get("sessionId"));
    }

    @Test
    void acceptWhenThePatientRanOutMeanwhileTellsNobody() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_accept"))
                .andRespond(withSuccess("{\"accepted\":false,\"reason\":\"NO_QUOTA\",\"request\":{\"status\":\"CANCELLED\"}}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post(BASE + "/" + REQ + "/accept").header("Authorization", as(PH1)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.reason").value("NO_QUOTA"));
        verify(fcm, never()).send(any());
    }

    @Test
    void offDutyAcceptIs409() throws Exception {
        db.expect(once(), requestTo(RPC + "plan_call_accept"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body(refusal("conflict: on duty required to accept")));
        mvc.perform(post(BASE + "/" + REQ + "/accept").header("Authorization", as(PH1))).andExpect(status().isConflict());
    }

    @Test
    void aBadIdIs400WithoutTheDatabase() throws Exception {
        mvc.perform(post(BASE + "/not-a-uuid/accept").header("Authorization", as(PH1))).andExpect(status().isBadRequest());
        verify(fcm, never()).send(any());
    }

    @Test
    void unauthenticatedIsRefused() throws Exception {
        mvc.perform(post(BASE)).andExpect(status().isUnauthorized());
    }

    @Test
    void aFreeRequestGoesToFreeConsultCreateWithoutAPharmacistAndPushesTheReturnedTokens() throws Exception {
        db.expect(once(), requestTo(RPC + "free_consult_create"))
                .andExpect(jsonPath("$.p_actor").value(PAT))
                .andExpect(jsonPath("$.p_pharmacist").doesNotExist())
                .andExpect(jsonPath("$.p_topic").value("Đau đầu"))
                .andRespond(withSuccess("{\"id\":\"" + REQ + "\",\"status\":\"OPEN\",\"free\":true,\"source\":\"FREE\","
                        + "\"existing\":false,\"pharmacistTokens\":[\"tok-1\"]}", MediaType.APPLICATION_JSON));
        mvc.perform(post(BASE).header("Authorization", as(PAT)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"free\":true,\"topic\":\"Đau đầu\"}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.free").value(true))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.pharmacistTokens").doesNotExist());
        db.verify();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, times(1)).send(sent.capture());
        assertEquals("Yêu cầu tư vấn miễn phí", sent.getValue().title());
        assertEquals(PlanCallService.REQUEST, sent.getValue().data().get("type"));
    }

    @Test
    void aFreeRequestWithAPharmacistIs400() throws Exception {
        mvc.perform(post(BASE).header("Authorization", as(PAT)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"free\":true,\"pharmacistId\":\"" + PH1 + "\"}"))
                .andExpect(status().isBadRequest());
        verify(fcm, never()).send(any());
    }

    @Test
    void noFreePharmacistIs409() throws Exception {
        db.expect(once(), requestTo(RPC + "free_consult_create"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body(refusal("conflict: no free pharmacist")));
        mvc.perform(post(BASE).header("Authorization", as(PAT)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"free\":true}"))
                .andExpect(status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.error").value("no free pharmacist"));
        verify(fcm, never()).send(any());
    }
}
