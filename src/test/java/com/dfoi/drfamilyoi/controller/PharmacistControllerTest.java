package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * UC-15: the pharmacist session (DFOI-169), the application (DFOI-170) and the
 * admin review. PostgREST and Storage are scripted with MockRestServiceServer
 * behind the real SupabaseClients, so error codes travel the real path.
 */
@WebMvcTest(PharmacistController.class)
@Import({SecurityConfig.class, PharmacistService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class PharmacistControllerTest {

    static final String ME = "6c8f1d4e-6b2a-4a1e-9f3c-2b7d5e8a1c04";
    static final String DB = "https://example.supabase.co";
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10};
    static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A};

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;

    private String signedIn() {
        when(jwtDecoder.decode("good")).thenReturn(Jwt.withTokenValue("good").header("alg", "ES256")
                .subject(ME).claim("aud", "authenticated").claim("email", "khoa@drfamilyoi.vn").build());
        return "Bearer good";
    }

    /** The admin endpoints read the role from app_metadata in the token. */
    private String signedInAsAdmin() {
        when(jwtDecoder.decode("admin")).thenReturn(Jwt.withTokenValue("admin").header("alg", "ES256")
                .subject(ME).claim("aud", "authenticated").claim("app_metadata", Map.of("role", "ADMIN")).build());
        return "Bearer admin";
    }

    /** The real SupabaseClients over a scripted PostgREST + Storage; asAdmin has a key so cleanup can run. */
    private MockRestServiceServer supabaseServer() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties(DB, "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asUser(any())).thenAnswer(inv -> real.asUser(inv.getArgument(0)));
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
        return server;
    }

    private MockRestServiceServer adminServer(boolean isAdmin) {
        MockRestServiceServer server = supabaseServer();
        server.expect(ExpectedCount.manyTimes(), requestTo(startsWith(DB + "/rest/v1/users")))
                .andExpect(requestTo(containsString("id=eq." + ME)))
                .andExpect(requestTo(containsString("select=role")))
                .andRespond(withSuccess(isAdmin ? "[{\"role\":\"ADMIN\"}]" : "[{\"role\":\"PATIENT\"}]", MediaType.APPLICATION_JSON));
        return server;
    }

    // -------------------------------------------------------------------------
    // DFOI-169 · session

    @Test
    void sessionNeedsAToken() throws Exception {
        mvc.perform(get("/api/v1/auth/pharmacist/session")).andExpect(status().isUnauthorized());
        verifyNoInteractions(supabase);
    }

    private ResultActions session(MockRestServiceServer server, String users) throws Exception {
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/users")))
                .andExpect(requestTo(containsString("id=eq." + ME)))
                // The newest application decides, not whichever PostgREST lists first.
                .andExpect(requestTo(containsString("pharmacist_applications.order=created_at.desc")))
                .andExpect(header("Authorization", "Bearer good"))
                .andRespond(withSuccess(users, MediaType.APPLICATION_JSON));
        return mvc.perform(get("/api/v1/auth/pharmacist/session").header("Authorization", signedIn()));
    }

    @Test
    void sessionAnswers200ForAPendingApplicantWithTheirStatus() throws Exception {
        MockRestServiceServer server = supabaseServer();
        session(server, """
                [{"full_name":"Trần Minh Khoa","email":"khoa@drfamilyoi.vn","avatar_url":null,"role":"PATIENT",
                  "pharmacist_applications":[{"status":"PENDING","rejection_reason":null}],"pharmacist_profiles":null}]""")
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"user":{"id":"%s","role":"PATIENT","pharmacistStatus":"PENDING",
                                 "fullName":"Trần Minh Khoa","email":"khoa@drfamilyoi.vn","avatarUrl":null,"reason":null}}"""
                        .formatted(ME), true));
        server.verify();
    }

    @Test
    void sessionCarriesTheRejectionReason() throws Exception {
        MockRestServiceServer server = supabaseServer();
        session(server, """
                [{"full_name":"A","email":"a@x.vn","avatar_url":null,"role":"PATIENT",
                  "pharmacist_applications":[{"status":"REJECTED","rejection_reason":"Ảnh CCHN bị mờ"}],
                  "pharmacist_profiles":null}]""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.pharmacistStatus").value("REJECTED"))
                .andExpect(jsonPath("$.user.reason").value("Ảnh CCHN bị mờ"));
        server.verify();
    }

    @Test
    void sessionReadsTheSuspensionReasonThroughItsFunction() throws Exception {
        MockRestServiceServer server = supabaseServer();
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/users")))
                .andRespond(withSuccess("""
                        [{"full_name":"A","email":"a@x.vn","avatar_url":"https://cdn/a.jpg","role":"PHARMACIST",
                          "pharmacist_applications":[{"status":"APPROVED","rejection_reason":null}],
                          "pharmacist_profiles":{"suspended":true}}]""", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(DB + "/rest/v1/rpc/my_suspension_reason"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("\"Khiếu nại đang xử lý\"", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/auth/pharmacist/session").header("Authorization", signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.pharmacistStatus").value("SUSPENDED"))
                .andExpect(jsonPath("$.user.reason").value("Khiếu nại đang xử lý"))
                .andExpect(jsonPath("$.user.avatarUrl").value("https://cdn/a.jpg"));
        server.verify();
    }

    @Test
    void sessionForAnApprovedPharmacist() throws Exception {
        MockRestServiceServer server = supabaseServer();
        session(server, """
                [{"full_name":"A","email":"a@x.vn","avatar_url":null,"role":"PHARMACIST",
                  "pharmacist_applications":[],"pharmacist_profiles":[{"suspended":false}]}]""")
                .andExpect(jsonPath("$.user.pharmacistStatus").value("APPROVED"))
                .andExpect(jsonPath("$.user.reason").isEmpty());
        server.verify();
    }

    @Test
    void sessionForSomeoneWithNoUsersRowYet() throws Exception {
        MockRestServiceServer server = supabaseServer();
        // Still a valid sign-in: NONE, email from the token.
        session(server, "[]")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.pharmacistStatus").value("NONE"))
                .andExpect(jsonPath("$.user.email").value("khoa@drfamilyoi.vn"));
        server.verify();
    }

    // -------------------------------------------------------------------------
    // DFOI-170 · application

    private static Map<String, String[]> validParams() {
        Map<String, String[]> p = new LinkedHashMap<>();
        p.put("certificateName", new String[]{"DS. Trần Minh Khoa"});
        p.put("licenceNumber", new String[]{"04-1198/HCM-CCHN"});
        p.put("licenceIssuer", new String[]{"Sở Y tế TP.HCM"});
        p.put("licenceYear", new String[]{"2019"});
        p.put("specialties", new String[]{"Dược lâm sàng", "Nhi"});
        p.put("workplace", new String[]{"Nhà thuốc An Khang"});
        p.put("yearsExperience", new String[]{"6"});
        p.put("proposedFeeVnd", new String[]{"50000"});
        p.put("termsVersion", new String[]{"v2.1"});
        p.put("bankBin", new String[]{"970436"});
        p.put("bankName", new String[]{"Vietcombank"});
        p.put("accountNumber", new String[]{"0071 0004 12345"});
        p.put("accountHolderName", new String[]{"TRAN MINH KHOA"});
        return p;
    }

    private static List<MockMultipartFile> validFiles() {
        List<MockMultipartFile> f = new ArrayList<>();
        f.add(new MockMultipartFile("certificateFile", "cchn.jpg", "image/jpeg", JPEG));
        f.add(new MockMultipartFile("idDocumentFiles", "cccd-truoc.png", "image/png", PNG));
        f.add(new MockMultipartFile("portraitPhoto", "IMG_1234.heic", "image/heic", JPEG));
        return f;
    }

    private MockMultipartHttpServletRequestBuilder application(Map<String, String[]> params, List<MockMultipartFile> files) {
        MockMultipartHttpServletRequestBuilder req = multipart("/api/v1/pharmacist-applications");
        files.forEach(req::file);
        params.forEach(req::param);
        return req;
    }

    @Test
    void applicationNeedsAToken() throws Exception {
        mvc.perform(application(validParams(), validFiles())).andExpect(status().isUnauthorized());
        verifyNoInteractions(supabase);
    }

    @Test
    void applicationRefusesBadFormsBeforeTouchingSupabase() throws Exception {
        String auth = signedIn();
        Map<String, Consumer<Map<String, String[]>>> paramCases = new LinkedHashMap<>();
        paramCases.put("certificateName is required", p -> p.remove("certificateName"));
        paramCases.put("licenceNumber is not a valid licence number", p -> p.put("licenceNumber", new String[]{"1198"}));
        paramCases.put("at least one specialty is required", p -> p.remove("specialties"));
        paramCases.put("yearsExperience must be a whole number of years", p -> p.put("yearsExperience", new String[]{"6.5"}));
        paramCases.put("proposedFeeVnd phải từ 50000 và chia hết cho 1000", p -> p.put("proposedFeeVnd", new String[]{"49000"}));
        paramCases.put("licenceYear must be a year", p -> p.put("licenceYear", new String[]{"19"}));
        paramCases.put("termsVersion is required", p -> p.remove("termsVersion"));
        paramCases.put("bankBin must be a 6-digit NAPAS BIN", p -> p.put("bankBin", new String[]{"97043"}));
        paramCases.put("bankName is required", p -> p.remove("bankName"));
        paramCases.put("accountNumber must be 4-19 letters or digits", p -> p.put("accountNumber", new String[]{"12"}));
        // BR-14 — and it is checked before any file goes anywhere.
        paramCases.put("Account holder name does not match certificate name",
                p -> p.put("accountHolderName", new String[]{"NGUYEN VAN A"}));
        for (var c : paramCases.entrySet()) {
            Map<String, String[]> params = validParams();
            c.getValue().accept(params);
            mvc.perform(application(params, validFiles()).header("Authorization", auth))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().json("{\"error\":\"" + c.getKey() + "\"}"));
        }

        Map<String, Consumer<List<MockMultipartFile>>> fileCases = new LinkedHashMap<>();
        fileCases.put("certificateFile is required", f -> f.removeIf(x -> x.getName().equals("certificateFile")));
        fileCases.put("at least one idDocumentFiles is required", f -> f.removeIf(x -> x.getName().equals("idDocumentFiles")));
        fileCases.put("portraitPhoto is required", f -> f.removeIf(x -> x.getName().equals("portraitPhoto")));
        fileCases.put("portraitPhoto must be a JPG, PNG, WEBP or PDF", f -> {
            f.removeIf(x -> x.getName().equals("portraitPhoto"));
            f.add(new MockMultipartFile("portraitPhoto", "a.jpg", "image/jpeg", "GIF89a".getBytes(StandardCharsets.US_ASCII)));
        });
        for (var c : fileCases.entrySet()) {
            List<MockMultipartFile> files = validFiles();
            c.getValue().accept(files);
            mvc.perform(application(validParams(), files).header("Authorization", auth))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().json("{\"error\":\"" + c.getKey() + "\"}"));
        }
        verifyNoInteractions(supabase);
    }

    @Test
    void applicationIsRefused409BeforeAnyUploadWhenOneIsActive() throws Exception {
        MockRestServiceServer server = supabaseServer();
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(requestTo(containsString("status=neq.REJECTED")))
                .andRespond(withSuccess("[{\"id\":\"old\"}]", MediaType.APPLICATION_JSON));
        mvc.perform(application(validParams(), validFiles()).header("Authorization", signedIn()))
                .andExpect(status().isConflict())
                .andExpect(content().json("{\"error\":\"An application already exists for this account\"}"));
        server.verify(); // no storage request was made
    }

    @Test
    void applicationUploadsEveryFileUnderTheApplicantThenFilesThePendingRow() throws Exception {
        MockRestServiceServer server = supabaseServer();
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        for (String slug : List.of("cchn-", "cccd-0-", "chan-dung-", "chung-chi-0-")) {
            server.expect(once(), requestTo(startsWith(DB + "/storage/v1/object/pharmacist-docs/" + ME + "/" + slug)))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(header("Authorization", "Bearer good"))
                    .andRespond(withSuccess("{\"Key\":\"k\"}", MediaType.APPLICATION_JSON));
        }
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer good"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.user_id").value(ME))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.status").value("PENDING"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.proposed_fee_vnd").value(50000))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.account_number").value("0071000412345"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.bank_bin").value("970436"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.licence_year").value(2019))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.specialties.length()").value(2))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.certificate_path").value(startsWith(ME + "/cchn-")))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.id_document_paths.length()").value(1))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.portrait_path").value(startsWith(ME + "/chan-dung-")))
                .andRespond(withSuccess("{\"id\":\"app-1\",\"status\":\"PENDING\"}", MediaType.APPLICATION_JSON));

        List<MockMultipartFile> files = validFiles();
        files.add(new MockMultipartFile("extraCertificateFiles", "cc.pdf", "application/pdf",
                "%PDF-1.7".getBytes(StandardCharsets.US_ASCII)));
        mvc.perform(application(validParams(), files).header("Authorization", signedIn()))
                .andExpect(status().isCreated())
                .andExpect(content().json("{\"applicationId\":\"app-1\",\"status\":\"PENDING\"}", true));
        server.verify();
    }

    @Test
    void aRaceLostToTheUniqueIndexRemovesTheUploadsAndAnswers409() throws Exception {
        MockRestServiceServer server = supabaseServer();
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        for (int i = 0; i < 3; i++) {
            server.expect(once(), requestTo(startsWith(DB + "/storage/v1/object/pharmacist-docs/" + ME + "/")))
                    .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        }
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"23505\",\"message\":\"duplicate key value violates unique constraint\"}"));
        // Cleanup is the service role's: the applicant may upload but not delete (BR-13).
        server.expect(once(), requestTo(DB + "/storage/v1/object/pharmacist-docs"))
                .andExpect(method(HttpMethod.DELETE))
                .andExpect(header("apikey", "sb_secret_test"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.prefixes.length()").value(3))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(application(validParams(), validFiles()).header("Authorization", signedIn()))
                .andExpect(status().isConflict())
                .andExpect(content().json("{\"error\":\"An application already exists for this account\"}"));
        server.verify();
    }

    // -------------------------------------------------------------------------
    // Admin review

    @Test
    void reviewIsAdminOnly() throws Exception {
        MockRestServiceServer server = adminServer(false);
        mvc.perform(post("/admin/pharmacist-applications/" + ME + "/review").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approve\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(content().json("{\"error\":\"Admin role only\"}"));
        server.verify();
    }

    @Test
    void reviewRefusesANonUuidId() throws Exception {
        MockRestServiceServer server = adminServer(true);
        mvc.perform(post("/admin/pharmacist-applications/123/review").header("Authorization", signedInAsAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approve\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"application id must be a uuid\"}"));
        server.verify();
    }

    @Test
    void reviewRequiresAJsonBooleanNotALookalike() throws Exception {
        MockRestServiceServer server = adminServer(true);
        String auth = signedInAsAdmin();
        for (String body : List.of("{}", "{\"approve\":\"true\"}", "{\"approve\":1}")) {
            mvc.perform(post("/admin/pharmacist-applications/" + ME + "/review").header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().json("{\"error\":\"approve must be true or false\"}"));
        }
        server.verify();
    }

    // -------------------------------------------------------------------------
    // Clinical Reviewer Grant/Revoke (AC1)

    @Test
    void updateReviewerRefusesNonAdmin() throws Exception {
        MockRestServiceServer server = adminServer(false);
        mvc.perform(patch("/admin/pharmacists/" + ME + "/reviewer").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"is_clinical_reviewer\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(content().json("{\"error\":\"Admin role only\"}"));
        server.verify();
    }

    @Test
    void updateReviewerSuccess() throws Exception {
        MockRestServiceServer server = adminServer(true);
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andExpect(requestTo(containsString("user_id=eq." + ME)))
                .andExpect(requestTo(containsString("select=user_id,suspended")))
                .andRespond(withSuccess("[{\"user_id\":\"" + ME + "\",\"suspended\":false}]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(requestTo(containsString("user_id=eq." + ME)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(patch("/admin/pharmacists/" + ME + "/reviewer").header("Authorization", signedInAsAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"is_clinical_reviewer\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pharmacist_id").value(ME))
                .andExpect(jsonPath("$.is_clinical_reviewer").value(true))
                .andExpect(jsonPath("$.status").value("SUCCESS"));
        server.verify();
    }

    @Test
    void updateReviewerRefusesSuspendedPharmacist() throws Exception {
        MockRestServiceServer server = adminServer(true);
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andExpect(requestTo(containsString("user_id=eq." + ME)))
                .andExpect(requestTo(containsString("select=user_id,suspended")))
                .andRespond(withSuccess("[{\"user_id\":\"" + ME + "\",\"suspended\":true}]", MediaType.APPLICATION_JSON));

        mvc.perform(patch("/admin/pharmacists/" + ME + "/reviewer").header("Authorization", signedInAsAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"is_clinical_reviewer\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"Không thể cấp quyền kiểm duyệt cho dược sĩ đang bị tạm ngưng\"}"));
        server.verify();
    }
}
