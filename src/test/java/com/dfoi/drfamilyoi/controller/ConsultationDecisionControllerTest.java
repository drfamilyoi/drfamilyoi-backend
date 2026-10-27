package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.*;
import com.dfoi.drfamilyoi.service.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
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

/** Isolated JWT/MVC/RPC contract checks only. No real database, auth, scheduling or provider. */
@WebMvcTest(ConsultationController.class)
@Import({SecurityConfig.class, ConsultationRequestService.class, ConsultationExceptionHandler.class})
@TestPropertySource(properties={"supabase.url=https://unused.invalid", "supabase.publishable-key=test"})
class ConsultationDecisionControllerTest {
    static final UUID PHARMACIST = UUID.fromString("00000000-0000-4000-8000-000000000002");
    static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000003");
    static final Instant CREATED = Instant.parse("2026-10-11T00:00:00.123456Z");
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean ConsultationRepository repository;
    @MockitoBean ConsultationEligibility eligibility;
    @MockitoBean ConsultationFees fees;
    @MockitoBean ConsultationNotificationService notifications;
    @MockitoBean ConsultationCoverageService coverage;
    @BeforeEach void setup() {
        // Deliberately wrong editable role metadata: actor is verified subject, DB decides role/status.
        when(decoder.decode("pharmacist")).thenReturn(Jwt.withTokenValue("pharmacist").header("alg","RS256")
                .subject(PHARMACIST.toString()).claim("user_metadata",Map.of("role","ADMIN")).build());
    }
    void result(String op, int http, int code, Object data) {
        when(repository.call(eq(op),eq(PHARMACIST),anyMap())).thenReturn(json.valueToTree(
                Map.of("code",code,"httpStatus",http,"message","test result","data",data)));
    }
    Map<String,Object> detail(String status, Instant now) {
        var row = new HashMap<String,Object>();
        row.put("id",SESSION); row.put("pharmacistId",PHARMACIST); row.put("status",status);
        row.put("createdAt",CREATED); row.put("acceptedAt",status.equals("ACTIVE") ? now : null);
        return Map.of("session",row,"serverNow",now);
    }
    @Test void routesRequireAuthentication() throws Exception {
        mvc.perform(get("/api/v1/consultations/pending")).andExpect(status().isUnauthorized());
        for (String op: List.of("accept","reject"))
            mvc.perform(post("/api/v1/consultations/"+SESSION+"/"+op)).andExpect(status().isUnauthorized());
        verifyNoInteractions(repository,notifications,eligibility);
    }
    @Test void inboxReturnsExplicitWaitingDataAndPreservesMicrosecondCursor() throws Exception {
        result("pending",200,0,Map.of("items",List.of(Map.of("id",SESSION,"patientName","Test patient",
                "topic","Test topic","requestNote","Test note","createdAt",CREATED,"expiresAt",CREATED.plusSeconds(900),
                "waitingSeconds",60)),"nextCursor",Map.of("createdAt",CREATED,"id",SESSION),"serverNow",CREATED.plusSeconds(60)));
        mvc.perform(get("/api/v1/consultations/pending").param("limit","1")
                .param("afterCreatedAt",CREATED.toString()).param("afterId",SESSION.toString())
                .header("Authorization","Bearer pharmacist"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].waitingSeconds").value(60))
                .andExpect(jsonPath("$.data.nextCursor.createdAt").value(CREATED.toString()))
                .andExpect(jsonPath("$.data.items[0].requestNote").value("Test note"))
                .andExpect(jsonPath("$.data.items[0].fcmToken").doesNotExist());
        verify(repository).call("pending",PHARMACIST,Map.of("limit",1,"afterCreatedAt",CREATED.toString(),"afterId",SESSION));
        verifyNoInteractions(eligibility,notifications);
    }
    @Test void rejectsMalformedOrPartialCursorsBeforePersistence() throws Exception {
        for (String query: List.of("?afterId="+SESSION,"?afterCreatedAt="+CREATED,
                "?afterId="+SESSION+"&afterCreatedAt=bad","?afterId="+SESSION+"&afterCreatedAt=2026-10-11T00:00:00.123456789Z",
                "?limit=0","?limit=101","?limit=bad","?afterId=bad&afterCreatedAt="+CREATED))
            mvc.perform(get("/api/v1/consultations/pending"+query).header("Authorization","Bearer pharmacist"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(4001));
        for (String op: List.of("accept","reject"))
            mvc.perform(post("/api/v1/consultations/bad/"+op).header("Authorization","Bearer pharmacist"))
                    .andExpect(status().isBadRequest());
        verifyNoInteractions(repository,notifications,eligibility);
    }
    @Test void acceptAndRejectUseSubjectThenAttemptNotificationAfterCommit() throws Exception {
        for (String op: List.of("accept","reject")) {
            result(op,200,0,detail(op.equals("accept") ? "ACTIVE":"REJECTED",CREATED.plusSeconds(60)));
            mvc.perform(post("/api/v1/consultations/"+SESSION+"/"+op).header("Authorization","Bearer pharmacist"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.session.status").value(op.equals("accept") ? "ACTIVE":"REJECTED"));
        }
        var ordered=inOrder(repository,notifications);
        ordered.verify(repository).call("accept",PHARMACIST,Map.of("id",SESSION));
        ordered.verify(notifications).trySession(SESSION);
        ordered.verify(repository).call("reject",PHARMACIST,Map.of("id",SESSION));
        ordered.verify(notifications).trySession(SESSION);
        verifyNoInteractions(eligibility);
    }
    @Test void suspendedOrUnapprovedAccountIsForbiddenForEveryNewOperation() throws Exception {
        for (String op: List.of("pending","accept","reject")) {
            result(op,403,4009,Map.of());
            var req=op.equals("pending") ? get("/api/v1/consultations/pending") : post("/api/v1/consultations/"+SESSION+"/"+op);
            mvc.perform(req.header("Authorization","Bearer pharmacist")).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(4009)).andExpect(jsonPath("$.data").doesNotExist());
        }
        verifyNoInteractions(notifications);
    }
    @Test void unavailableRequestAndOffDutyAreDistinctConflictsWithNoPush() throws Exception {
        for (int code: List.of(4010,4011)) {
            result("accept",409,code,Map.of());
            mvc.perform(post("/api/v1/consultations/"+SESSION+"/accept").header("Authorization","Bearer pharmacist"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(code));
        }
        result("reject",409,4010,Map.of());
        mvc.perform(post("/api/v1/consultations/"+SESSION+"/reject").header("Authorization","Bearer pharmacist"))
                .andExpect(status().isConflict());
        verifyNoInteractions(notifications);
    }
    @Test void acceptsBeforeBoundaryButMapsExactAndAfterBoundaryToConflict() throws Exception {
        // Fake RPC clock verifies HTTP contract; it does NOT establish SQL locking/expiry correctness.
        final Clock[] clock={Clock.fixed(CREATED.plusSeconds(900).minusNanos(1000),ZoneOffset.UTC)};
        when(repository.call(eq("accept"),eq(PHARMACIST),anyMap())).thenAnswer(inv -> {
            Instant now=clock[0].instant();
            return json.valueToTree(now.isBefore(CREATED.plusSeconds(900))
                    ? Map.of("code",0,"httpStatus",200,"data",detail("ACTIVE",now))
                    : Map.of("code",4010,"httpStatus",409,"message","request no longer available"));
        });
        mvc.perform(post("/api/v1/consultations/"+SESSION+"/accept").header("Authorization","Bearer pharmacist"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.session.acceptedAt").value(clock[0].instant().toString()));
        for (Instant now: List.of(CREATED.plusSeconds(900),CREATED.plusSeconds(900).plusNanos(1000))) {
            clock[0]=Clock.fixed(now,ZoneOffset.UTC);
            mvc.perform(post("/api/v1/consultations/"+SESSION+"/accept").header("Authorization","Bearer pharmacist"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(4010));
        }
        verify(notifications,times(1)).trySession(SESSION);
    }
    @Test void persistenceFailuresAreSanitized() throws Exception {
        when(repository.call(eq("accept"),eq(PHARMACIST),anyMap())).thenThrow(new IllegalStateException("private upstream detail"));
        mvc.perform(post("/api/v1/consultations/"+SESSION+"/accept").header("Authorization","Bearer pharmacist"))
                .andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value(4008))
                .andExpect(jsonPath("$.message").value("consultation service unavailable"));
        verifyNoInteractions(notifications);
    }
}
