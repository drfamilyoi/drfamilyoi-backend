package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.ai.AiProperties;
import com.dfoi.drfamilyoi.ai.AiQuota;
import com.dfoi.drfamilyoi.ai.CuratedPair;
import com.dfoi.drfamilyoi.ai.GeminiClient;
import com.dfoi.drfamilyoi.ai.InteractionTable;
import com.dfoi.drfamilyoi.ai.SpendCap;
import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.service.AiService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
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
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code POST /ai/medication-check}: the check the app runs before saving a medication (DFOI-42, DFOI-60). */
@WebMvcTest(AiController.class)
@Import({SecurityConfig.class, AiService.class, SpendCap.class})
@EnableConfigurationProperties(AiProperties.class)
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "ai.gemini-api-key=test-key",
})
class MedicationCheckControllerTest {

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

    static final String AUGMENTIN = """
            {"query": "Augmentin", "match": "product",
             "product": {"id": "d-aug", "ten_thuoc": "Augmentin 625mg",
                         "hoat_chat_chinh": "Amoxicilin 500mg; Acid clavulanic 125mg", "so_dang_ky": "VN-1111-11",
                         "is_da_rut_so_dang_ky": false, "is_het_han": false},
             "monographs": [{"id": "m-amox", "active_ingredient_name": "Amoxicilin",
               "pharmacological_class": "Kháng sinh nhóm beta-lactam, aminopenicilin",
               "contraindications": "Người có tiền sử dị ứng với bất kỳ loại penicilin nào.",
               "interactions": "Dùng cùng warfarin có thể làm tăng INR."}]}
            """;
    static final String WARFARIN = """
            {"query": "Warfarin", "match": "ingredient", "product": null, "monographs": [
              {"id": "m-warf", "active_ingredient_name": "Warfarin",
               "pharmacological_class": "Thuốc chống đông kháng vitamin K",
               "contraindications": "Chảy máu đang tiến triển.", "interactions": ""}]}
            """;

