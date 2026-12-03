package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.ai.AiProperties;
import com.dfoi.drfamilyoi.ai.AiQuota;
import com.dfoi.drfamilyoi.service.AiService;
import com.dfoi.drfamilyoi.ai.GeminiClient;
import com.dfoi.drfamilyoi.ai.InteractionTable;
import com.dfoi.drfamilyoi.ai.SpendCap;
import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Everything /ai/chat refuses before it costs money or touches Supabase, and how it fails once it does. */
@WebMvcTest(AiController.class)
@Import({SecurityConfig.class, AiService.class, SpendCap.class})
@EnableConfigurationProperties(AiProperties.class)
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "ai.gemini-api-key=test-key",
})
class AiControllerTest {

    static final String USER = "0b7d2c1e-3f4a-4b5c-8d6e-7f8a9b0c1d2e";
    static final String OK_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    AiQuota quota;
    @MockitoBean
    com.dfoi.drfamilyoi.ai.AiFlags flags;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    GeminiClient gemini;
    @MockitoBean
    InteractionTable interactions;
    @Autowired
    AiService ai;

    /** The monograph-name cache lives in the shared context; a test that fills it must not leak it. */
    @BeforeEach
    void forgetMonographNames() {
        ReflectionTestUtils.setField(ai, "knownNames", null);
    }

    static final AiQuota.Reservation ALLOWED =
            new AiQuota.Reservation(true, "u-1", "OWN", "DAY", 15, 14, "2026-11-10T00:00:00+07:00", "FAMILY", "GOLD");

    /** Every message has quota unless a test says otherwise (DFOI-318). */
    @BeforeEach
    void quotaLeft() {
        when(quota.reserve(anyString())).thenReturn(ALLOWED);
    }

    @Test
    void usedUpQuotaIs429WithTheResetTimeAndPlanAndNeverReachesGemini() throws Exception {
        when(quota.reserve(anyString())).thenReturn(new AiQuota.Reservation(false, null, "FREE", "WEEK", 5, 0,
                "2026-11-16T14:32:00+07:00", "FREE", "FAMILY"));
        mvc.perform(post("/ai/chat").header("Authorization", signedIn("quota-" + System.nanoTime()))
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().json("{\"error\":\"ai quota exhausted\",\"code\":\"AI_QUOTA_EXHAUSTED\","
                        + "\"pool\":\"FREE\",\"period\":\"WEEK\",\"limit\":5,\"resetsAt\":\"2026-11-16T14:32:00+07:00\","
                        + "\"plan\":\"FREE\",\"upgradeTo\":\"FAMILY\"}", true));
        verifyNoInteractions(gemini, supabase);
    }

    @Test
    void aFailedAnswerGivesTheMessageBack() throws Exception {
        MockRestServiceServer server = postgrest();
        readsBeforeTheLoop(server, "[]");   // Gemini is a bare mock: the loop fails → 502
        mvc.perform(post("/ai/chat").header("Authorization", signedIn("back-" + System.nanoTime()))
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isBadGateway());
        verify(quota).giveBack("u-1");
    }

    @Test
    void theRetryHeaderSendsGeminiOverTheFallbackRoute() throws Exception {
        GeminiClient other = org.mockito.Mockito.mock(GeminiClient.class);
        when(gemini.fallback()).thenReturn(other);
        MockRestServiceServer server = postgrest();
        readsBeforeTheLoop(server, "[]");   // the fallback is a bare mock too: 502, but via `other`
        mvc.perform(post("/ai/chat").header("Authorization", signedIn("route-" + System.nanoTime()))
                        .header("X-AI-Route", "fallback")
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isBadGateway());
        verify(other).generate(any(), any(), any(), any());
        verify(gemini, never()).generate(any(), any(), any(), any());
    }

    @Test
    void quotaServiceDownIsA502AndNoGeminiCall() throws Exception {
        when(quota.reserve(anyString())).thenThrow(new IllegalStateException("PGRST202 ai_quota_reserve not found"));
        mvc.perform(post("/ai/chat").header("Authorization", signedIn("down-" + System.nanoTime()))
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isBadGateway())
                .andExpect(content().json("{\"error\":\"assistant unavailable\"}", true));
        verifyNoInteractions(gemini);
        verify(quota, never()).giveBack(any());
    }

    private String signedIn(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(
                Jwt.withTokenValue("t").header("alg", "ES256").subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    /**
     * The real SupabaseClients (status handler and all) over a scripted PostgREST.
     * Gemini stays a bare mock: a request that reaches the loop fails there, as a 502.
     */
    private MockRestServiceServer postgrest() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", null),
                builder, JsonMapper.builder().build());
        when(supabase.asUser(any())).thenAnswer(inv -> real.asUser(inv.getArgument(0)));
        return server;
    }

