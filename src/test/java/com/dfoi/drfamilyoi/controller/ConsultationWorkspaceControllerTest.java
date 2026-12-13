package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.payment.PaymentNotices;
import com.dfoi.drfamilyoi.service.ComplaintService;
import com.dfoi.drfamilyoi.service.ConsultationWorkspaceService;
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
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Migration 065's endpoints over a scripted PostgREST: actor forwarding, refusals, push. */
@WebMvcTest(ConsultationWorkspaceController.class)
@Import({SecurityConfig.class, ConsultationRpc.class, ConsultationWorkspaceService.class, ComplaintService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class ConsultationWorkspaceControllerTest {

    static final String PAT = "00000000-0000-0000-0000-00000000000a";
    static final String ADMIN = "00000000-0000-0000-0000-0000000000ad";
    static final String SESSION = "10000000-0000-0000-0000-000000000001";
    static final String MSG = "20000000-0000-0000-0000-000000000001";
    static final String REPORT = "30000000-0000-0000-0000-000000000001";
    static final String RPC = "https://example.supabase.co/rest/v1/rpc/";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    FcmClient fcm;
    @MockitoBean
    PaymentNotices notices;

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
    }

    private String as(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    @Test
    void unauthenticatedIsRefused() throws Exception {
        mvc.perform(get("/api/v1/consultations/" + SESSION + "/note")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/reports")).andExpect(status().isUnauthorized());
    }

    @Test
    void refusalsFromTheFunctionKeepTheirMeaning() throws Exception {
        db.expect(once(), requestTo(RPC + "consult_note_get"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"forbidden: not a participant\"}"));
        mvc.perform(get("/api/v1/consultations/" + SESSION + "/note").header("Authorization", as(PAT)))
                .andExpect(status().isForbidden())
                .andExpect(MockMvcResultMatchers.jsonPath("$.error")
                        .value("not a participant"));

        db.reset();
        db.expect(once(), requestTo(RPC + "consult_rate"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"conflict: PAY_001 consultation not completed\"}"));
        mvc.perform(post("/api/v1/consultations/" + SESSION + "/rating").header("Authorization", as(PAT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"rating\":5}"))
                .andExpect(status().isConflict())
                .andExpect(MockMvcResultMatchers.jsonPath("$.error")
                        .value("PAY_001 consultation not completed"));
    }

    @Test
    void emrPassesJsonThroughAndKeepsRefusals() throws Exception {
        db.expect(once(), requestTo(RPC + "consult_emr"))
                .andExpect(jsonPath("$.p_actor").value(PAT))
                .andExpect(jsonPath("$.p_session").value(SESSION))
                .andRespond(withSuccess("{\"patient\":{\"full_name\":\"Lan\"},\"allergies\":[],\"vitals\":[]}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/consultations/" + SESSION + "/emr").header("Authorization", as(PAT)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.patient.full_name").value("Lan"));

        db.reset();
        db.expect(once(), requestTo(RPC + "consult_emr"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"forbidden: session is not active\"}"));
        mvc.perform(get("/api/v1/consultations/" + SESSION + "/emr").header("Authorization", as(PAT)))
                .andExpect(status().isForbidden());

        db.reset();
        db.expect(once(), requestTo(RPC + "consult_emr"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"not found: session\"}"));
        mvc.perform(get("/api/v1/consultations/" + SESSION + "/emr").header("Authorization", as(PAT)))
                .andExpect(status().isNotFound());

        db.reset();
        mvc.perform(get("/api/v1/consultations/not-a-uuid/emr").header("Authorization", as(PAT)))
                .andExpect(status().isBadRequest());
        db.verify();
    }

    @Test
    void badIdsNeverReachTheDatabase() throws Exception {
        mvc.perform(post("/api/v1/consultations/not-a-uuid/end").header("Authorization", as(PAT)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/pharmacist/reviews").param("size", "500").header("Authorization", as(PAT)))
                .andExpect(status().isBadRequest());
        db.verify(); // nothing expected, nothing called
    }

    @Test
    void endPushesOnlyWhenThisCallEndedIt() throws Exception {
        String session = "{\"id\":\"" + SESSION + "\",\"status\":\"COMPLETED\"}";
        db.expect(once(), requestTo(RPC + "consult_end"))
                .andRespond(withSuccess("{\"session\":" + session + ",\"ended\":true,\"recipientToken\":\"tok-ph\","
                        + "\"recipientRole\":\"PHARMACIST\",\"enderName\":\"Nguyễn Thị Lan\"}", MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/consultations/" + SESSION + "/end").header("Authorization", as(PAT)))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value("COMPLETED"));
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals(ConsultationWorkspaceService.ENDED, sent.getValue().data().get("type"));

        db.reset();
        db.expect(once(), requestTo(RPC + "consult_end"))
                .andRespond(withSuccess("{\"session\":" + session + ",\"ended\":false,\"recipientToken\":null}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/consultations/" + SESSION + "/end").header("Authorization", as(PAT)))
                .andExpect(status().isOk());
        verify(fcm).send(any()); // still the one from before
    }

    @Test
    void reviewFiltersAreValidatedAndForwardedBeforePaging() throws Exception {
        db.expect(once(), requestTo(RPC + "pharmacist_reviews_filtered"))
                .andExpect(jsonPath("$.p_actor").value(PAT))
                .andExpect(jsonPath("$.p_min_rating").value(1))
                .andExpect(jsonPath("$.p_max_rating").value(2))
                .andExpect(jsonPath("$.p_offset").value(20))
                .andRespond(withSuccess("{\"ratingCount\":25,\"filteredCount\":21,\"hasMore\":false,\"items\":[]}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/pharmacist/reviews").param("page", "1").param("minRating", "1")
                .param("maxRating", "2").header("Authorization", as(PAT)))
                .andExpect(status().isOk()).andExpect(MockMvcResultMatchers.jsonPath("$.ratingCount").value(25));
        for (String[] range : new String[][]{{"0", "2"}, {"5", "3"}, {"1", "6"}}) {
            mvc.perform(get("/api/v1/pharmacist/reviews").param("minRating", range[0]).param("maxRating", range[1])
                    .header("Authorization", as(PAT))).andExpect(status().isBadRequest());
        }
        db.verify();
    }

    @Test
    void exactReviewHistoryForwardsActorAndRejectsInvalidIdsAndCursors() throws Exception {
        db.expect(once(), requestTo(RPC + "pharmacist_review_history"))
                .andExpect(jsonPath("$.p_actor").value(PAT)).andExpect(jsonPath("$.p_session").value(SESSION))
                .andExpect(jsonPath("$.p_after").value(51))
                .andRespond(withSuccess("{\"readOnly\":true,\"messages\":[],\"calls\":[],\"note\":\"saved\"}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/pharmacist/reviews/" + SESSION + "/history").param("after", "51")
                .header("Authorization", as(PAT))).andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.readOnly").value(true));
        mvc.perform(get("/api/v1/pharmacist/reviews/bad/history").header("Authorization", as(PAT)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/pharmacist/reviews/" + SESSION + "/history").param("after", "-1")
                .header("Authorization", as(PAT))).andExpect(status().isBadRequest());
        db.verify();
    }

    @Test
    void noteReviewsAndMinePassTheirArguments() throws Exception {
        db.expect(once(), requestTo(RPC + "consult_note_save"))
                .andExpect(jsonPath("$.p_content").value("S: lo tương tác"))
                .andRespond(withSuccess("{\"content\":\"S: lo tương tác\",\"editable\":true}", MediaType.APPLICATION_JSON));
        mvc.perform(put("/api/v1/consultations/" + SESSION + "/note").header("Authorization", as(PAT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"S: lo tương tác\"}"))
                .andExpect(status().isOk());

        db.reset();
        db.expect(once(), requestTo(RPC + "pharmacist_reviews"))
                .andExpect(jsonPath("$.p_limit").value(10))
                .andExpect(jsonPath("$.p_offset").value(20))
                .andRespond(withSuccess("{\"ratingAvg\":4.5,\"ratingCount\":2,\"items\":[]}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/pharmacist/reviews").param("page", "2").param("size", "10")
                        .header("Authorization", as(PAT)))
                .andExpect(status().isOk());

        db.reset();
        db.expect(once(), requestTo(RPC + "consult_mine"))
                .andExpect(jsonPath("$.p_status").value("ACTIVE"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/consultations/mine").param("status", "ACTIVE").header("Authorization", as(PAT)))
                .andExpect(status().isOk());
        db.verify();
    }

    @Test
    void complaintKeepsTheSelectedMessagesAndAdminReplyReachesTheUser() throws Exception {
        db.expect(once(), requestTo(RPC + "submit_report"))
                .andExpect(jsonPath("$.p_actor").value(PAT))
                .andExpect(jsonPath("$.p_topic").value("CONSULTATION"))
                .andExpect(jsonPath("$.p_session").value(SESSION))
                .andExpect(jsonPath("$.p_message_ids[0]").value(MSG))
                .andRespond(withSuccess("{\"id\":\"" + REPORT + "\",\"reference\":\"KN000001\",\"status\":\"OPEN\"}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/reports").header("Authorization", as(PAT)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"topic\":\"CONSULTATION\",\"reason\":\"Dược sĩ trả lời chưa rõ về liều dùng.\","
                                + "\"sessionId\":\"" + SESSION + "\",\"messageIds\":[\"" + MSG + "\"]}"))
                .andExpect(status().isCreated())
                .andExpect(MockMvcResultMatchers.jsonPath("$.reference").value("KN000001"));

        db.reset();
        db.expect(once(), requestTo(RPC + "admin_decide_report"))
                .andExpect(jsonPath("$.p_admin").value(ADMIN))
                .andExpect(jsonPath("$.p_status").value("RESOLVED"))
                .andRespond(withSuccess("{\"id\":\"" + REPORT + "\",\"reference\":\"KN000001\",\"status\":\"RESOLVED\","
                        + "\"adminNotes\":\"Đã nhắc dược sĩ.\",\"reporterToken\":\"tok-pat\"}", MediaType.APPLICATION_JSON));
        mvc.perform(patch("/admin/reports/" + REPORT).header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\",\"adminNotes\":\"Đã nhắc dược sĩ.\"}"))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.reporterToken").doesNotExist());
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("tok-pat", sent.getValue().token());
        assertEquals(ComplaintService.TYPE, sent.getValue().data().get("type"));
        assertEquals("Khiếu nại KN000001", sent.getValue().title());
        db.verify();
    }

    @Test
    void aFailedPushDoesNotFailTheWrite() throws Exception {
        when(fcm.send(any())).thenThrow(new RuntimeException("x"));
        db.expect(once(), requestTo(RPC + "consult_end"))
                .andRespond(withSuccess("{\"session\":{\"id\":\"" + SESSION + "\",\"status\":\"COMPLETED\"},\"ended\":true,"
                        + "\"recipientToken\":\"tok-ph\",\"recipientRole\":\"PHARMACIST\",\"enderName\":\"Lan\"}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/consultations/" + SESSION + "/end").header("Authorization", as(PAT)))
                .andExpect(status().isOk());
    }

    @Test
    void aDatabaseErrorThatWasNotRaisedOnPurposeIs502() throws Exception {
        db.expect(once(), requestTo(RPC + "consult_note_get"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"42501\",\"message\":\"permission denied for function x\"}"));
        mvc.perform(get("/api/v1/consultations/" + SESSION + "/note").header("Authorization", as(PAT)))
                .andExpect(status().isBadGateway());
    }

    @Test
    void raisedRefusalsMapToNotFoundAndBadRequest() throws Exception {
        db.expect(once(), requestTo(RPC + "consult_note_get"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"not found: session\"}"));
        mvc.perform(get("/api/v1/consultations/" + SESSION + "/note").header("Authorization", as(PAT)))
                .andExpect(status().isNotFound());

        db.reset();
        db.expect(once(), requestTo(RPC + "consult_note_get"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"invalid: content empty\"}"));
        mvc.perform(get("/api/v1/consultations/" + SESSION + "/note").header("Authorization", as(PAT)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void emptyOrMalformedBodiesAre400() throws Exception {
        for (String body : new String[]{"", "{not json"}) {
            mvc.perform(put("/api/v1/consultations/" + SESSION + "/note").header("Authorization", as(PAT))
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(MockMvcResultMatchers.jsonPath("$.error").value("malformed request body"));
        }
    }

    @Test
    void aNonNumericPageIs400() throws Exception {
        mvc.perform(get("/api/v1/pharmacist/reviews").param("page", "abc").header("Authorization", as(PAT)))
                .andExpect(status().isBadRequest())
                .andExpect(MockMvcResultMatchers.jsonPath("$.error").value("invalid parameter"));
    }

    @Test
    void previewCutsOnACodePoint() {
        String eighty = "a".repeat(79) + "😀😀";
        String p = ConsultationWorkspaceService.preview(eighty);
        assertEquals("a".repeat(79) + "…", p);
        assertEquals("ngắn", ConsultationWorkspaceService.preview("  ngắn "));
    }

    @Test
    void resolvingWithRefundCallsTheRefundFunctionAndStillPushesTheReporter() throws Exception {
        db.expect(once(), requestTo(RPC + "admin_decide_report"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_admin").value(ADMIN))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_report").value(REPORT))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_refund").value(true))
                .andRespond(withSuccess("{\"id\":\"" + REPORT + "\",\"reference\":\"KN000001\",\"status\":\"RESOLVED\","
                        + "\"reporterToken\":\"tok-pat\",\"payment\":{\"id\":\"pay1\",\"status\":\"REFUND_PENDING\",\"refundReason\":\"COMPLAINT\"}}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(patch("/admin/reports/" + REPORT).header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\",\"adminNotes\":\"Hoàn tiền.\",\"refund\":true}"))
                .andExpect(status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.reference").value("KN000001"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.payment.status").value("REFUND_PENDING"))
                .andExpect(MockMvcResultMatchers.jsonPath("$.reporterToken").doesNotExist());
        verify(fcm).send(any());
        db.verify();
    }

    @Test
    void aConflictFromTheRefundFunctionIs409() throws Exception {
        db.expect(once(), requestTo(RPC + "admin_decide_report"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"conflict: payment already refunded\"}"));
        mvc.perform(patch("/admin/reports/" + REPORT).header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\",\"refund\":true}"))
                .andExpect(status().isConflict());
        verify(fcm, never()).send(any());
        db.verify();
    }

    @Test
    void refundOnlyWithResolved() throws Exception {
        mvc.perform(patch("/admin/reports/" + REPORT).header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\",\"refund\":true}"))
                .andExpect(status().isBadRequest());
        db.verify();
    }

    @Test
    void endingASessionSendsThePaymentOutbox() throws Exception {
        db.expect(once(), requestTo(RPC + "consult_end"))
                .andRespond(withSuccess("{\"session\":{\"id\":\"" + SESSION + "\",\"status\":\"COMPLETED\"},\"ended\":true,"
                        + "\"recipientToken\":\"tok-ph\",\"recipientRole\":\"PHARMACIST\",\"enderName\":\"Lan\"}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/consultations/" + SESSION + "/end").header("Authorization", as(PAT)))
                .andExpect(status().isOk());
        verify(notices).drainQuietly();
    }
}