    private String signedIn() {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject("check-" + System.nanoTime()).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    /** The real SupabaseClients over a scripted PostgREST. */
    private MockRestServiceServer postgrest() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", null),
                builder, JsonMapper.builder().build());
        when(supabase.asUser(any())).thenAnswer(inv -> real.asUser(inv.getArgument(0)));
        return server;
    }

    private void reads(MockRestServiceServer server, String profiles, String plans) {
        server.expect(once(), requestTo(startsWith("https://example.supabase.co/rest/v1/health_profiles")))
                .andRespond(withSuccess(profiles, MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith("https://example.supabase.co/rest/v1/medication_plans")))
                .andRespond(withSuccess(plans, MediaType.APPLICATION_JSON));
    }

    private void findDrugs(MockRestServiceServer server, String names, String result) {
        server.expect(once(), requestTo("https://example.supabase.co/rest/v1/rpc/find_drugs"))
                .andExpect(MockRestRequestMatchers.content().json("{\"names\": " + names + "}", true))
                .andRespond(withSuccess(result, MediaType.APPLICATION_JSON));
    }

    static final String WARFARIN_ASPIRIN = """
            {"query": "Warfarin", "match": "ingredient", "product": null, "monographs": [
              {"id": "m-warf", "active_ingredient_name": "Warfarin",
               "pharmacological_class": "Thuốc chống đông kháng vitamin K",
               "contraindications": "Chảy máu đang tiến triển.", "interactions": "Aspirin làm tăng nguy cơ chảy máu."}]}
            """;
    static final String ASPIRIN = """
            {"query": "Aspirin", "match": "ingredient", "product": null, "monographs": [
              {"id": "m-asp", "active_ingredient_name": "Aspirin",
               "pharmacological_class": "Thuốc chống viêm không steroid",
               "contraindications": "Loét dạ dày.", "interactions": ""}]}
            """;
    static final String VITAMIN_C = """
            {"query": "Vitamin C", "match": "ingredient", "product": null, "monographs": [
              {"id": "m-vitc", "active_ingredient_name": "Acid ascorbic",
               "pharmacological_class": "Vitamin", "contraindications": "", "interactions": ""}]}
            """;
    static final String TWO_PLANS = "[{\"custom_medicine_name\": \"Warfarin\", \"commercial_drugs\": null},"
            + "{\"custom_medicine_name\": \"Aspirin\", \"commercial_drugs\": null}]";

    @Test
    void withANameOnlyConflictsTouchingThatDrugComeBack() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[]", TWO_PLANS);
        findDrugs(server, "[\"Augmentin\", \"Warfarin\", \"Aspirin\"]",
                "[" + AUGMENTIN + "," + WARFARIN_ASPIRIN + "," + ASPIRIN + "]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Augmentin\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk").value("CAUTION"))
                .andExpect(jsonPath("$.conflicts.length()").value(1))
                .andExpect(jsonPath("$.conflicts[0].drugs[0]").value("Amoxicilin"))
                .andExpect(jsonPath("$.conflicts[0].drugs[1]").value("Warfarin"));
        server.verify();
    }

    @Test
    void withoutANameEveryConflictComesBack() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[]", "[{\"custom_medicine_name\": \"Augmentin\", \"commercial_drugs\": null},"
                + "{\"custom_medicine_name\": \"Warfarin\", \"commercial_drugs\": null},"
                + "{\"custom_medicine_name\": \"Aspirin\", \"commercial_drugs\": null}]");
        findDrugs(server, "[\"Augmentin\", \"Warfarin\", \"Aspirin\"]",
                "[" + AUGMENTIN + "," + WARFARIN_ASPIRIN + "," + ASPIRIN + "]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conflicts.length()").value(2));
        server.verify();
    }

    @Test
    void aNewDrugWithNoConflictOfItsOwnHidesTheExistingPlansPair() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[]", TWO_PLANS);
        findDrugs(server, "[\"Vitamin C\", \"Warfarin\", \"Aspirin\"]",
                "[" + VITAMIN_C + "," + WARFARIN_ASPIRIN + "," + ASPIRIN + "]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Vitamin C\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk").value("NONE"))
                .andExpect(jsonPath("$.conflicts").isEmpty());
        server.verify();
    }

    @Test
    void curatedPairsCarryTheirSeverityAndFoodsNeverRaiseTheRisk() throws Exception {
        when(interactions.pairs(any())).thenReturn(List.of(
                new CuratedPair("vka-nsaid", List.of("Warfarin"), List.of("Aspirin"), null, "HIGH",
                        "Tăng nguy cơ chảy máu.", "Hỏi bác sĩ.", "Coumadin, FDA", false),
                new CuratedPair("vka-vitamin-k", List.of("Warfarin"), List.of(), "giau_vitamin_k", "CAUTION",
                        "Rau giàu vitamin K làm giảm tác dụng.", "Ăn đều.", "Coumadin, FDA", false)));
        MockRestServiceServer server = postgrest();
        reads(server, "[]", "[{\"custom_medicine_name\": \"Aspirin\", \"commercial_drugs\": null}]");
        findDrugs(server, "[\"Warfarin\", \"Aspirin\"]", "[" + WARFARIN_ASPIRIN + "," + ASPIRIN + "]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Warfarin\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk").value("HIGH"))
                // Warfarin's monograph names aspirin too; the curated line replaces it.
                .andExpect(jsonPath("$.conflicts.length()").value(1))
                .andExpect(jsonPath("$.conflicts[0].risk").value("HIGH"))
                .andExpect(jsonPath("$.conflicts[0].source").value("Coumadin, FDA"))
                .andExpect(jsonPath("$.foods.length()").value(1))
                .andExpect(jsonPath("$.foods[0].type").value("FOOD"))
                .andExpect(jsonPath("$.foods[0].drugs[0]").value("Warfarin"))
                .andExpect(jsonPath("$.foods[0].about").value("giau_vitamin_k"));
        server.verify();
    }

    @Test
    void checksTheNewDrugWithEveryActivePlan() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[{\"medical_data\": {\"allergies\": [\"Penicillin\"]}}]",
                "[{\"custom_medicine_name\": \"Warfarin\", \"commercial_drugs\": null}]");
        findDrugs(server, "[\"Augmentin\", \"Warfarin\"]", "[" + AUGMENTIN + "," + WARFARIN + "]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \" Augmentin \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk").value("HIGH"))
                .andExpect(jsonPath("$.checked[0]").value("Augmentin"))
                .andExpect(jsonPath("$.checked[1]").value("Warfarin"))
                .andExpect(jsonPath("$.conflicts[0].type").value("ALLERGY"))
                .andExpect(jsonPath("$.conflicts[0].about").value("Penicillin"))
                .andExpect(jsonPath("$.conflicts[1].type").value("INTERACTION"))
                .andExpect(jsonPath("$.conflicts[1].drugs[1]").value("Warfarin"))
                .andExpect(jsonPath("$.conflicts[1].evidence").value("Dùng cùng warfarin có thể làm tăng INR."))
                .andExpect(jsonPath("$.conflicts[1].source").doesNotExist())
                .andExpect(jsonPath("$.foods").isEmpty())
                .andExpect(jsonPath("$.unverified").isEmpty())
                .andExpect(jsonPath("$.ingredients.Augmentin[0]").value("Amoxicilin"))
                .andExpect(jsonPath("$.ingredients.Warfarin[0]").value("Warfarin"));
        server.verify();
        verifyNoInteractions(gemini);
    }

    @Test
    void noConflictIsNoneAndAnUnknownDrugIsListedAsUnchecked() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[]", "[]");
        findDrugs(server, "[\"Xyzamol\"]", "[{\"query\": \"Xyzamol\", \"match\": \"none\", \"product\": null, \"monographs\": []}]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Xyzamol\"}"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"risk": "NONE", "conflicts": [], "checked": ["Xyzamol"], "unverified": ["Xyzamol"],
                         "ingredients": {"Xyzamol": []}, "uncheckedProfile": [], "foods": []}
                        """, true));
        server.verify();
    }

    @Test
    void tooShortProfileEntriesAreReportedNotSilentlySkipped() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[{\"medical_data\": {\"allergies\": [\"Sữa\"], \"chronic_conditions\": [\"Gan\"]}}]", "[]");
        findDrugs(server, "[\"Warfarin\"]", "[" + WARFARIN + "]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Warfarin\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk").value("NONE"))
                .andExpect(jsonPath("$.uncheckedProfile[0]").value("Sữa"))
                .andExpect(jsonPath("$.uncheckedProfile[1]").value("Gan"))
                .andExpect(jsonPath("$.uncheckedProfile.length()").value(2));
        server.verify();
    }

    @Test
    void withoutANameItChecksTheActivePlansAlone() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[]", "[{\"custom_medicine_name\": \"Warfarin\", \"commercial_drugs\": null}]");
        findDrugs(server, "[\"Warfarin\"]", "[" + WARFARIN + "]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checked[0]").value("Warfarin"))
                .andExpect(jsonPath("$.risk").value("NONE"));
        server.verify();
    }

    @Test
    void noNameAndNoPlansIsAnEmptyCheckWithoutALookup() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[]", "[]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"risk": "NONE", "conflicts": [], "checked": [], "unverified": [], "ingredients": {}, "uncheckedProfile": [], "foods": []}
                        """, true));
        server.verify();   // no find_drugs call
    }

    @Test
    void aFailedPlanReadIsA502NotACleanCheck() throws Exception {
        MockRestServiceServer server = postgrest();
        server.expect(once(), requestTo(startsWith("https://example.supabase.co/rest/v1/health_profiles")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith("https://example.supabase.co/rest/v1/medication_plans")))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"42501\",\"message\":\"permission denied for table medication_plans\"}"));

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Augmentin\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(content().json("{\"error\": \"check unavailable\"}", true));
        server.verify();
    }

    @Test
    void refusesAnOverlongName() throws Exception {
        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"" + "a".repeat(201) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\": \"name over 200 characters\"}", true));
        verifyNoInteractions(supabase, gemini);
    }

    @Test
    void aNameFindDrugsDroppedIsStillUnverified() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[]", "[]");
        findDrugs(server, "[\"X\"]", "[]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"X\"}"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"risk": "NONE", "conflicts": [], "checked": ["X"], "unverified": ["X"],
                         "ingredients": {"X": []}, "uncheckedProfile": [], "foods": []}
                        """, true));
        server.verify();
    }

    @Test
    void aWrongShapedNameIs400BeforeAnyRead() throws Exception {
        for (String body : new String[]{"{\"name\":{\"a\":1}}", "{\"name\":[1]}", "{\"name\":\"  \"}", "{\"name\":123}"}) {
            mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().json("{\"error\": \"name must be a non-empty string\"}", true));
        }
        verifyNoInteractions(supabase, gemini);
    }

    @Test
    void aFailedFindDrugsIsA502() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[]", "[]");
        server.expect(once(), requestTo("https://example.supabase.co/rest/v1/rpc/find_drugs"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Augmentin\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(content().json("{\"error\": \"check unavailable\"}", true));
        server.verify();
    }

    @Test
    void aFailedProfileReadIsA502() throws Exception {
        MockRestServiceServer server = postgrest();
        server.expect(once(), requestTo(startsWith("https://example.supabase.co/rest/v1/health_profiles")))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Augmentin\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(content().json("{\"error\": \"check unavailable\"}", true));
        server.verify();
    }

    static final String PANADOL = """
            {"query": "Panadol", "match": "product",
             "product": {"id": "d-pan", "ten_thuoc": "Panadol", "hoat_chat_chinh": "Paracetamol 500mg",
                         "so_dang_ky": "VN-2222-22", "is_da_rut_so_dang_ky": false, "is_het_han": false},
             "monographs": [{"id": "m-para", "active_ingredient_name": "Paracetamol",
               "pharmacological_class": "Giảm đau, hạ sốt", "contraindications": "", "interactions": ""}]}
            """;
    static final String HAPACOL = """
            {"query": "Hapacol", "match": "product",
             "product": {"id": "d-hap", "ten_thuoc": "Hapacol 500", "hoat_chat_chinh": "Paracetamol 500mg",
                         "so_dang_ky": "VD-3333-33", "is_da_rut_so_dang_ky": false, "is_het_han": false},
             "monographs": [{"id": "m-para", "active_ingredient_name": "Paracetamol",
               "pharmacological_class": "Giảm đau, hạ sốt", "contraindications": "", "interactions": ""}]}
            """;

    // DFOI-343: S22 saves a whole prescription, so the new drugs are checked with each other too.
    @Test
    void namesCheckTheBatchWithItselfAndThePlans() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[]", TWO_PLANS);
        findDrugs(server, "[\"Augmentin\", \"Vitamin C\", \"Warfarin\", \"Aspirin\"]",
                "[" + AUGMENTIN + "," + VITAMIN_C + "," + WARFARIN_ASPIRIN + "," + ASPIRIN + "]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"names\": [\" Augmentin \", \"Vitamin C\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checked[0]").value("Augmentin"))
                .andExpect(jsonPath("$.checked[1]").value("Vitamin C"))
                // Amoxicilin–Warfarin touches the batch; the plans' own Warfarin–Aspirin pair does not.
                .andExpect(jsonPath("$.conflicts.length()").value(1))
                .andExpect(jsonPath("$.conflicts[0].drugs[0]").value("Amoxicilin"))
                .andExpect(jsonPath("$.conflicts[0].drugs[1]").value("Warfarin"));
        server.verify();
    }

    @Test
    void twoNewDrugsThatInteractAreCaughtWithNoPlans() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[]", "[]");
        findDrugs(server, "[\"Augmentin\", \"Warfarin\"]", "[" + AUGMENTIN + "," + WARFARIN + "]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"names\": [\"Augmentin\", \"Warfarin\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk").value("CAUTION"))
                .andExpect(jsonPath("$.conflicts[0].type").value("INTERACTION"));
        server.verify();
    }

    @Test
    void anotherProductOfTheSameIngredientIsADuplicate() throws Exception {
        MockRestServiceServer server = postgrest();
        reads(server, "[]", "[{\"custom_medicine_name\": \"Panadol\", \"commercial_drugs\": null}]");
        findDrugs(server, "[\"Hapacol\", \"Panadol\"]", "[" + HAPACOL + "," + PANADOL + "]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"names\": [\"Hapacol\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.risk").value("CAUTION"))
                .andExpect(jsonPath("$.conflicts.length()").value(1))
                .andExpect(jsonPath("$.conflicts[0].type").value("DUPLICATE"))
                .andExpect(jsonPath("$.conflicts[0].risk").value("CAUTION"))
                .andExpect(jsonPath("$.conflicts[0].drugs[0]").value("Paracetamol"))
                .andExpect(jsonPath("$.conflicts[0].evidence").value("Hapacol, Panadol"));
        server.verify();
    }

    @Test
    void aFinishedCourseIsNotAnActivePlan() throws Exception {
        MockRestServiceServer server = postgrest();
        server.expect(once(), requestTo(startsWith("https://example.supabase.co/rest/v1/health_profiles")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(containsString("end_date=gte.")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        findDrugs(server, "[\"Warfarin\"]", "[" + WARFARIN + "]");

        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Warfarin\"}"))
                .andExpect(status().isOk());
        server.verify();
    }

    @Test
    void aWrongShapedNamesIs400BeforeAnyRead() throws Exception {
        String many = "[" + String.join(",", java.util.Collections.nCopies(31, "\"x\"")) + "]";
        for (String body : new String[]{"{\"names\":[]}", "{\"names\":\"x\"}", "{\"names\":[\"\"]}",
                "{\"names\":[1]}", "{\"names\":" + many + "}"}) {
            mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().json("{\"error\": \"names must be 1–30 non-empty strings\"}", true));
        }
        mvc.perform(post("/ai/medication-check").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"names\": [\"" + "a".repeat(201) + "\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\": \"name over 200 characters\"}", true));
        verifyNoInteractions(supabase, gemini);
    }

    @Test
    void needsAToken() throws Exception {
        mvc.perform(post("/ai/medication-check").contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"x\"}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(supabase, gemini);
    }
}
