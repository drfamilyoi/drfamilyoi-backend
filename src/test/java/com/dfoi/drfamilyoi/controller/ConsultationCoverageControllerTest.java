package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.*;
import com.dfoi.drfamilyoi.consultation.ConsultationCoverageReader.*;
import com.dfoi.drfamilyoi.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.node.BooleanNode;
import java.time.Instant;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.hamcrest.Matchers.*;

@WebMvcTest(ConsultationController.class)
@Import({SecurityConfig.class,ConsultationCoverageService.class,ConsultationExceptionHandler.class})
@TestPropertySource(properties={"supabase.url=https://unused.invalid","supabase.publishable-key=test"})
class ConsultationCoverageControllerTest {
    static final UUID ACTOR = new UUID(0,1), HOST = new UUID(0,2);
    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean ConsultationRequestService requests;
    @MockitoBean ConsultationCoverageReader reader;
    @MockitoBean ConsultationRpc rpc;
    final List<ConsultationCoverageReader.Package> packages = List.of(
            new ConsultationCoverageReader.Package("FREE",1,false),new ConsultationCoverageReader.Package("GOLD",3,true));
    @BeforeEach void setup() {
        when(decoder.decode("patient")).thenReturn(Jwt.withTokenValue("patient").header("alg","RS256").subject(ACTOR.toString()).build());
    }
    @Test void authenticationRequiredAndBadTokenRejected() throws Exception {
        mvc.perform(get("/api/v1/consultations/eligibility")).andExpect(status().isUnauthorized());
        when(decoder.decode("bad")).thenThrow(new BadJwtException("private detail"));
        mvc.perform(get("/api/v1/consultations/eligibility").header("Authorization","Bearer bad")).andExpect(status().isUnauthorized());
        verifyNoInteractions(reader,rpc,requests);
    }
    @Test void uncoveredHasAllFourKeysWithExplicitNulls() throws Exception {
        when(rpc.call(anyString(),anyMap())).thenReturn(BooleanNode.FALSE);
        when(reader.read(eq(ACTOR),any())).thenReturn(new Snapshot(packages,List.of(),List.of()));
        mvc.perform(get("/api/v1/consultations/eligibility").header("Authorization","Bearer patient"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.message").value("OK"))
                .andExpect(jsonPath("$.timestamp").isString()).andExpect(jsonPath("$.data",aMapWithSize(4)))
                .andExpect(jsonPath("$.data.covered").value(false)).andExpect(jsonPath("$.data.source").value(nullValue()))
                .andExpect(jsonPath("$.data.package").value(nullValue())).andExpect(jsonPath("$.data.endsAt").value(nullValue()));
        verifyNoInteractions(requests); // Static route never falls through to /{id}.
    }
    @Test void injectedTargetCannotChangeActorAndFamilyIdsNeverEscape() throws Exception {
        when(rpc.call(anyString(),anyMap())).thenReturn(BooleanNode.TRUE);
        when(reader.read(eq(ACTOR),any())).thenReturn(new Snapshot(packages,List.of(HOST),List.of(
                new Period(new UUID(0,9),HOST,"GOLD",Instant.parse("2020-01-01T00:00:00Z"),Instant.parse("2099-01-01T00:00:00Z")))));
        mvc.perform(get("/api/v1/consultations/eligibility").param("patientId",HOST.toString()).param("userId",HOST.toString())
                .header("Authorization","Bearer patient"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data",aMapWithSize(4)))
                .andExpect(jsonPath("$.data.covered").value(true)).andExpect(jsonPath("$.data.source").value("FAMILY"))
                .andExpect(jsonPath("$.data.package").value("GOLD")).andExpect(jsonPath("$.data.endsAt").value("2099-01-01T00:00:00Z"))
                .andExpect(content().string(not(containsString(HOST.toString()))));
        verify(reader,times(2)).read(eq(ACTOR),any());
        verify(rpc,times(2)).call("consultation_covered",ConsultationRpc.args("p_user",ACTOR.toString()));
        verifyNoInteractions(requests);
    }
    @Test void unavailableHasSafeEnvelopeAndNullData() throws Exception {
        when(rpc.call(anyString(),anyMap())).thenThrow(new IllegalStateException("secret database detail"));
        mvc.perform(get("/api/v1/consultations/eligibility").header("Authorization","Bearer patient"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value(4003))
                .andExpect(jsonPath("$.data").value(nullValue())).andExpect(jsonPath("$.message").value("eligibility unavailable"))
                .andExpect(jsonPath("$.timestamp").isString()).andExpect(content().string(not(containsString("secret"))));
    }
    @Test void malformedVerifiedSubjectUsesConsultationValidation() throws Exception {
        when(decoder.decode("patient")).thenReturn(Jwt.withTokenValue("patient").header("alg","RS256").subject("bad-id").build());
        mvc.perform(get("/api/v1/consultations/eligibility").header("Authorization","Bearer patient"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(4001));
        verifyNoInteractions(reader,rpc,requests);
    }
}
