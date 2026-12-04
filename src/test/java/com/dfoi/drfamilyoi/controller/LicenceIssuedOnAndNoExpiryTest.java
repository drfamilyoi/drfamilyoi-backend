package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.service.ApplicationPrecheckService;
import com.dfoi.drfamilyoi.common.LicenceRules;
import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.service.DashboardService;
import com.dfoi.drfamilyoi.service.OperationsAttentionService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Bộ test chuyên biệt cho ticket:
 * "[DB] Store full CCHN issue date (licence_issued_on) and stop treating CCHN as expiring".
 *
 * Kiểm tra toàn diện:
 *  1. Quy tắc số CCHN (LicenceRules) & ngày cấp (licence_issued_on).
 *  2. POST /api/v1/pharmacist-applications (bắt buộc licenceIssuedOn, chặn ngày tương lai / trước 1990,
 *     chuẩn hóa số CCHN 2 mẫu, tự suy licence_year từ licenceIssuedOn, phớt lờ licenceYear từ client).
 *  3. GET /admin/pharmacists/{id} (bỏ licence_expired & licence_expires_on, trả licence_issued_on,
 *     dòng CCHN luôn expired=false, CME quá hạn có expired=true).
 *  4. GET /admin/pharmacists & GET /admin/pharmacist-applications & POST /admin/pharmacists/{id}/activate.
 *  5. GET /admin/dashboard (needsAttention.EXPIRED_LICENCES đếm credential kind!=CCHN quá hạn,
 *     tuyệt đối không còn truy vấn licence_expires_on).
 */
@WebMvcTest({PharmacistController.class, DashboardController.class})
@Import({SecurityConfig.class, PharmacistService.class, DashboardService.class, OperationsAttentionService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "supabase.secret-key=sb_secret_test"
})
class LicenceIssuedOnAndNoExpiryTest {

