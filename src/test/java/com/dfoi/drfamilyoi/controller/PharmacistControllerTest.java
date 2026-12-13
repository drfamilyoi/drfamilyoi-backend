package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.service.ApplicationPrecheckService;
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
import java.time.LocalDate;
import java.time.ZoneId;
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
    static final String LICENCE_INVALID =
            "licenceNumber is not a valid licence number (e.g. 257/CCHN-D-SYT-TV or 16/HNA-CCHND)";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    ApplicationPrecheckService prechecks;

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
        org.mockito.Mockito.doAnswer(inv -> real.asUser(inv.getArgument(0))).when(supabase).asUser(any());
        org.mockito.Mockito.doAnswer(inv -> real.asAdmin()).when(supabase).asAdmin();
        return server;
    }

    private void expectNoApprovedPortrait(MockRestServiceServer server, String lookup) {
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications?")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(requestTo(containsString(lookup + "=eq." + ME)))
                .andExpect(requestTo(containsString("status=eq.APPROVED")))
                .andExpect(requestTo(containsString("portrait_path=not.is.null")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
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
    // DFOI-336 · pre-check

    @Test
    void confirmedApprovalUsesTheVerifiedAdminInTheAtomicRpc() throws Exception {
        MockRestServiceServer server = adminServer(true);
        server.expect(requestTo(DB + "/rest/v1/rpc/confirm_pharmacist_application_approval"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                        .json("{\"p_application\":\"" + ME + "\",\"p_admin\":\"" + ME + "\",\"p_notes\":null}", true))
                .andRespond(withSuccess("\"APPROVED\"", MediaType.APPLICATION_JSON));
        expectNoApprovedPortrait(server, "id");
        mvc.perform(post("/admin/pharmacist-applications/" + ME + "/review").header("Authorization", signedInAsAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approve\":true,\"acknowledged\":true}"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"status\":\"APPROVED\"}"));
        server.verify();
    }

    @Test
    void rejectingNeverStampsAnAcknowledgement() throws Exception {
        MockRestServiceServer server = adminServer(true);
        server.expect(requestTo(DB + "/rest/v1/rpc/review_pharmacist_application"))
                .andRespond(withSuccess("\"REJECTED\"", MediaType.APPLICATION_JSON));
        mvc.perform(post("/admin/pharmacist-applications/" + ME + "/review").header("Authorization", signedInAsAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approve\":false,\"notes\":\"x\",\"acknowledged\":true}"))
                .andExpect(status().isOk());
        server.verify();
    }

    @Test
    void theDatabaseGateRefusingApprovalIs409() throws Exception {
        MockRestServiceServer server = adminServer(true);
        server.expect(requestTo(DB + "/rest/v1/rpc/review_pharmacist_application"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"conflict: precheck not passed (FAILED)\"}"));
        mvc.perform(post("/admin/pharmacist-applications/" + ME + "/review").header("Authorization", signedInAsAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approve\":true}"))
                .andExpect(status().isConflict())
                .andExpect(content().json("{\"error\":\"conflict: precheck not passed (FAILED)\"}"));
        server.verify();
    }

    @Test
    void recheckIsAdminOnlyAndReturnsTheResult() throws Exception {
        MockRestServiceServer server = adminServer(false);
        mvc.perform(post("/admin/pharmacist-applications/" + ME + "/precheck").header("Authorization", signedIn()))
                .andExpect(status().isForbidden());
        server.verify();
        org.mockito.Mockito.verify(prechecks, org.mockito.Mockito.never()).recheck(any());

        adminServer(true);
        when(prechecks.recheck(ME)).thenReturn(Map.of("precheck_status", "PASSED"));
        mvc.perform(post("/admin/pharmacist-applications/" + ME + "/precheck").header("Authorization", signedInAsAdmin()))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"precheck_status\":\"PASSED\"}"));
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
        expectNoApprovedPortrait(server, "user_id");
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
                [{"full_name":"A","email":"a@x.vn","avatar_url":"https://example.supabase.co/storage/v1/object/public/avatars/approved/avatar.jpg","role":"PHARMACIST",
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
        p.put("licenceNumber", new String[]{"257/CCHN-D-SYT-TV"});
        p.put("licenceIssuer", new String[]{"Sở Y tế TP.HCM"});
        p.put("licenceIssuedOn", new String[]{"2019-05-20"});
        p.put("specialties", new String[]{"Dược lâm sàng", "Nhi"});
        p.put("workplace", new String[]{"Nhà thuốc An Khang"});
        p.put("yearsExperience", new String[]{"6"});
        p.put("proposedFeeVnd", new String[]{"50000"});
        p.put("termsVersion", new String[]{"v2.1"});
        p.put("pharmacyName", new String[]{"Test Pharmacy"});
        p.put("pharmacyAddress", new String[]{"Test Address"});
        p.put("pharmacyPhone", new String[]{"0900000000"});
        p.put("pharmacyGppNumber", new String[]{"GPP-TEST"});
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
        f.add(new MockMultipartFile("idDocumentFiles", "cccd-sau.png", "image/png", PNG));
        f.add(new MockMultipartFile("portraitPhoto", "IMG_1234.heic", "image/heic", JPEG));
        f.add(new MockMultipartFile("pharmacyLogo", "logo.png", "image/png", PNG));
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
        paramCases.put(LICENCE_INVALID, p -> p.put("licenceNumber", new String[]{"1198"}));
        paramCases.put("yearsExperience must be a whole number of years", p -> p.put("yearsExperience", new String[]{"6.5"}));
        paramCases.put("proposedFeeVnd phải từ 50000 và chia hết cho 1000", p -> p.put("proposedFeeVnd", new String[]{"49000"}));
        paramCases.put("licenceIssuedOn is required (yyyy-MM-dd)", p -> p.remove("licenceIssuedOn"));
        paramCases.put("licenceIssuedOn must be a date in yyyy-MM-dd format", p -> p.put("licenceIssuedOn", new String[]{"20/05/2019"}));
        paramCases.put("licenceIssuedOn cannot be in the future", p -> p.put("licenceIssuedOn",
                new String[]{LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(1).toString()}));
        paramCases.put("licenceIssuedOn cannot be before 1990-01-01", p -> p.put("licenceIssuedOn", new String[]{"1989-12-31"}));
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
        fileCases.put("Cần tải lên logo nhà thuốc", f -> f.removeIf(x -> x.getName().equals("pharmacyLogo")));
        fileCases.put("certificateFile is required", f -> f.removeIf(x -> x.getName().equals("certificateFile")));
        fileCases.put("Cần ảnh CCCD cả mặt trước và mặt sau.", f -> f.removeIf(x -> x.getName().equals("idDocumentFiles")));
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
        // Chuyên môn không còn bắt buộc (không xác minh được): thiếu specialties vẫn đi tiếp tới kiểm tra sau nó.
        Map<String, String[]> noSpecialty = validParams();
        noSpecialty.remove("specialties");
        noSpecialty.put("yearsExperience", new String[]{"6.5"});
        mvc.perform(application(noSpecialty, validFiles()).header("Authorization", auth))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"yearsExperience must be a whole number of years\"}"));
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
        submitsWithLicence("257/CCHN-D-SYT-TV", "257/CCHN-D-SYT-TV");
    }

    @Test
    void applicationAcceptsBothLicenceFormatsWithSpacesAndLowerCase() throws Exception {
        submitsWithLicence("0897/CCHN-D-SYT-HB", "0897/CCHN-D-SYT-HB");
        submitsWithLicence("16/HNA-CCHND", "16/HNA-CCHND");
        submitsWithLicence(" 257 / cchn-d-syt-tv ", "257/CCHN-D-SYT-TV");
        submitsWithLicence("16 / hna-cchnd", "16/HNA-CCHND");
    }

    @Test
    void applicationRefusesWrongLicenceNumbersBeforeTouchingSupabase() throws Exception {
        String auth = signedIn();
        for (String bad : List.of("04-1198/HCM-CCHN", "257/CCHN-D-SGD-TV", "16/HNA-CCHN", "1234567/HNA-CCHND")) {
            Map<String, String[]> params = validParams();
            params.put("licenceNumber", new String[]{bad});
            mvc.perform(application(params, validFiles()).header("Authorization", auth))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value(LICENCE_INVALID));
        }
        verifyNoInteractions(supabase);
    }

    @Test
    void applicationIgnoresALicenceYearSentByTheClient() throws Exception {
        MockRestServiceServer server = supabaseServer();
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        // fix #3: số CCHN chưa thuộc người khác (hồ sơ + hồ sơ hành nghề), đọc bằng service_role.
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET)).andExpect(requestTo(containsString("licence_number=eq.")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(ExpectedCount.times(5), requestTo(startsWith(DB + "/storage/v1/object/pharmacist-docs/" + ME + "/")))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.POST))
                // Suy ra từ licenceIssuedOn, không lấy từ licenceYear của client.
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.licence_year").value(2019))
                .andRespond(withSuccess("{\"id\":\"app-1\",\"status\":\"PENDING\"}", MediaType.APPLICATION_JSON));
        Map<String, String[]> params = validParams();
        params.put("licenceYear", new String[]{"2005"});
        mvc.perform(application(params, validFiles()).header("Authorization", signedIn()))
                .andExpect(status().isCreated());
        server.verify();
    }

    private void submitsWithLicence(String input, String stored) throws Exception {
        MockRestServiceServer server = supabaseServer();
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        // fix #3: số CCHN chưa thuộc người khác (hồ sơ + hồ sơ hành nghề), đọc bằng service_role.
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET)).andExpect(requestTo(containsString("licence_number=eq.")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        for (String slug : List.of("cchn-", "cccd-0-", "cccd-1-", "chan-dung-", "chung-chi-0-", "pharmacy-logo-")) {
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
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.licence_number").value(stored))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.licence_issued_on").value("2019-05-20"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.licence_year").value(2019))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.specialties.length()").value(2))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.certificate_path").value(startsWith(ME + "/cchn-")))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.id_document_paths.length()").value(2))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.portrait_path").value(startsWith(ME + "/chan-dung-")))
                .andRespond(withSuccess("{\"id\":\"app-1\",\"status\":\"PENDING\"}", MediaType.APPLICATION_JSON));

        List<MockMultipartFile> files = validFiles();
        files.add(new MockMultipartFile("extraCertificateFiles", "cc.pdf", "application/pdf",
                "%PDF-1.7".getBytes(StandardCharsets.US_ASCII)));
        Map<String, String[]> params = validParams();
        params.put("licenceNumber", new String[]{input});
        mvc.perform(application(params, files).header("Authorization", signedIn()))
                .andExpect(status().isCreated())
                .andExpect(content().json("{\"applicationId\":\"app-1\",\"status\":\"PENDING\"}", true));
        server.verify();
    }

    // fix #4: Admin yêu cầu bổ sung → nộp lại cả form với tệp mới: cập nhật đúng hồ sơ đó về PENDING, xoá tệp cũ.
    @Test
    void resubmittingAfterChangesRequestedUpdatesThatApplicationAndDropsOldFiles() throws Exception {
        MockRestServiceServer server = supabaseServer();
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(requestTo(containsString("status=neq.REJECTED")))
                .andRespond(withSuccess("""
                        [{"id":"app-old","status":"CHANGES_REQUESTED","certificate_path":"%s/cchn-1.pdf",
                          "id_document_paths":["%s/cccd-0-1.jpg"],"portrait_path":"%s/chan-dung-1.jpg",
                          "extra_certificate_paths":[]}]""".formatted(ME, ME, ME), MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET)).andExpect(requestTo(containsString("licence_number=eq.")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(ExpectedCount.times(5), requestTo(startsWith(DB + "/storage/v1/object/pharmacist-docs/" + ME + "/")))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"Key\":\"k\"}", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(requestTo(containsString("id=eq.app-old")))
                .andExpect(requestTo(containsString("status=eq.CHANGES_REQUESTED")))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.status").value("PENDING"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.user_id").doesNotExist())
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.certificate_path").value(startsWith(ME + "/cchn-")))
                .andRespond(withSuccess("[{\"id\":\"app-old\",\"status\":\"PENDING\"}]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/storage/v1/object/pharmacist-docs")))
                .andExpect(method(HttpMethod.DELETE))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.prefixes.length()").value(3))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(application(validParams(), validFiles()).header("Authorization", signedIn()))
                .andExpect(status().isCreated())
                .andExpect(content().json("{\"applicationId\":\"app-old\",\"status\":\"PENDING\"}", true));
        server.verify();
    }

    // -------------------------------------------------------------------------
    // Chi tiết dược sĩ: CCHN không có hạn

    @Test
    void pharmacistDetailHasIssuedOnAndOnlyNonCchnCredentialsCanExpire() throws Exception {
        MockRestServiceServer server = adminServer(true);
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(requestTo(containsString("user_id=eq." + ME)))
                .andRespond(withSuccess("""
                        [{"user_id":"%s","licence_number":"257/CCHN-D-SYT-TV","licence_issued_on":"2019-05-20",
                          "licence_expires_on":"2020-01-01","is_clinical_reviewer":null,
                          "users":{"id":"%s","full_name":"A"},"pharmacist_applications":[]}]""".formatted(ME, ME),
                        MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_credentials")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(requestTo(containsString("user_id=eq." + ME)))
                .andRespond(withSuccess("""
                        [{"id":"c1","kind":"CCHN","reference":"257/CCHN-D-SYT-TV","issued_on":"2019-05-20","expires_on":"2020-01-01","verified":true},
                         {"id":"c2","kind":"CME","title":"CME 2024","issued_on":"2024-01-01","expires_on":"2025-01-01","verified":true},
                         {"id":"c3","kind":"CME","title":"CME 2026","issued_on":"2026-01-01","expires_on":"2099-01-01","verified":true}]""",
                        MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/pharmacists/" + ME).header("Authorization", signedInAsAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.licence_expired").doesNotExist())
                .andExpect(jsonPath("$.licence_expires_on").doesNotExist())
                .andExpect(jsonPath("$.licence_issued_on").value("2019-05-20"))
                .andExpect(jsonPath("$.licence_number").value("257/CCHN-D-SYT-TV"))
                .andExpect(jsonPath("$.is_clinical_reviewer").value(false))
                .andExpect(jsonPath("$.pharmacist_credentials[0].kind").value("CCHN"))
                .andExpect(jsonPath("$.pharmacist_credentials[0].expired").value(false))
                .andExpect(jsonPath("$.pharmacist_credentials[0].issued_on").value("2019-05-20"))
                .andExpect(jsonPath("$.pharmacist_credentials[1].expired").value(true))
                .andExpect(jsonPath("$.pharmacist_credentials[2].expired").value(false));
        server.verify();
    }

    @Test
    void pharmacistDetailForAnOldProfileReturnsANullIssuedOn() throws Exception {
        MockRestServiceServer server = adminServer(true);
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andRespond(withSuccess("[{\"user_id\":\"" + ME + "\",\"licence_number\":\"16/HNA-CCHND\"}]",
                        MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_credentials")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/pharmacists/" + ME).header("Authorization", signedInAsAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.licence_issued_on").isEmpty())
                .andExpect(jsonPath("$.licence_expired").doesNotExist());
        server.verify();
    }

    @Test
    void pharmacistListNoLongerReadsLicenceExpiresOn() throws Exception {
        MockRestServiceServer server = adminServer(true);
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(requestTo(containsString("licence_issued_on")))
                .andExpect(requestTo(org.hamcrest.Matchers.not(containsString("licence_expires_on"))))
                .andRespond(withSuccess("[{\"user_id\":\"" + ME + "\",\"licence_issued_on\":\"2019-05-20\",\"on_duty\":true}]",
                        MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/pharmacists").header("Authorization", signedInAsAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].licence_issued_on").value("2019-05-20"))
                .andExpect(jsonPath("$.data[0].licence_expired").doesNotExist());
        server.verify();
    }

    @Test
    void aRaceLostToTheUniqueIndexRemovesTheUploadsAndAnswers409() throws Exception {
        MockRestServiceServer server = supabaseServer();
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        // fix #3: số CCHN chưa thuộc người khác (hồ sơ + hồ sơ hành nghề), đọc bằng service_role.
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET)).andExpect(requestTo(containsString("licence_number=eq.")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        for (int i = 0; i < 5; i++) {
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
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.prefixes.length()").value(5))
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

    @Test
    void getPharmacistsFiltersByClinicalReviewerAndSuspendedWithFlatFields() throws Exception {
        MockRestServiceServer server = adminServer(true);
        String activeReviewer = "11111111-1111-4111-8111-111111111111";
        String suspendedReviewer = "22222222-2222-4222-8222-222222222222";
        String regularPharmacist = "33333333-3333-4333-8333-333333333333";

        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {
                            "user_id": "%s",
                            "suspended": false,
                            "is_clinical_reviewer": true,
                            "specialties": ["Nội khoa"],
                            "users": {"full_name": "DS. Kiểm Duyệt", "email": "rev@test.vn", "phone": "0901111111"}
                          },
                          {
                            "user_id": "%s",
                            "suspended": true,
                            "is_clinical_reviewer": true,
                            "specialties": ["Nhi khoa"],
                            "users": {"full_name": "DS. Bị Khóa", "email": "susp@test.vn", "phone": "0902222222"}
                          },
                          {
                            "user_id": "%s",
                            "suspended": false,
                            "is_clinical_reviewer": false,
                            "specialties": ["Da liễu"],
                            "users": {"full_name": "DS. Thường", "email": "reg@test.vn", "phone": "0903333333"}
                          }
                        ]
                        """.formatted(activeReviewer, suspendedReviewer, regularPharmacist), MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/pharmacists")
                        .param("is_clinical_reviewer", "true")
                        .param("suspended", "false")
                        .header("Authorization", signedInAsAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(activeReviewer))
                .andExpect(jsonPath("$.data[0].full_name").value("DS. Kiểm Duyệt"))
                .andExpect(jsonPath("$.data[0].email").value("rev@test.vn"))
                .andExpect(jsonPath("$.data[0].phone").value("0901111111"))
                .andExpect(jsonPath("$.data[0].specialties[0]").value("Nội khoa"))
                .andExpect(jsonPath("$.data[0].is_clinical_reviewer").value(true))
                .andExpect(jsonPath("$.data[0].suspended").value(false));
        server.verify();
    }
}
