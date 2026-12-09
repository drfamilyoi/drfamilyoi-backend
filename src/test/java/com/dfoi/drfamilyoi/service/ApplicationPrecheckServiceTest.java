package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.ai.AiProperties;
import com.dfoi.drfamilyoi.ai.ApplicationOcrPrompt;
import com.dfoi.drfamilyoi.ai.GeminiClient;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** DFOI-336: the job end to end over a scripted PostgREST + Storage and a mocked Gemini. */
class ApplicationPrecheckServiceTest {
    private final HanoiCertificateLookup hanoi = mock(HanoiCertificateLookup.class);
    private final HcmCertificateLookup hcm = mock(HcmCertificateLookup.class);

    static final String DB = "https://example.supabase.co";
    static final String APP = "11111111-1111-4111-8111-111111111111";
    static final String UID = "22222222-2222-4222-8222-222222222222";
    static final ObjectMapper JSON = JsonMapper.builder().build();

    static final String APP2 = "33333333-3333-4333-8333-333333333333";
    static final String ROW = """
            [{"id":"%s","status":"PENDING","certificate_name":"Trần Minh Khoa","licence_number":"257/CCHN-D-SYT-ĐNA",
              "licence_issuer":"Sở Y tế Đà Nẵng","licence_issued_on":"2019-05-20","licence_year":2019,
              "precheck_claimed_at":"2026-12-09T01:02:03.123456+00:00",
              "certificate_path":"%s/cchn-1.png","id_document_paths":["%s/cccd-0-1.png","%s/cccd-1-1.png"],
              "portrait_path":"%s/chan-dung-1.png","extra_certificate_paths":[]}]
            """.formatted(APP, UID, UID, UID, UID);
    static final String CCHN = """
            {"isLicence":true,"issuer":"SỞ Y TẾ THÀNH PHỐ ĐÀ NẴNG","licenceNumber":"257/CCHN-D-SYT-ĐNA",
             "fullName":"TRẦN MINH KHOA","dateOfBirth":"1990-01-02","idNumber":"048090000123","issuedOn":"2019-05-20",
             "degree":"Dược sĩ đại học","scope":"Nhà thuốc"}""";
    static final String CCCD = """
            {"isIdCard":true,"idNumber":"048090000123","fullName":"TRẦN MINH KHOA","dateOfBirth":"1990-01-02"}""";

    final GeminiClient gemini = mock(GeminiClient.class);
    MockRestServiceServer server;
    ApplicationPrecheckService service;
    byte[] photo;

    @BeforeEach
    void setUp() throws IOException {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients supabase = new SupabaseClients(
                new SupabaseProperties(DB, "sb_publishable_test", "sb_secret_test"), builder, JSON);
        service = new ApplicationPrecheckService(supabase, gemini, new AiProperties("key", "m", null, null, null), JSON, hanoi, hcm);
        photo = ApplicationPrecheckTest.png(800, 800);
    }