    static final String ME = "6c8f1d4e-6b2a-4a1e-9f3c-2b7d5e8a1c04";
    static final String DB = "https://example.supabase.co";
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10};
    static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A};

    @Autowired
    MockMvc mvc;

    @Autowired
    DashboardService dashboardService;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    ApplicationPrecheckService prechecks;

    private String signedInAsUser() {
        when(jwtDecoder.decode("user-token")).thenReturn(Jwt.withTokenValue("user-token").header("alg", "ES256")
                .subject(ME).claim("aud", "authenticated").claim("email", "khoa@drfamilyoi.vn").build());
        return "Bearer user-token";
    }

    private String signedInAsAdmin() {
        when(jwtDecoder.decode("admin-token")).thenReturn(Jwt.withTokenValue("admin-token").header("alg", "ES256")
                .subject(ME).claim("aud", "authenticated").claim("app_metadata", Map.of("role", "ADMIN")).build());
        return "Bearer admin-token";
    }

    private MockRestServiceServer bindSupabase(boolean stubAdminRoleCheck) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties(DB, "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        Mockito.doAnswer(inv -> real.asUser(inv.getArgument(0))).when(supabase).asUser(any());
        Mockito.doAnswer(inv -> real.asAdmin()).when(supabase).asAdmin();
        dashboardService.setExecutor(Runnable::run);

        if (stubAdminRoleCheck) {
            server.expect(ExpectedCount.manyTimes(), requestTo(org.hamcrest.Matchers.allOf(
                            startsWith(DB + "/rest/v1/users?"),
                            containsString("id=eq." + ME),
                            containsString("select=role"))))
                    .andRespond(withSuccess("[{\"role\":\"ADMIN\"}]", MediaType.APPLICATION_JSON));
        }
        return server;
    }

    private static Map<String, String[]> validFormParams() {
        Map<String, String[]> p = new LinkedHashMap<>();
        p.put("certificateName", new String[]{"DS. Trần Minh Khoa"});
        p.put("licenceNumber", new String[]{"257/CCHN-D-SYT-TV"});
        p.put("licenceIssuer", new String[]{"Sở Y tế Trà Vinh"});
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
        f.add(new MockMultipartFile("idDocumentFiles", "cccd.png", "image/png", PNG));
        f.add(new MockMultipartFile("idDocumentFiles", "cccd-sau.png", "image/png", PNG));
        f.add(new MockMultipartFile("portraitPhoto", "portrait.jpg", "image/jpeg", JPEG));
        f.add(new MockMultipartFile("pharmacyLogo", "logo.png", "image/png", PNG));
        return f;
    }

    private MockMultipartHttpServletRequestBuilder multipartApplication(Map<String, String[]> params) {
        MockMultipartHttpServletRequestBuilder req = multipart("/api/v1/pharmacist-applications");
        validFiles().forEach(req::file);
        params.forEach(req::param);
        return req;
    }

    // =========================================================================
    // 1. KIỂM TRA HẰNG SỐ REGEX CCHN & NORMALIZE (LicenceRules)
    // =========================================================================

    @ParameterizedTest
    @CsvSource({
            "'257/CCHN-D-SYT-TV',       '257/CCHN-D-SYT-TV'",
            "'0897/CCHN-D-SYT-HB',      '0897/CCHN-D-SYT-HB'",
            "'12/CCHN-D-BYT-HN',        '12/CCHN-D-BYT-HN'",
            "'16/HNA-CCHND',            '16/HNA-CCHND'",
            "'1234/ĐNA-CCHND',          '1234/ĐNA-CCHND'",
            "' 257 / cchn-d-syt-tv ',   '257/CCHN-D-SYT-TV'",
            "' 0897 / cchn-d-syt-hb ',  '0897/CCHN-D-SYT-HB'",
            "' 16 / hna - cchnd ',      '16/HNA-CCHND'",
            "'99/đna-cchnd',            '99/ĐNA-CCHND'"
    })
    @DisplayName("Regex CCHN chấp nhận đúng cả 2 định dạng (SYT/BYT và <Tỉnh>-CCHND), kể cả chữ thường và khoảng trắng")
    void cchnRegexAcceptsAndNormalizesValidFormats(String rawInput, String expectedNormalized) {
        assertTrue(LicenceRules.isValidLicenceNumber(rawInput));
        assertEquals(expectedNormalized, LicenceRules.normalizeLicenceNumber(rawInput));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "1198",
            "04-1198/HCM-CCHN",
            "1234567/CCHN-D-SYT-TV",
            "257/CCHN-D-SGD-TV",
            "257/CCHN-D-SYT-ABCDE",
            "16/H-CCHND",
            "16/ABCDE-CCHND",
            "16/HNA-CCHN"
    })
    @DisplayName("Regex CCHN từ chối các định dạng sai")
    void cchnRegexRejectsInvalidFormats(String badInput) {
        assertFalse(LicenceRules.isValidLicenceNumber(badInput));
    }

    // =========================================================================
    // 2. API NỘP ĐƠN: POST /api/v1/pharmacist-applications
    // =========================================================================

    @Test
    @DisplayName("Nộp đơn: từ chối 400 khi thiếu licenceIssuedOn, sai định dạng, trước 1990-01-01 hoặc ở tương lai (giờ VN)")
    void submitApplicationRejectsInvalidLicenceIssuedOn() throws Exception {
        String auth = signedInAsUser();
        LocalDate tomorrowVn = LocalDate.now(LicenceRules.VN_ZONE).plusDays(1);

        Map<String, String> invalidDates = new LinkedHashMap<>();
        invalidDates.put("", "licenceIssuedOn is required (yyyy-MM-dd)");
        invalidDates.put("   ", "licenceIssuedOn is required (yyyy-MM-dd)");
        invalidDates.put("20-05-2019", "licenceIssuedOn must be a date in yyyy-MM-dd format");
        invalidDates.put("1989-12-31", "licenceIssuedOn cannot be before 1990-01-01");
        invalidDates.put(tomorrowVn.toString(), "licenceIssuedOn cannot be in the future");

        for (var entry : invalidDates.entrySet()) {
            Map<String, String[]> params = validFormParams();
            params.put("licenceIssuedOn", new String[]{entry.getKey()});

            mvc.perform(multipartApplication(params).header("Authorization", auth))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value(entry.getValue()));
        }

        // Trường hợp hoàn toàn không gửi param licenceIssuedOn
        Map<String, String[]> missingParams = validFormParams();
        missingParams.remove("licenceIssuedOn");
        mvc.perform(multipartApplication(missingParams).header("Authorization", auth))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("licenceIssuedOn is required (yyyy-MM-dd)"));

        verifyNoInteractions(supabase);
    }

    @Test
    @DisplayName("Nộp đơn: chấp nhận cả 2 mẫu số CCHN (có khoảng trắng + chữ thường), lưu licence_issued_on và tự suy licence_year")
    void submitApplicationStoresIssuedOnAndDerivedYearAndIgnoresClientLicenceYear() throws Exception {
        String[][] cases = {
                {" 257 / cchn-d-syt-tv ", "257/CCHN-D-SYT-TV", "2019-05-20", "2019"},
                {"0897/CCHN-D-SYT-HB", "0897/CCHN-D-SYT-HB", "1990-01-01", "1990"},
                {" 16 / hna-cchnd ", "16/HNA-CCHND", LocalDate.now(LicenceRules.VN_ZONE).toString(),
                        String.valueOf(LocalDate.now(LicenceRules.VN_ZONE).getYear())}
        };

        for (String[] c : cases) {
            MockRestServiceServer server = bindSupabase(false);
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
                    .andExpect(method(HttpMethod.POST))
                    .andRespond(withSuccess("{\"Key\":\"k\"}", MediaType.APPLICATION_JSON));
            server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(MockRestRequestMatchers.jsonPath("$.licence_number").value(c[1]))
                    .andExpect(MockRestRequestMatchers.jsonPath("$.licence_issued_on").value(c[2]))
                    .andExpect(MockRestRequestMatchers.jsonPath("$.licence_year").value(Integer.parseInt(c[3])))
                    .andRespond(withSuccess("{\"id\":\"app-1\",\"status\":\"PENDING\"}", MediaType.APPLICATION_JSON));

            Map<String, String[]> params = validFormParams();
            params.put("licenceNumber", new String[]{c[0]});
            params.put("licenceIssuedOn", new String[]{c[2]});
            // Dù client cố tình gửi licenceYear=1999 thì backend vẫn phải phớt lờ và suy từ licenceIssuedOn
            params.put("licenceYear", new String[]{"1999"});
            // Ca cấp hôm nay chỉ khai được 0 năm (fix #3: số năm ≤ số năm kể từ ngày cấp).
            params.put("yearsExperience", new String[]{"0"});

            mvc.perform(multipartApplication(params).header("Authorization", signedInAsUser()))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.applicationId").value("app-1"))
                    .andExpect(jsonPath("$.status").value("PENDING"));

            server.verify();
        }
    }

    // =========================================================================
    // 3. CHI TIẾT DƯỢC SĨ: GET /admin/pharmacists/{id}
    // =========================================================================

    @Test
    @DisplayName("getPharmacistDetail: bỏ licence_expired & licence_expires_on, trả licence_issued_on, CCHN luôn expired=false, CME quá hạn có expired=true")
    void getPharmacistDetailNeverMarksCchnAsExpiredAndReturnsIssuedOn() throws Exception {
        MockRestServiceServer server = bindSupabase(true);

        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(requestTo(containsString("user_id=eq." + ME)))
                .andRespond(withSuccess("""
                        [{
                          "user_id": "%s",
                          "licence_number": "257/CCHN-D-SYT-TV",
                          "licence_issued_on": "2019-05-20",
                          "licence_expires_on": "2020-01-01",
                          "suspended": false,
                          "is_clinical_reviewer": true,
                          "users": {"id": "%s", "full_name": "DS. Trần Minh Khoa"},
                          "pharmacist_applications": []
                        }]""".formatted(ME, ME), MediaType.APPLICATION_JSON));

        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_credentials")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {"id":"cred-cchn","kind":"CCHN","title":"Chứng chỉ hành nghề","reference":"257/CCHN-D-SYT-TV","issued_on":"2019-05-20","expires_on":"2020-01-01","verified":true},
                          {"id":"cred-cme-expired","kind":"CME","title":"CME Dược lâm sàng 2023","issued_on":"2023-01-01","expires_on":"2024-01-01","verified":true},
                          {"id":"cred-cme-valid","kind":"CME","title":"CME Dược lâm sàng 2026","issued_on":"2026-01-01","expires_on":"2099-12-31","verified":true}
                        ]""", MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/pharmacists/" + ME).header("Authorization", signedInAsAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.licence_expired").doesNotExist())
                .andExpect(jsonPath("$.licence_expires_on").doesNotExist())
                .andExpect(jsonPath("$.licence_issued_on").value("2019-05-20"))
                .andExpect(jsonPath("$.licence_number").value("257/CCHN-D-SYT-TV"))
                // Dòng CCHN: dù dữ liệu cũ có expires_on=2020-01-01 thì expired vẫn phải là false
                .andExpect(jsonPath("$.pharmacist_credentials[0].kind").value("CCHN"))
                .andExpect(jsonPath("$.pharmacist_credentials[0].issued_on").value("2019-05-20"))
                .andExpect(jsonPath("$.pharmacist_credentials[0].expired").value(false))
                // Dòng CME quá hạn: expired = true
                .andExpect(jsonPath("$.pharmacist_credentials[1].kind").value("CME"))
                .andExpect(jsonPath("$.pharmacist_credentials[1].expired").value(true))
                // Dòng CME còn hạn: expired = false
                .andExpect(jsonPath("$.pharmacist_credentials[2].kind").value("CME"))
                .andExpect(jsonPath("$.pharmacist_credentials[2].expired").value(false));

        server.verify();
    }

    // =========================================================================
    // 4. DANH SÁCH ĐƠN, DANH SÁCH DƯỢC SĨ & KÍCH HOẠT LẠI
    // =========================================================================

    @Test
    @DisplayName("getApplications: suy licence_year từ licence_issued_on khi có, giữ nguyên licence_year cho đơn cũ (licence_issued_on=null)")
    void getApplicationsDerivesLicenceYearFromIssuedOnOrKeepsLegacyYear() throws Exception {
        MockRestServiceServer server = bindSupabase(true);

        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(requestTo(containsString("licence_issued_on")))
                .andRespond(withSuccess("""
                        [
                          {"id":"app-new","licence_number":"257/CCHN-D-SYT-TV","licence_issued_on":"2021-08-15","licence_year":null},
                          {"id":"app-legacy","licence_number":"16/HNA-CCHND","licence_issued_on":null,"licence_year":2018}
                        ]""", MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/pharmacist-applications").header("Authorization", signedInAsAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("app-new"))
                .andExpect(jsonPath("$[0].licence_issued_on").value("2021-08-15"))
                .andExpect(jsonPath("$[0].licence_year").value(2021))
                .andExpect(jsonPath("$[1].id").value("app-legacy"))
                .andExpect(jsonPath("$[1].licence_issued_on").isEmpty())
                .andExpect(jsonPath("$[1].licence_year").value(2018));

        server.verify();
    }

    @Test
    void applicationLinkedFromDashboardLoadsById() throws Exception {
        MockRestServiceServer server = bindSupabase(true);
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(requestTo(containsString("id=eq." + ME)))
                .andRespond(withSuccess("""
                        [{"id":"%s","status":"PENDING","licence_issued_on":"2021-08-15"}]
                        """.formatted(ME), MediaType.APPLICATION_JSON));
        mvc.perform(get("/admin/pharmacist-applications/" + ME).header("Authorization", signedInAsAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(ME))
                .andExpect(jsonPath("$.licence_year").value(2021));
        server.verify();
    }

    @Test
    @DisplayName("activatePharmacist: đồng bộ issued_on của CCHN sang profile.licence_issued_on, không ghi licence_expires_on")
    void activatePharmacistSyncsIssuedOnAndNeverTouchesLicenceExpiresOn() throws Exception {
        MockRestServiceServer server = bindSupabase(true);

        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_credentials")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id":"cred-1","kind":"CCHN","reference":"0897/CCHN-D-SYT-HB","issuer":"Sở Y tế Hòa Bình","issued_on":"2020-03-10","verified":false}]
                        """, MediaType.APPLICATION_JSON));

        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_credentials")))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles")))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(MockRestRequestMatchers.jsonPath("$.suspended").value(false))
                .andExpect(MockRestRequestMatchers.jsonPath("$.licence_number").value("0897/CCHN-D-SYT-HB"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.licence_issuer").value("Sở Y tế Hòa Bình"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.licence_issued_on").value("2020-03-10"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.licence_expires_on").doesNotExist())
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/pharmacists/" + ME + "/activate")
                        .header("Authorization", signedInAsAdmin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"licence_expires_on\":\"2030-01-01\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVATED"));

        server.verify();
    }

    // =========================================================================
    // 5. DASHBOARD: GET /admin/dashboard (không còn đọc licence_expires_on)
    // =========================================================================

    @Test
    @DisplayName("Dashboard: needsAttention.EXPIRED_LICENCES truy vấn pharmacist_credentials (kind!=CCHN, expires_on<today), không đọc licence_expires_on")
    void dashboardCountsExpiredNonCchnCredentialsAndNeverQueriesLicenceExpiresOn() throws Exception {
        dashboardService.setClock(Clock.fixed(Instant.parse("2026-11-10T03:00:00Z"), LicenceRules.VN_ZONE));
        MockRestServiceServer server = bindSupabase(true);

        // Cards: patients, pharmacists, sessions, payments
        server.expect(ExpectedCount.times(2), requestTo(startsWith(DB + "/rest/v1/users?")))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));
        server.expect(ExpectedCount.times(2), requestTo(startsWith(DB + "/rest/v1/pharmacist_profiles?")))
                .andExpect(method(HttpMethod.HEAD))
                .andExpect(requestTo(not(containsString("licence_expires_on"))))
                .andRespond(withSuccess().header("Content-Range", "*/0"));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/consultation_sessions?select=created_at")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/consultation_sessions?select=id")))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));
        server.expect(ExpectedCount.times(2), requestTo(startsWith(DB + "/rest/v1/payments?")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // 4 nhóm đầu của needsAttention
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications?")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/reports?")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));

        // Nhóm thứ 5: EXPIRED_LICENCES phải gọi pharmacist_credentials với kind=neq.CCHN & expires_on=lt.2026-11-10
        server.expect(once(), requestTo(org.hamcrest.Matchers.allOf(
                        startsWith(DB + "/rest/v1/pharmacist_credentials?"),
                        containsString("kind=neq.CCHN"),
                        containsString("expires_on=lt.2026-11-10"),
                        not(containsString("licence_expires_on")))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id":"cme-1","user_id":"%s","kind":"CME","title":"Chứng chỉ CME 2024","expires_on":"2026-11-01","created_at":"2024-11-01T00:00:00Z"}]
                        """.formatted(ME), MediaType.APPLICATION_JSON).header("Content-Range", "0-0/1"));

        mvc.perform(get("/admin/dashboard").header("Authorization", signedInAsAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.needsAttention", hasSize(3)))
                .andExpect(jsonPath("$.needsAttention[2].type", is("EXPIRED_LICENCES")))
                .andExpect(jsonPath("$.needsAttention[2].count", is(1)))
                .andExpect(jsonPath("$.needsAttention[2].items[0].id", is(ME)))
                .andExpect(jsonPath("$.needsAttention[2].items[0].label", is("Chứng chỉ CME 2024 (hết hạn 2026-11-01)")));

        server.verify();
    }

    @Test
    @DisplayName("fix #3: số năm hành nghề vượt số năm kể từ ngày cấp → 400, không chạm Supabase")
    void yearsExperienceBeyondIssueDateIsRejected() throws Exception {
        Map<String, String[]> params = validFormParams();
        LocalDate issued = LocalDate.now(LicenceRules.VN_ZONE).minusYears(6);
        params.put("licenceIssuedOn", new String[]{issued.toString()});
        params.put("yearsExperience", new String[]{"10"});
        mvc.perform(multipartApplication(params).header("Authorization", signedInAsUser()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(
                        "Số năm hành nghề không thể vượt quá số năm kể từ ngày cấp CCHN (tối đa 6 năm)."));
        verifyNoInteractions(supabase);
    }

    @Test
    @DisplayName("fix #3: số CCHN đã thuộc người khác → 409, không tải tệp nào lên")
    void licenceNumberTakenByAnotherAccountIs409() throws Exception {
        MockRestServiceServer server = bindSupabase(false);
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET)).andExpect(requestTo(containsString("licence_number=eq.")))
                .andRespond(withSuccess("[{\"user_id\":\"someone-else\"}]", MediaType.APPLICATION_JSON));
        mvc.perform(multipartApplication(validFormParams()).header("Authorization", signedInAsUser()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("Số CCHN này đã được đăng ký bởi tài khoản khác."));
        server.verify();
    }

    @Test
    @DisplayName("fix #3: số TEST-0001 luôn được nhận, không kiểm trùng")
    void testLicenceNumberSkipsDuplicateCheck() throws Exception {
        MockRestServiceServer server = bindSupabase(false);
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(ExpectedCount.times(5), requestTo(startsWith(DB + "/storage/v1/object/pharmacist-docs/" + ME + "/")))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"Key\":\"k\"}", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(DB + "/rest/v1/pharmacist_applications")))
                .andExpect(method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.jsonPath("$.licence_number").value("TEST-0001"))
                .andRespond(withSuccess("{\"id\":\"app-1\",\"status\":\"PENDING\"}", MediaType.APPLICATION_JSON));
        Map<String, String[]> params = validFormParams();
        params.put("licenceNumber", new String[]{"test-0001"});
        mvc.perform(multipartApplication(params).header("Authorization", signedInAsUser()))
                .andExpect(status().isCreated());
        server.verify();
    }
}
