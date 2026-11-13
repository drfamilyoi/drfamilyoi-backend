package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.*;
import com.dfoi.drfamilyoi.service.ConsultationNotificationService;
import com.dfoi.drfamilyoi.service.ConsultationRequestService;
import com.dfoi.drfamilyoi.service.ConsultationCoverageService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import java.time.*;
import java.util.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** MVC slice only. JWT decoder, RPC and notifications replaced; fees over a scripted PostgREST. */
@WebMvcTest(ConsultationController.class)
@Import({SecurityConfig.class, ConsultationRequestService.class, ConsultationFees.class, ConsultationExceptionHandler.class})
@TestPropertySource(properties={"supabase.url=https://example.supabase.co", "supabase.publishable-key=test"})
class ConsultationControllerTest {
    @Test void rankedDirectoryUsesOpaqueCursorWithoutChangingLegacyUuidPaging() throws Exception {
        String cursor = "opaque-server-token";
        String photo = "https://example.invalid/pharmacist.png";
        success("ranked_directory", Map.of("items", List.of(Map.of(
                "id", PHARMACIST, "name", "Test pharmacist", "specialties", List.of(),
                "rating", 0, "ratingCount", 0, "onDuty", true, "avatarUrl", photo)), "nextCursor", cursor,
                "snapshotCursor", "browse", "expiresAt", CREATED.plusSeconds(900), "serverNow", CREATED));
        db.expect(once(), requestTo(FEES)).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/consultations/pharmacists").param("ranking", "ranked-v1")
                .param("cursor", cursor).header("Authorization", "Bearer patient"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.nextCursor").value(cursor))
                .andExpect(jsonPath("$.data.items[0].avatarUrl").value(photo))
                .andExpect(jsonPath("$.data.nextAfterId").doesNotExist());
        verify(repository).call("ranked_directory",PATIENT,Map.of("limit",20,"cursor",cursor));
        mvc.perform(get("/api/v1/consultations/pharmacists").param("ranking", "ranked-v1")
                .param("afterId", PHARMACIST.toString()).header("Authorization", "Bearer patient"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/consultations").param("afterId", cursor)
                .header("Authorization", "Bearer patient")).andExpect(status().isBadRequest());
    }

    @Test void rankedSnapshotExpiryRemainsTypedAndDoesNotAffectSessions() throws Exception {
        failure("ranked_directory",410,4401,"DIRECTORY_SNAPSHOT_EXPIRED");
        mvc.perform(get("/api/v1/consultations/pharmacists").param("ranking", "ranked-v1")
                .param("cursor", "expired").header("Authorization", "Bearer patient"))
                .andExpect(status().isGone()).andExpect(jsonPath("$.code").value(4401));
        verify(repository,never()).call(eq("list"),any(),anyMap());
    }

    static final UUID PATIENT = UUID.fromString("00000000-0000-4000-8000-000000000001");
    static final UUID PHARMACIST = UUID.fromString("00000000-0000-4000-8000-000000000002");
    static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000003");
    static final Instant CREATED = Instant.parse("2026-10-11T00:00:00Z");
    static final String FEES = "https://example.supabase.co/rest/v1/rpc/consultation_fees";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean ConsultationRepository repository;
    @MockitoBean ConsultationNotificationService notifications;
    @MockitoBean ConsultationCoverageService coverage;
    @MockitoBean SupabaseClients supabase;
    MockRestServiceServer db;
    @BeforeEach void setup() {
        when(decoder.decode("patient")).thenReturn(Jwt.withTokenValue("patient").header("alg","RS256")
                .subject(PATIENT.toString()).build());
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
    }
    static String feeRow(UUID id) {
        return "{\"pharmacist_id\":\""+id+"\",\"tier\":null,\"multiplier\":null,\"fee_vnd\":60000}";
    }
    String body() { return "{\"pharmacistId\":\""+PHARMACIST+"\",\"topic\":\"Medication question\",\"requestNote\":\" note \"}"; }
    Map<String,Object> detail(String status, Instant now) {
        Map<String,Object> session = new HashMap<>();
        session.put("id",SESSION); session.put("patientId",PATIENT); session.put("pharmacistId",PHARMACIST);
        session.put("topic","Medication question"); session.put("requestNote","note"); session.put("status",status);
        session.put("createdAt",CREATED); session.put("expiresAt",CREATED.plusSeconds(900));
        return Map.of("session",session,"serverNow",now);
    }
    void success(String op, Map<String,Object> data) {
        when(repository.call(eq(op),eq(PATIENT),anyMap())).thenReturn(json.valueToTree(Map.of("code",0,"data",data)));
    }
    void failure(String op, int http, int code, String message) {
        when(repository.call(eq(op),eq(PATIENT),anyMap())).thenReturn(json.valueToTree(
                Map.of("code",code,"httpStatus",http,"message",message)));
    }
    @Test void requiresVerifiedAuthentication() throws Exception {
        mvc.perform(get("/api/v1/consultations/pharmacists")).andExpect(status().isUnauthorized());
        when(decoder.decode("bad")).thenThrow(new BadJwtException("not exposed"));
        mvc.perform(get("/api/v1/consultations").header("Authorization","Bearer bad"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(repository);
    }
    @Test void directoryKeepsOffDutyAndExplicitFields() throws Exception {
        UUID unpriced = UUID.fromString("00000000-0000-4000-8000-000000000009");
        success("directory",Map.of("items",List.of(Map.of("id",PHARMACIST,"name","Test pharmacist",
                "specialties",List.of("Medication"),"rating",4.5,"ratingCount",2,"onDuty",false,"yearsExperience",6),
                Map.of("id",unpriced,"name","No price","specialties",List.of(),"rating",0,"ratingCount",0,"onDuty",true)),
                "serverNow",CREATED));
        db.expect(once(), requestTo(FEES))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_pharmacists[0]").value(PHARMACIST.toString()))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_pharmacists[1]").value(unpriced.toString()))
                .andRespond(withSuccess("["+feeRow(PHARMACIST)+"]", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/consultations/pharmacists").header("Authorization","Bearer patient"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].onDuty").value(false))
                .andExpect(jsonPath("$.data.items[0].rating").value(4.5))
                .andExpect(jsonPath("$.data.items[0].yearsExperience").value(6))
                .andExpect(jsonPath("$.data.items[0].fee.tier").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].fee.multiplier").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].fee.feeVnd").value(60000))
                .andExpect(jsonPath("$.data.items[1].fee").value(nullValue()))
                .andExpect(jsonPath("$.data.items[0].token").doesNotExist());
        db.verify();
    }
    @Test void customerProfileIncludesAnonymousReviewsAndBindsVerifiedActor() throws Exception {
        Map<String,Object> profile = new HashMap<>();
        profile.put("id",PHARMACIST); profile.put("name","Public pharmacist");
        profile.put("specialties",List.of("Clinical")); profile.put("languages",List.of("Vietnamese"));
        profile.put("yearsExperience",6); profile.put("rating",4.5); profile.put("ratingCount",2);
        profile.put("onDuty",true); profile.put("histogram",Map.of("5",1,"4",1));
        profile.put("reviews",List.of(Map.of("rating",5,"feedback","Helpful advice","ratedAt",CREATED)));
        success("profile",profile);
        db.expect(once(), requestTo(FEES))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_pharmacists[0]").value(PHARMACIST.toString()))
                .andRespond(withSuccess("["+feeRow(PHARMACIST)+"]", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/consultations/pharmacists/"+PHARMACIST).param("offset","20")
                .header("Authorization","Bearer patient")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Public pharmacist"))
                .andExpect(jsonPath("$.data.fee.feeVnd").value(60000))
                .andExpect(jsonPath("$.data.reviews[0].feedback").value("Helpful advice"))
                .andExpect(jsonPath("$.data.reviews[0].patientId").doesNotExist())
                .andExpect(jsonPath("$.data.reviews[0].sessionId").doesNotExist());
        verify(repository).call("profile",PATIENT,Map.of("id",PHARMACIST,"offset",20));
    }
    @Test void customerProfileRejectsAnonymousAndInvalidParameters() throws Exception {
        mvc.perform(get("/api/v1/consultations/pharmacists/"+PHARMACIST)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/consultations/pharmacists/bad").header("Authorization","Bearer patient"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/consultations/pharmacists/"+PHARMACIST).param("offset","-1")
                .header("Authorization","Bearer patient")).andExpect(status().isBadRequest());
        verifyNoInteractions(repository);
    }
    @Test void directCreateIsClosedPaymentComesFirst() throws Exception {
        for (String content : List.of(body(), "{}"))
            mvc.perform(post("/api/v1/consultations").header("Authorization","Bearer patient")
                    .contentType(MediaType.APPLICATION_JSON).content(content))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(4002))
                    .andExpect(jsonPath("$.message").value("payment required"));
        verifyNoInteractions(repository,notifications);
    }
    @Test void cancelPendingOwnerAndRepeatReturnsSameTerminalState() throws Exception {
        success("cancel",detail("CANCELLED",CREATED.plusSeconds(60)));
        for (int i=0;i<2;i++) mvc.perform(post("/api/v1/consultations/"+SESSION+"/cancel")
                .header("Authorization","Bearer patient")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.session.status").value("CANCELLED"));
        verify(repository,times(2)).call("cancel",PATIENT,Map.of("id",SESSION));
    }
    @Test void foreignOwnershipIsNotFound() throws Exception {
        failure("detail",404,4005,"session not found"); failure("cancel",404,4005,"session not found");
        mvc.perform(get("/api/v1/consultations/"+SESSION).header("Authorization","Bearer patient")).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/consultations/"+SESSION+"/cancel").header("Authorization","Bearer patient")).andExpect(status().isNotFound());
        verifyNoInteractions(notifications);
    }
    @Test void ownListAllowsMultiplePendingOrActiveSessionsAndPagination() throws Exception {
        success("list",Map.of("items",List.of(detail("ACTIVE",CREATED).get("session"),detail("ACTIVE",CREATED).get("session")),
                "nextAfterId",SESSION,"serverNow",CREATED));
        mvc.perform(get("/api/v1/consultations").param("status","ACTIVE").param("limit","2")
                .header("Authorization","Bearer patient")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(2)).andExpect(jsonPath("$.data.nextAfterId").value(SESSION.toString()));
        verify(repository).call("list",PATIENT,Map.of("limit",2,"status","ACTIVE"));
    }
    @Test void expiryBoundaryUsesInjectedFakeServerTimeAndCancelRefusal() throws Exception {
        // This verifies HTTP behavior against the RPC contract, NOT actual SQL execution.
        final Clock[] time = {Clock.fixed(CREATED.plusSeconds(900).minusNanos(1),ZoneOffset.UTC)};
        when(repository.call(eq("detail"),eq(PATIENT),anyMap())).thenAnswer(inv -> json.valueToTree(Map.of("code",0,
                "data",detail(time[0].instant().isBefore(CREATED.plusSeconds(900)) ? "PENDING":"EXPIRED",time[0].instant()))));
        mvc.perform(get("/api/v1/consultations/"+SESSION).header("Authorization","Bearer patient"))
                .andExpect(jsonPath("$.data.session.status").value("PENDING"));
        time[0] = Clock.fixed(CREATED.plusSeconds(900),ZoneOffset.UTC);
        mvc.perform(get("/api/v1/consultations/"+SESSION).header("Authorization","Bearer patient"))
                .andExpect(jsonPath("$.data.session.status").value("EXPIRED"));
        failure("cancel",409,4006,"request no longer pending");
        mvc.perform(post("/api/v1/consultations/"+SESSION+"/cancel").header("Authorization","Bearer patient"))
                .andExpect(status().isConflict());
    }
    @Test void validatesPaginationStatusUuidAndPayloadBeforeRpc() throws Exception {
        for (String path : List.of("?limit=0","?limit=101","?limit=bad","?status=WAITING","?afterId=bad"))
            mvc.perform(get("/api/v1/consultations"+path).header("Authorization","Bearer patient")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/consultations/bad").header("Authorization","Bearer patient")).andExpect(status().isBadRequest());
        verifyNoInteractions(repository,notifications);
    }
    @Test void upstreamFailureIsSanitized() throws Exception {
        when(repository.call(eq("detail"),eq(PATIENT),anyMap())).thenThrow(new IllegalStateException("private upstream body"));
        mvc.perform(get("/api/v1/consultations/"+SESSION).header("Authorization","Bearer patient"))
                .andExpect(status().isBadGateway()).andExpect(jsonPath("$.message").value("consultation service unavailable"));
    }
}