    private void claims(String body) {
        server.expect(requestTo(DB + "/rest/v1/rpc/claim_application_prechecks"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private void file(String name) {
        server.expect(requestTo(DB + "/storage/v1/object/pharmacist-docs/" + UID + "/" + name))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(photo, MediaType.IMAGE_PNG));
    }

    private void saves(String status, String answer) {
        saves(APP, status, answer);
    }

    private void saves(String app, String status, String answer) {
        server.expect(requestTo(containsString(DB + "/rest/v1/pharmacist_applications?id=eq." + app)))
                .andExpect(requestTo(containsString("precheck_status=eq.RUNNING")))
                .andExpect(requestTo(containsString("precheck_claimed_at=eq.2026-12-09T01:02:03.123456Z")))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.precheck_status").value(status))
                .andExpect(jsonPath("$.precheck_detail.checks[?(@.key == 'size')]").isEmpty())
                .andExpect(jsonPath("$.precheck_detail.checks[?(@.key == 'ocr')]").isEmpty())
                .andRespond(withSuccess(answer, MediaType.APPLICATION_JSON));
    }

    @Test
    void registryMissIsSavedForAdminReview() {
        claims(ROW.replace("Sở Y tế Đà Nẵng", "Sở Y tế Hà Nội"));
        allFiles();
        when(hanoi.check("257/CCHN-D-SYT-ĐNA", "Trần Minh Khoa")).thenReturn(new ApplicationPrecheck.Check(
                "hanoiRegistry", "Danh mục CCHN Hà Nội", "NEEDS_REVIEW", "Chưa tìm thấy", null, null));
        server.expect(requestTo(containsString("/rest/v1/pharmacist_applications?id=eq." + APP)))
                .andExpect(jsonPath("$.precheck_status").value("NEEDS_REVIEW"))
                .andExpect(jsonPath("$.precheck_detail.checks[?(@.key == 'hanoiRegistry')]").isNotEmpty())
                .andRespond(withSuccess("[{\"id\":\"" + APP + "\"}]", MediaType.APPLICATION_JSON));
        assertEquals(1, service.runDue().needsReview());
        server.verify();
    }

    @Test
    void hcmRecordIsSavedWithThePendingApplication() {
        String number = "1234/CCHN-D-SYT-HCM";
        claims(ROW.replace("Sở Y tế Đà Nẵng", "Sở Y tế TP.HCM").replace("257/CCHN-D-SYT-ĐNA", number));
        allFiles();
        when(hcm.check(number, "Trần Minh Khoa")).thenReturn(new ApplicationPrecheck.Check(
                "hcmRegistry", "Danh mục CCHN dược TP.HCM", "PASSED", "Khớp", number, "Đang hoạt động"));
        server.expect(requestTo(containsString("/rest/v1/pharmacist_applications?id=eq." + APP)))
                .andExpect(jsonPath("$.precheck_detail.checks[?(@.key == 'hcmRegistry')].extracted").value(
                        org.hamcrest.Matchers.contains("Đang hoạt động")))
                .andRespond(withSuccess("[{\"id\":\"" + APP + "\"}]", MediaType.APPLICATION_JSON));
        assertEquals(1, service.runDue().passed());
        verify(hanoi, never()).check(anyString(), anyString());
        server.verify();
    }

    @Test
    void aGoodApplicationPasses() {
        claims(ROW);
        file("cchn-1.png");
        file("cccd-0-1.png");
        file("cccd-1-1.png");
        file("chan-dung-1.png");
        when(gemini.readImage(eq(ApplicationOcrPrompt.CCHN_SYSTEM), anyString(), eq("image/png"), any(), any())).thenReturn(CCHN);
        when(gemini.readImage(eq(ApplicationOcrPrompt.ID_SYSTEM), anyString(), eq("image/png"), any(), any())).thenReturn(CCCD);
        saves("PASSED", "[{\"id\":\"" + APP + "\"}]");

        assertEquals(new ApplicationPrecheckService.Outcome(1, 1, 0, 0, 0, 0), service.runDue());
        server.verify();
    }

    @Test
    void aMissingFileFails() {
        claims(ROW);
        file("cchn-1.png");
        file("cccd-0-1.png");
        server.expect(requestTo(DB + "/storage/v1/object/pharmacist-docs/" + UID + "/cccd-1-1.png"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"statusCode\":\"404\",\"error\":\"not_found\",\"message\":\"Object not found\"}"));
        file("chan-dung-1.png");
        when(gemini.readImage(eq(ApplicationOcrPrompt.CCHN_SYSTEM), anyString(), anyString(), any(), any())).thenReturn(CCHN);
        when(gemini.readImage(eq(ApplicationOcrPrompt.ID_SYSTEM), anyString(), anyString(), any(), any())).thenReturn(CCCD);
        saves("FAILED", "[{\"id\":\"" + APP + "\"}]");

        assertEquals(new ApplicationPrecheckService.Outcome(1, 0, 0, 1, 0, 0), service.runDue());
        server.verify();
    }

    @Test
    void geminiDownKeepsTheRemainingChecks() {
        claims(ROW);
        file("cchn-1.png");
        file("cccd-0-1.png");
        file("cccd-1-1.png");
        file("chan-dung-1.png");
        when(gemini.readImage(anyString(), anyString(), anyString(), any(), any())).thenThrow(new IllegalStateException("gemini 503"));
        saves("PASSED", "[{\"id\":\"" + APP + "\"}]");

        assertEquals(new ApplicationPrecheckService.Outcome(1, 1, 0, 0, 0, 0), service.runDue());
        server.verify();
    }

    @Test
    void aResultForAResubmittedApplicationIsDropped() {
        claims(ROW);
        file("cchn-1.png");
        file("cccd-0-1.png");
        file("cccd-1-1.png");
        file("chan-dung-1.png");
        when(gemini.readImage(eq(ApplicationOcrPrompt.CCHN_SYSTEM), anyString(), anyString(), any(), any())).thenReturn(CCHN);
        when(gemini.readImage(eq(ApplicationOcrPrompt.ID_SYSTEM), anyString(), anyString(), any(), any())).thenReturn(CCCD);
        saves("PASSED", "[]");

        assertEquals(new ApplicationPrecheckService.Outcome(1, 0, 0, 0, 1, 0), service.runDue());
        server.verify();
    }

    private void allFiles() {
        file("cchn-1.png");
        file("cccd-0-1.png");
        file("cccd-1-1.png");
        file("chan-dung-1.png");
    }

    @Test
    void noGeminiKeyKeepsTheRemainingChecks() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        service = new ApplicationPrecheckService(new SupabaseClients(
                new SupabaseProperties(DB, "sb_publishable_test", "sb_secret_test"), builder, JSON),
                gemini, new AiProperties("", "m", null, null, null), JSON, hanoi, hcm);
        claims(ROW);
        allFiles();
        saves("PASSED", "[{\"id\":\"" + APP + "\"}]");

        assertEquals(new ApplicationPrecheckService.Outcome(1, 1, 0, 0, 0, 0), service.runDue());
        server.verify();
        verify(gemini, never()).readImage(anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void anEmptyGeminiReplyKeepsTheRemainingChecks() {
        claims(ROW);
        allFiles();
        when(gemini.readImage(anyString(), anyString(), anyString(), any(), any())).thenReturn("");
        saves("PASSED", "[{\"id\":\"" + APP + "\"}]");

        assertEquals(new ApplicationPrecheckService.Outcome(1, 1, 0, 0, 0, 0), service.runDue());
        server.verify();
    }

    @Test
    void oneBrokenApplicationDoesNotStopTheOthers() {
        String one = ROW.strip().substring(1, ROW.strip().length() - 1);
        String two = "[" + one + "," + one.replace(APP, APP2) + "]";
        claims(two);
        server.expect(requestTo(DB + "/storage/v1/object/pharmacist-docs/" + UID + "/cchn-1.png"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        allFiles();
        when(gemini.readImage(eq(ApplicationOcrPrompt.CCHN_SYSTEM), anyString(), anyString(), any(), any())).thenReturn(CCHN);
        when(gemini.readImage(eq(ApplicationOcrPrompt.ID_SYSTEM), anyString(), anyString(), any(), any())).thenReturn(CCCD);
        saves(APP2, "PASSED", "[{\"id\":\"" + APP2 + "\"}]");

        assertEquals(new ApplicationPrecheckService.Outcome(2, 1, 0, 0, 0, 1), service.runDue());
        server.verify();
    }

    private void recheckClaims() {
        server.expect(requestTo(containsString(DB + "/rest/v1/pharmacist_applications?id=eq." + APP)))
                .andExpect(requestTo(containsString("status=eq.PENDING")))
                .andExpect(requestTo(containsString("precheck_status.neq.RUNNING")))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess(ROW, MediaType.APPLICATION_JSON));
    }

    @Test
    void recheckReturnsTheSavedResult() {
        recheckClaims();
        allFiles();
        when(gemini.readImage(eq(ApplicationOcrPrompt.CCHN_SYSTEM), anyString(), anyString(), any(), any())).thenReturn(CCHN);
        when(gemini.readImage(eq(ApplicationOcrPrompt.ID_SYSTEM), anyString(), anyString(), any(), any())).thenReturn(CCCD);
        saves("PASSED", "[{\"id\":\"" + APP + "\"}]");

        assertEquals("PASSED", service.recheck(APP).get("precheck_status"));
        server.verify();
    }

    @Test
    void recheckNeverShowsAResultThatWasNotSaved() {
        recheckClaims();
        allFiles();
        when(gemini.readImage(eq(ApplicationOcrPrompt.CCHN_SYSTEM), anyString(), anyString(), any(), any())).thenReturn(CCHN);
        when(gemini.readImage(eq(ApplicationOcrPrompt.ID_SYSTEM), anyString(), anyString(), any(), any())).thenReturn(CCCD);
        saves("PASSED", "[]");

        HttpError e = assertThrows(HttpError.class, () -> service.recheck(APP));
        assertEquals(HttpStatus.CONFLICT, e.getStatus());
        server.verify();
    }

    @Test
    void recheckRefusesAnApplicationThatIsNotPending() {
        server.expect(requestTo(containsString(DB + "/rest/v1/pharmacist_applications?id=eq." + APP)))
                .andExpect(requestTo(containsString("status=eq.PENDING")))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        HttpError e = assertThrows(HttpError.class, () -> service.recheck(APP));
        assertEquals(HttpStatus.CONFLICT, e.getStatus());
        verify(gemini, never()).readImage(anyString(), anyString(), anyString(), any(), any());
    }
}