    private void readsBeforeTheLoop(MockRestServiceServer server, String monographNames) {
        readsBeforeTheLoop(server, "[]", monographNames);
    }

    private void readsBeforeTheLoop(MockRestServiceServer server, String profiles, String monographNames) {
        server.expect(once(), requestTo(startsWith("https://example.supabase.co/rest/v1/health_profiles")))
                .andRespond(withSuccess(profiles, MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith("https://example.supabase.co/rest/v1/medication_plans")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo("https://example.supabase.co/rest/v1/rpc/monograph_names"))
                .andRespond(withSuccess(monographNames, MediaType.APPLICATION_JSON));
    }

    @Test
    void aFailedProfileReadIsTheGeneric502NotPostgrestsText() throws Exception {
        MockRestServiceServer server = postgrest();
        server.expect(once(), requestTo(startsWith("https://example.supabase.co/rest/v1/health_profiles")))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"42703\",\"message\":\"column health_profiles.secret does not exist\"}"));
        mvc.perform(post("/ai/chat").header("Authorization", signedIn("pg-" + System.nanoTime()))
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isBadGateway())
                .andExpect(content().json("{\"error\":\"assistant unavailable\"}", true));
        server.verify();
        verifyNoInteractions(gemini);
    }

    @Test
    void anEmptyMonographListIsNotCached() throws Exception {
        MockRestServiceServer server = postgrest();
        readsBeforeTheLoop(server, "[]");
        readsBeforeTheLoop(server, "[]");
        String auth = signedIn("names-" + System.nanoTime());
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/ai/chat").header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                    .andExpect(status().isBadGateway());
        }
        server.verify();   // monograph_names asked twice
    }

    static final String PENICILLIN_ALLERGY = "[{\"medical_data\": {\"allergies\": [\"Penicillin\"]}}]";
    static final String KNOWN = "[\"Amoxicilin\", \"Ibuprofen\"]";
    static final String PARACETAMOL = """
            [{"query": "Paracetamol", "match": "ingredient", "product": null, "monographs": [
              {"id": "m-para", "active_ingredient_name": "Paracetamol", "pharmacological_class": "Giảm đau, hạ sốt",
               "contraindications": "Suy gan nặng.", "interactions": "Rượu làm tăng độc tính trên gan."}]}]
            """;
    static final String AMOXICILIN = """
            [{"query": "Amoxicilin", "match": "ingredient", "product": null, "monographs": [
              {"id": "m-amox", "active_ingredient_name": "Amoxicilin",
               "pharmacological_class": "Kháng sinh nhóm beta-lactam, aminopenicilin",
               "contraindications": "Người có tiền sử dị ứng với bất kỳ loại penicilin nào.",
               "interactions": "Dùng cùng warfarin có thể làm tăng INR."}]}]
            """;

    /** Gemini looks {@code looksUp} up, then answers {@code text} with risk NONE. */
    private void geminiSays(String looksUp, String text) {
        JsonMapper json = JsonMapper.builder().build();
        JsonNode find = json.readTree("""
                {"role": "model", "parts": [{"functionCall": {"name": "find_drugs", "args": {"names": ["%s"]}}}]}
                """.formatted(looksUp));
        JsonNode answer = json.readTree("""
                {"role": "model", "parts": [{"functionCall": {"name": "answer", "args": {"text": "%s", "risk": "NONE"}}}]}
                """.formatted(text));
        when(gemini.generate(any(), any(), any(), any())).thenReturn(find, answer);
    }

    private void findDrugs(MockRestServiceServer server, String names, String result) {
        server.expect(once(), requestTo("https://example.supabase.co/rest/v1/rpc/find_drugs"))
                .andExpect(MockRestRequestMatchers.content().json("{\"names\": " + names + "}", true))
                .andRespond(withSuccess(result, MediaType.APPLICATION_JSON));
    }

    @Test
    void aDrugTheAnswerNamesButTheModelNeverLookedUpIsLookedUpByCode() throws Exception {
        MockRestServiceServer server = postgrest();
        readsBeforeTheLoop(server, PENICILLIN_ALLERGY, KNOWN);
        findDrugs(server, "[\"Paracetamol\"]", PARACETAMOL);
        findDrugs(server, "[\"Amoxicilin\"]", AMOXICILIN);
        geminiSays("Paracetamol", "Paracetamol hạ sốt; Amoxicilin là kháng sinh.");

        mvc.perform(post("/ai/chat").header("Authorization", signedIn("recheck-" + System.nanoTime()))
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk").value("HIGH"))
                .andExpect(jsonPath("$.reply").value(containsString(
                        "⚠ Hồ sơ của bạn ghi dị ứng Penicillin; chuyên luận Amoxicilin")))
                .andExpect(jsonPath("$.reply").value(containsString("Thông tin về Amoxicilin chưa được đối chiếu")))
                .andExpect(jsonPath("$.actions").value(hasItem("ASK_PHARMACIST")))
                // Found by code, not seen by the model: still unverified, never a source.
                .andExpect(jsonPath("$.unverified").value(hasItem("Amoxicilin")))
                .andExpect(jsonPath("$.citations[*].id").value(not(hasItem("m-amox"))))
                .andExpect(jsonPath("$.trace").value(hasItem("find_drugs (kiểm lại) [\"Amoxicilin\"] → Amoxicilin")));
        server.verify();
    }

    static final String KNOWN_WITH_PENICILIN = "[\"Amoxicilin\", \"Penicilin\"]";

    @Test
    void namingTheUsersOwnAllergenDoesNotTriggerARecheckOrGoUnverified() throws Exception {
        // Live bug: user allergic to Penicillin asks about Amoxicilin, the model
        // correctly answers "Amoxicilin thuộc nhóm Penicillin" — naming the user's
        // own allergen must not be treated as an unverified drug claim, and must
        // not trigger a second find_drugs lookup for "Penicilin".
        MockRestServiceServer server = postgrest();
        readsBeforeTheLoop(server, PENICILLIN_ALLERGY, KNOWN_WITH_PENICILIN);
        findDrugs(server, "[\"Amoxicilin\"]", AMOXICILIN);
        geminiSays("Amoxicilin", "Amoxicilin thuộc nhóm Penicillin.");

        mvc.perform(post("/ai/chat").header("Authorization", signedIn("allergen-name-" + System.nanoTime()))
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk").value("HIGH"))
                .andExpect(jsonPath("$.reply").value(containsString("dị ứng Penicillin")))
                .andExpect(jsonPath("$.reply").value(not(containsString("Thông tin về Penicilin chưa được đối chiếu"))))
                .andExpect(jsonPath("$.unverified").value(not(hasItem("Penicilin"))));
        server.verify();   // no "find_drugs (kiểm lại)" call for "Penicilin"
    }

    @Test
    void noExtraLookupWhenTheAnswerNamesOnlyWhatWasLookedUp() throws Exception {
        MockRestServiceServer server = postgrest();
        readsBeforeTheLoop(server, PENICILLIN_ALLERGY, KNOWN);
        findDrugs(server, "[\"Paracetamol\"]", PARACETAMOL);
        geminiSays("Paracetamol", "Paracetamol là thuốc hạ sốt.");

        mvc.perform(post("/ai/chat").header("Authorization", signedIn("norecheck-" + System.nanoTime()))
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk").value("NONE"));
        server.verify();   // one find_drugs, nothing after it
    }

    @Test
    void aFailedRecheckIsTheGeneric502() throws Exception {
        MockRestServiceServer server = postgrest();
        readsBeforeTheLoop(server, PENICILLIN_ALLERGY, KNOWN);
        findDrugs(server, "[\"Paracetamol\"]", PARACETAMOL);
        server.expect(once(), requestTo("https://example.supabase.co/rest/v1/rpc/find_drugs"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"XX000\",\"message\":\"find_drugs internals\"}"));
        geminiSays("Paracetamol", "Paracetamol hạ sốt; Amoxicilin là kháng sinh.");

        mvc.perform(post("/ai/chat").header("Authorization", signedIn("recheck502-" + System.nanoTime()))
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isBadGateway())
                .andExpect(content().json("{\"error\":\"assistant unavailable\"}", true));
        server.verify();
    }

    @Test
    void needsAToken() throws Exception {
        mvc.perform(post("/ai/chat").contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(supabase, gemini);
    }

    @Test
    void refusesJunkBeforeSpendingAnything() throws Exception {
        mvc.perform(post("/ai/chat").header("Authorization", signedIn(USER))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"messages\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"messages must not be empty\"}"));
        verifyNoInteractions(supabase, gemini);
    }

    @Test
    void capsAt30PerUserPerHour() throws Exception {
        String auth = signedIn("caps-" + System.nanoTime());
        // The mocked SupabaseClients returns null RestClients, so a request that
        // passes the cap blows up inside the service as a 502 — which is fine
        // here: the point is the 31st call must be a 429 and never get that far.
        for (int i = 0; i < 30; i++) {
            mvc.perform(post("/ai/chat").header("Authorization", auth)
                    .contentType(MediaType.APPLICATION_JSON).content(OK_BODY));
        }
        mvc.perform(post("/ai/chat").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().json("{\"error\":\"too many requests\"}"));
        verifyNoInteractions(gemini);
    }

    @Test
    void aScheduleDraftForARealPlanReachesTheClientInS19sKeys() throws Exception {
        MockRestServiceServer server = postgrest();
        server.expect(once(), requestTo(startsWith("https://example.supabase.co/rest/v1/health_profiles")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith("https://example.supabase.co/rest/v1/medication_plans")))
                .andRespond(withSuccess("""
                        [{"id": "p-1", "custom_medicine_name": "Paracetamol", "dosage": "1 viên (Viên nén)",
                          "instructions": "Bữa ăn: Sau ăn", "commercial_drugs": null,
                          "medication_schedules": [{"reminder_time": "08:00:00"}]}]
                        """, MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo("https://example.supabase.co/rest/v1/rpc/monograph_names"))
                .andRespond(withSuccess(KNOWN, MediaType.APPLICATION_JSON));
        findDrugs(server, "[\"Paracetamol\"]", PARACETAMOL);
        JsonMapper json = JsonMapper.builder().build();
        when(gemini.generate(any(), any(), any(), any())).thenReturn(
                json.readTree("""
                        {"role": "model", "parts": [{"functionCall": {"name": "find_drugs", "args": {"names": ["Paracetamol"]}}}]}
                        """),
                json.readTree("""
                        {"role": "model", "parts": [{"functionCall": {"name": "answer", "args": {
                          "text": "Mình đã soạn sẵn lịch Paracetamol lúc 21:00, bạn mở form để kiểm tra rồi bấm lưu nhé.",
                          "risk": "NONE",
                          "schedule": {"op": "update", "plan_id": "p-1", "alarm_times": ["21:00"]}}}}]}
                        """));

        mvc.perform(post("/ai/chat").header("Authorization", signedIn("schedule-" + System.nanoTime()))
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.schedule.op").value("update"))
                .andExpect(jsonPath("$.schedule.id").value("p-1"))
                .andExpect(jsonPath("$.schedule.name").value("Paracetamol"))
                .andExpect(jsonPath("$.schedule.alarm_times[0]").value("21:00"))
                // Left out, not null: S19 keeps its own default for these.
                .andExpect(content().string(not(containsString("\"form\""))))
                .andExpect(content().string(not(containsString("\"duration_days\""))));
        server.verify();
    }

    @Test
    void aReplyWithoutADraftHasNoScheduleKey() throws Exception {
        MockRestServiceServer server = postgrest();
        readsBeforeTheLoop(server, PENICILLIN_ALLERGY, KNOWN);
        findDrugs(server, "[\"Paracetamol\"]", PARACETAMOL);
        geminiSays("Paracetamol", "Paracetamol là thuốc hạ sốt.");

        mvc.perform(post("/ai/chat").header("Authorization", signedIn("noschedule-" + System.nanoTime()))
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("\"schedule\""))));
        server.verify();
    }

    @Test
    void aFoodTheAnswerUsesComesBackWithItsCitationVerbatim() throws Exception {
        MockRestServiceServer server = postgrest();
        readsBeforeTheLoop(server, "[]", KNOWN);
        findDrugs(server, "[\"Paracetamol\"]", PARACETAMOL);
        server.expect(once(), requestTo("https://example.supabase.co/rest/v1/rpc/find_foods"))
                .andExpect(MockRestRequestMatchers.content().json("{\"names\": [\"chuối\"]}", true))
                .andRespond(withSuccess("""
                        [{"query": "chuối", "match": "food", "food": {"code": "6001", "name_vi": "Chuối tiêu",
                          "potassium_mg": 358, "citation": "Viện Dinh dưỡng Quốc gia — Chuối tiêu (mã 6001)"}}]
                        """, MediaType.APPLICATION_JSON));
        JsonMapper json = JsonMapper.builder().build();
        when(gemini.generate(any(), any(), any(), any())).thenReturn(
                json.readTree("""
                        {"role": "model", "parts": [{"functionCall": {"name": "find_drugs", "args": {"names": ["Paracetamol"]}}}]}
                        """),
                json.readTree("""
                        {"role": "model", "parts": [{"functionCall": {"name": "find_foods", "args": {"names": ["chuối"]}}}]}
                        """),
                json.readTree("""
                        {"role": "model", "parts": [{"functionCall": {"name": "answer", "args": {
                          "text": "Uống Paracetamol ăn chuối tiêu được. Chuối tiêu có 358 mg kali trong 100 g.", "risk": "NONE"}}}]}
                        """));

        mvc.perform(post("/ai/chat").header("Authorization", signedIn("food-" + System.nanoTime()))
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reply").value(containsString(
                        "Nguồn số liệu: Viện Dinh dưỡng Quốc gia — Chuối tiêu (mã 6001)")))
                .andExpect(jsonPath("$.citations[?(@.type == 'food')].id").value(hasItem("6001")))
                .andExpect(jsonPath("$.trace").value(hasItem("find_foods [\"chuối\"] → Chuối tiêu")));
        server.verify();
    }
}
