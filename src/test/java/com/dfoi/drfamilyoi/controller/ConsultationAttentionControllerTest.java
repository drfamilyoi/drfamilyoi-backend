package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.service.ConsultationAttentionService;
import com.dfoi.drfamilyoi.supabase.*;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(ConsultationAttentionController.class)
@Import({SecurityConfig.class,ConsultationAttentionService.class})
@TestPropertySource(properties={"supabase.url=https://example.supabase.co","supabase.publishable-key=sb_publishable_test"})
class ConsultationAttentionControllerTest {
    static final String ACTOR="00000000-0000-0000-0000-000000000001";
    static final String SESSION="00000000-0000-0000-0000-000000000002";
    static final String RPC="https://example.supabase.co/rest/v1/rpc/consultation_attention_api";
    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean SupabaseClients clients;
    @MockitoBean FcmClient fcm;
    @MockitoBean ReminderJob jobs;
    MockRestServiceServer db;
    @BeforeEach void setup() {
        RestClient.Builder builder=RestClient.builder();
        db=MockRestServiceServer.bindTo(builder).build();
        SupabaseClients real=new SupabaseClients(new SupabaseProperties(
            "https://example.supabase.co","sb_publishable_test","sb_secret_test"),builder,JsonMapper.builder().build());
        when(clients.asAdmin()).thenAnswer(i -> real.asAdmin());
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg","ES256").subject(ACTOR).build());
        when(jobs.cronAuthorised(any())).thenAnswer(i -> "test-cron".equals(i.getArgument(0)));
    }
    static String ok(String data) { return "{\"code\":0,\"data\":"+data+"}"; }
    @Test void summaryUsesJwtActor() throws Exception {
        db.expect(requestTo(RPC)).andExpect(MockRestRequestMatchers.jsonPath("$.p_actor").value(ACTOR))
            .andExpect(MockRestRequestMatchers.jsonPath("$.p_operation").value("summary"))
            .andRespond(withSuccess(ok("{\"appointmentDue\":true,\"pharmacistMessage\":false}"),MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/consultations/attention").header("Authorization","Bearer t"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.appointmentDue").value(true));
        db.verify();
    }
    @Test void anonymousCannotReadOrAcknowledge() throws Exception {
        mvc.perform(get("/api/v1/consultations/attention")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/consultations/"+SESSION+"/entered").contentType(MediaType.APPLICATION_JSON)
            .content("{\"sequence\":\"0\"}")).andExpect(status().isUnauthorized());
        verifyNoInteractions(clients);
    }
    @Test void entryPreservesLargeCursorAndUsesAuthenticatedActor() throws Exception {
        db.expect(requestTo(RPC)).andExpect(MockRestRequestMatchers.jsonPath("$.p_actor").value(ACTOR))
            .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.sequence").value("9007199254740993"))
            .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.sessionId").value(SESSION))
            .andRespond(withSuccess(ok("{}"),MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/consultations/"+SESSION+"/entered").header("Authorization","Bearer t")
            .contentType(MediaType.APPLICATION_JSON).content("{\"sequence\":\"9007199254740993\",\"actor\":\"spoof\"}"))
            .andExpect(status().isOk());
        db.verify();
    }
    @Test void invalidCursorDoesNotReachDatabase() throws Exception {
        for(String sequence:List.of("-1","01","9223372036854775808","abc"))
            mvc.perform(post("/api/v1/consultations/"+SESSION+"/entered").header("Authorization","Bearer t")
                .contentType(MediaType.APPLICATION_JSON).content("{\"sequence\":\""+sequence+"\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(clients);
    }
    @Test void outsiderEntryRefusedWithoutPush() throws Exception {
        db.expect(requestTo(RPC)).andRespond(withSuccess("{\"code\":4005,\"httpStatus\":404}",MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/v1/consultations/"+SESSION+"/entered").header("Authorization","Bearer t")
            .contentType(MediaType.APPLICATION_JSON).content("{\"sequence\":\"0\"}"))
            .andExpect(status().isNotFound());
        verifyNoInteractions(fcm); db.verify();
    }
    @Test void cronRequiresSecretEvenWithUserJwt() throws Exception {
        mvc.perform(post("/jobs/bookings/due").header("Authorization","Bearer t")).andExpect(status().isUnauthorized());
        mvc.perform(post("/jobs/bookings/due").header("X-Cron-Secret","wrong")).andExpect(status().isUnauthorized());
        verifyNoInteractions(clients,fcm);
    }
    @Test void bothPhonesGetRoleAwarePushAndIndependentOutcome() throws Exception {
        db.expect(requestTo(RPC)).andExpect(MockRestRequestMatchers.jsonPath("$.p_operation").value("claim_due"))
            .andRespond(withSuccess(ok("{\"items\":["+item("PATIENT","p")+","+item("PHARMACIST","d")+"]}"),MediaType.APPLICATION_JSON));
        for(boolean success:List.of(true,false)) {
            db.expect(requestTo(RPC)).andExpect(MockRestRequestMatchers.jsonPath("$.p_operation").value("finish_due"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_arguments.success").value(success))
                .andRespond(withSuccess(ok("{}"),MediaType.APPLICATION_JSON));
        }
        when(fcm.send(any())).thenReturn(true).thenThrow(new IllegalStateException("provider unavailable"));
        mvc.perform(post("/jobs/bookings/due").header("X-Cron-Secret","test-cron"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.sent").value(1)).andExpect(jsonPath("$.failed").value(1));
        ArgumentCaptor<Notification> captured=ArgumentCaptor.forClass(Notification.class);
        verify(fcm,times(2)).send(captured.capture());
        assertEquals(List.of("PATIENT","PHARMACIST"),captured.getAllValues().stream().map(n->n.data().get("role")).toList());
        for(Notification n:captured.getAllValues()) {
            assertFalse(n.isDataOnly()); assertEquals("bookings",n.channel());
            assertEquals("BOOKING_DUE",n.data().get("type"));
        }
        db.verify();
    }
    static String item(String role,String token) {
        return "{\"bookingId\":\""+SESSION+"\",\"recipientId\":\""+ACTOR+"\",\"leaseId\":\""+SESSION+"\",\"token\":\""+token+"\",\"role\":\""+role+"\"}";
    }
    @Test void emptyClaimDoesNotSend() throws Exception {
        db.expect(requestTo(RPC)).andRespond(withSuccess(ok("{\"items\":[]}"),MediaType.APPLICATION_JSON));
        mvc.perform(post("/jobs/bookings/due").header("X-Cron-Secret","test-cron"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.sent").value(0));
        verifyNoInteractions(fcm);db.verify();
    }
}
