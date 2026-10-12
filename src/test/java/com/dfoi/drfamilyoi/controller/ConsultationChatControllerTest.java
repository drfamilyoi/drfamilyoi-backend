package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationRepository;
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
import java.util.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Mock JWT/RPC only: no app startup, Supabase queries or real provider. */
@WebMvcTest(ConsultationChatController.class)
@Import({SecurityConfig.class,ConsultationChatService.class,ConsultationExceptionHandler.class})
@TestPropertySource(properties={"supabase.url=https://unused.invalid","supabase.publishable-key=test"})
class ConsultationChatControllerTest {
    static final UUID ACTOR=UUID.fromString("00000000-0000-4000-8000-000000000001");
    static final UUID SESSION=UUID.fromString("00000000-0000-4000-8000-000000000002");
    static final UUID MESSAGE=UUID.fromString("00000000-0000-4000-8000-000000000003");
    static final String URL="/api/v1/consultations/"+SESSION+"/messages";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean ConsultationRepository repository;
    @MockitoBean ConsultationChatNotificationService notifications;
    @BeforeEach void setup() {
        when(decoder.decode("actor")).thenReturn(Jwt.withTokenValue("actor").header("alg","RS256")
                .subject(ACTOR.toString()).claim("user_metadata",Map.of("role","ADMIN")).build());
    }
    Map<String,Object> message(String sequence) {
        return Map.of("id",MESSAGE,"sessionId",SESSION,"senderId",ACTOR,"messageType","TEXT",
                "content","  Synthetic text  ","sequence",sequence,"createdAt","2026-10-11T00:00:00.123456Z");
    }
    Map<String,Object> session(String status) { return Map.of("id",SESSION,"status",status); }
    void result(String op,Object data) {
        when(repository.call(eq(op),eq(ACTOR),anyMap())).thenReturn(json.valueToTree(Map.of("code",0,"data",data)));
    }
    String body() { return json.writeValueAsString(Map.of("id",MESSAGE,"content","  Synthetic text  ","senderId",UUID.randomUUID())); }
    @Test void authRequiredForBothRoutes() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mvc.perform(post(URL).contentType("application/json").content(body())).andExpect(status().isUnauthorized());
        verifyNoInteractions(repository,notifications);
    }
    @Test void jwtSubjectAndExactContentAreForwardedAndPushFollowsSave() throws Exception {
        result("send_message",Map.of("message",message("1"),"duplicate",false,"session",session("ACTIVE"),"serverNow","2026-10-11T00:00:01Z"));
        mvc.perform(post(URL).header("Authorization","Bearer actor").contentType("application/json").content(body()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.message.senderId").value(ACTOR.toString()))
                .andExpect(jsonPath("$.data.message.sequence").value("1"));
        var order=inOrder(repository,notifications);
        order.verify(repository).call("send_message",ACTOR,Map.of("id",SESSION,"messageId",MESSAGE,"content","  Synthetic text  "));
        order.verify(notifications).tryMessage(ACTOR,SESSION,MESSAGE);
    }
    @Test void duplicateAfterCompletionReturnsCurrentStateAndSavedMessage() throws Exception {
        result("send_message",Map.of("message",message("1"),"duplicate",true,"session",session("COMPLETED"),"serverNow","2026-10-11T00:00:01Z"));
        mvc.perform(post(URL).header("Authorization","Bearer actor").contentType("application/json").content(body()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.duplicate").value(true))
                .andExpect(jsonPath("$.data.session.status").value("COMPLETED"));
    }
    @Test void unrelatedOrMissingSessionIs403OnGetAndPost() throws Exception {
        for(String op:List.of("send_message","message_history"))
            when(repository.call(eq(op),eq(ACTOR),anyMap())).thenReturn(json.valueToTree(Map.of("code",4012,"httpStatus",403,"message","chat access denied")));
        mvc.perform(get(URL).header("Authorization","Bearer actor")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(4012));
        mvc.perform(post(URL).header("Authorization","Bearer actor").contentType("application/json").content(body()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(notifications);
    }
    @Test void inactiveAndConflictingUuidAreDistinct409WithoutPush() throws Exception {
        for(int code:List.of(4013,4014)) {
            when(repository.call(eq("send_message"),eq(ACTOR),anyMap())).thenReturn(json.valueToTree(Map.of("code",code,"httpStatus",409,"message","chat conflict")));
            mvc.perform(post(URL).header("Authorization","Bearer actor").contentType("application/json").content(body()))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(code));
        }
        verifyNoInteractions(notifications);
    }
    @Test void tiesAreReturnedInSequenceOrderWithPrecisionSafeIncrementalCursor() throws Exception {
        result("message_history",Map.of("items",List.of(message("9007199254740992"),message("9007199254740993")),
                "nextAfter","9007199254740993","hasMore",false,"highWater","9007199254740993",
                "session",session("COMPLETED"),"serverNow","2026-10-11T00:00:01Z"));
        mvc.perform(get(URL).header("Authorization","Bearer actor").param("after","9007199254740991").param("limit","2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].sequence").value("9007199254740992"))
                .andExpect(jsonPath("$.data.items[1].sequence").value("9007199254740993"))
                .andExpect(jsonPath("$.data.nextAfter").value("9007199254740993"))
                .andExpect(jsonPath("$.data.session.status").value("COMPLETED"));
        verify(repository).call("message_history",ACTOR,Map.of("id",SESSION,"after","9007199254740991","limit",2));
        verifyNoInteractions(notifications);
    }
    @Test void invalidCursorsAndLimitsNeverReachStore() throws Exception {
        for(String after:List.of("-1","01","2026-10-11T00:00:00Z","9223372036854775808",""))
            mvc.perform(get(URL).header("Authorization","Bearer actor").param("after",after)).andExpect(status().isBadRequest());
        for(String limit:List.of("0","101","invalid"))
            mvc.perform(get(URL).header("Authorization","Bearer actor").param("limit",limit)).andExpect(status().isBadRequest());
        verifyNoInteractions(repository,notifications);
    }
    @Test void rejectsMediaBlankOversizeAndInvalidUuid() throws Exception {
        for(Object invalid:List.of(Map.of("id",MESSAGE,"content"," "),Map.of("id",MESSAGE,"content","a".repeat(4001)),
                Map.of("id",MESSAGE,"content","test","messageType","IMAGE"),Map.of("id","bad","content","test"),
                Map.of("id",MESSAGE,"content","a\0b")))
            mvc.perform(post(URL).header("Authorization","Bearer actor").contentType("application/json").content(json.writeValueAsString(invalid)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(4001));
        verifyNoInteractions(repository,notifications);
    }
    @Test void providerFailureAfterSaveCannotTurnSavedMessageIntoError() throws Exception {
        result("send_message",Map.of("message",message("1"),"duplicate",false,"session",session("ACTIVE"),"serverNow","2026-10-11T00:00:01Z"));
        doThrow(new IllegalStateException("private provider body")).when(notifications).tryMessage(any(),any(),any());
        mvc.perform(post(URL).header("Authorization","Bearer actor").contentType("application/json").content(body())).andExpect(status().isOk());
    }
    @Test void persistenceFailureIsSanitizedAndNeverPushes() throws Exception {
        when(repository.call(anyString(),any(),anyMap())).thenThrow(new IllegalStateException("secret upstream body"));
        mvc.perform(post(URL).header("Authorization","Bearer actor").contentType("application/json").content(body()))
                .andExpect(status().isBadGateway()).andExpect(jsonPath("$.message").value("consultation service unavailable"));
        verifyNoInteractions(notifications);
    }
}
