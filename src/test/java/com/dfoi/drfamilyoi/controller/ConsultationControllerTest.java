package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.*;
import com.dfoi.drfamilyoi.service.ConsultationNotificationService;
import com.dfoi.drfamilyoi.service.ConsultationRequestService;
import com.dfoi.drfamilyoi.service.ConsultationCoverageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** MVC slice only. JWT decoder, RPC and notifications replaced; no Supabase/provider connection. */
@WebMvcTest(ConsultationController.class)
@Import({SecurityConfig.class, ConsultationRequestService.class, ConsultationExceptionHandler.class})
@TestPropertySource(properties={"supabase.url=https://unused.invalid", "supabase.publishable-key=test"})
class ConsultationControllerTest {
    static final UUID PATIENT = UUID.fromString("00000000-0000-4000-8000-000000000001");
    static final UUID PHARMACIST = UUID.fromString("00000000-0000-4000-8000-000000000002");
    static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000003");
    static final Instant CREATED = Instant.parse("2026-10-11T00:00:00Z");
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean ConsultationRepository repository;
    @MockitoBean ConsultationEligibility eligibility;
    @MockitoBean ConsultationNotificationService notifications;
    @MockitoBean ConsultationCoverageService coverage;
    @BeforeEach void setup() {
        when(decoder.decode("patient")).thenReturn(Jwt.withTokenValue("patient").header("alg","RS256")
                .subject(PATIENT.toString()).build());
        when(eligibility.check(PATIENT)).thenReturn(ConsultationEligibility.Decision.ALLOWED);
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
        success("directory",Map.of("items",List.of(Map.of("id",PHARMACIST,"name","Test pharmacist",
                "specialties",List.of("Medication"),"rating",4.5,"ratingCount",2,"onDuty",false,"yearsExperience",6)),"serverNow",CREATED));
        mvc.perform(get("/api/v1/consultations/pharmacists").header("Authorization","Bearer patient"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].onDuty").value(false))
                .andExpect(jsonPath("$.data.items[0].rating").value(4.5))
                .andExpect(jsonPath("$.data.items[0].yearsExperience").value(6))
                .andExpect(jsonPath("$.data.items[0].token").doesNotExist());
    }
    @Test void customerProfileIncludesAnonymousReviewsAndBindsVerifiedActor() throws Exception {
        Map<String,Object> profile = new HashMap<>();
        profile.put("id",PHARMACIST); profile.put("name","Public pharmacist");
        profile.put("specialties",List.of("Clinical")); profile.put("languages",List.of("Vietnamese"));
        profile.put("yearsExperience",6); profile.put("rating",4.5); profile.put("ratingCount",2);
        profile.put("onDuty",true); profile.put("histogram",Map.of("5",1,"4",1));
        profile.put("reviews",List.of(Map.of("rating",5,"feedback","Helpful advice","ratedAt",CREATED)));
        success("profile",profile);
        mvc.perform(get("/api/v1/consultations/pharmacists/"+PHARMACIST).param("offset","20")
                .header("Authorization","Bearer patient")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Public pharmacist"))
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
    @Test void createDerivesActorAndSavesBeforeNotification() throws Exception {
        success("create",detail("PENDING",CREATED));
        mvc.perform(post("/api/v1/consultations").header("Authorization","Bearer patient")
                .contentType(MediaType.APPLICATION_JSON).content(body()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.session.patientId").value(PATIENT.toString()));
        var ordered = inOrder(eligibility,repository,notifications);
        ordered.verify(eligibility).check(PATIENT);
        ordered.verify(repository).call("create",PATIENT,Map.of("pharmacistId",PHARMACIST,"topic","Medication question","requestNote","note"));
        ordered.verify(notifications).trySession(SESSION);
    }
    @Test void noGoldIsForbidden() throws Exception {
        when(eligibility.check(PATIENT)).thenReturn(ConsultationEligibility.Decision.DENIED);
        mvc.perform(post("/api/v1/consultations").header("Authorization","Bearer patient")
                .contentType(MediaType.APPLICATION_JSON).content(body()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(4002));
        verifyNoInteractions(repository,notifications);
    }
    @Test void unavailableEligibilityFailsClosed() throws Exception {
        when(eligibility.check(PATIENT)).thenThrow(new IllegalStateException("provider detail"));
        mvc.perform(post("/api/v1/consultations").header("Authorization","Bearer patient")
                .contentType(MediaType.APPLICATION_JSON).content(body()))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value(4003));
        verifyNoInteractions(repository,notifications);
    }
    @Test void staleDutyOrSuspensionIsConflictWithNoPush() throws Exception {
        failure("create",409,4004,"CONS_009");
        mvc.perform(post("/api/v1/consultations").header("Authorization","Bearer patient")
                .contentType(MediaType.APPLICATION_JSON).content(body()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("CONS_009"));
        verifyNoInteractions(notifications);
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
        mvc.perform(post("/api/v1/consultations").header("Authorization","Bearer patient")
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(4001));
        verifyNoInteractions(repository,eligibility,notifications);
    }
    @Test void upstreamFailureIsSanitized() throws Exception {
        when(repository.call(eq("detail"),eq(PATIENT),anyMap())).thenThrow(new IllegalStateException("private upstream body"));
        mvc.perform(get("/api/v1/consultations/"+SESSION).header("Authorization","Bearer patient"))
                .andExpect(status().isBadGateway()).andExpect(jsonPath("$.message").value("consultation service unavailable"));
    }
}
