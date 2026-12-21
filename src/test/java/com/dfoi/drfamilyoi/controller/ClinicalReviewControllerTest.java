package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.service.ClinicalReviewService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ClinicalReviewController.class)
@Import({SecurityConfig.class, ClinicalReviewService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class ClinicalReviewControllerTest {

    static final String REVIEWER = "11111111-1111-1111-1111-111111111111";
    static final String TARGET_PHARMACIST = "22222222-2222-2222-2222-222222222222";
    static final String NORMAL_USER = "33333333-3333-3333-3333-333333333333";
    static final String REPORT_ID = "44444444-4444-4444-4444-444444444444";
    static final String OWN_REPORT_ID = "55555555-5555-5555-5555-555555555555";
    static final String DB = "https://example.supabase.co/rest/v1";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    PharmacistService pharmacists;

    MockRestServiceServer db;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());

        // Reviewer authorization mock
        when(pharmacists.isClinicalReviewer(REVIEWER)).thenReturn(true);
        when(pharmacists.isClinicalReviewer(NORMAL_USER)).thenReturn(false);
        when(pharmacists.isClinicalReviewer(TARGET_PHARMACIST)).thenReturn(false);
    }

    private String as(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    @Test
    void queueRefusesNonReviewer() throws Exception {
        mvc.perform(get("/api/v1/clinical-reviews").header("Authorization", as(NORMAL_USER)))
                .andExpect(status().isForbidden());
    }

    @Test
    void queueLoadsAndExcludesConflictOfInterestReports() throws Exception {
        String reportsJson = """
                [
                  {
                    "id": "%s",
                    "reference": "KN000001",
                    "topic": "CONSULTATION",
                    "reason": "Dược sĩ tư vấn sai liều",
                    "status": "OPEN",
                    "priority": "NORMAL",
                    "created_at": "2026-10-14T10:00:00Z",
                    "session": {
                      "id": "s-1",
                      "pharmacist_id": "%s"
                    }
                  },
                  {
                    "id": "%s",
                    "reference": "KN000002",
                    "topic": "CONSULTATION",
                    "reason": "Bị khiếu nại chính mình",
                    "status": "OPEN",
                    "priority": "NORMAL",
                    "created_at": "2026-10-14T09:00:00Z",
                    "session": {
                      "id": "s-2",
                      "pharmacist_id": "%s"
                    }
                  }
                ]
                """.formatted(REPORT_ID, TARGET_PHARMACIST, OWN_REPORT_ID, REVIEWER);

        db.expect(requestTo(containsString("/rest/v1/reports?topic=eq.CONSULTATION")))
                .andRespond(withSuccess(reportsJson, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // Reviewer opens queue: must only see KN000001, KN000002 (own case) is omitted!
        mvc.perform(get("/api/v1/clinical-reviews?tab=unclaimed").header("Authorization", as(REVIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tab", is("unclaimed")))
                .andExpect(jsonPath("$.total_items", is(1)))
                .andExpect(jsonPath("$.data[0].id", is(REPORT_ID)))
                .andExpect(jsonPath("$.data[0].reference", is("KN000001")));
    }

    @Test
    void getCaseDetailRefusesConflictOfInterestDirectAccess() throws Exception {
        String ownReportJson = """
                [
                  {
                    "id": "%s",
                    "reference": "KN000002",
                    "topic": "CONSULTATION",
                    "reason": "Bị khiếu nại chính mình",
                    "status": "OPEN",
                    "priority": "NORMAL",
                    "created_at": "2026-10-14T09:00:00Z",
                    "session": {
                      "id": "s-2",
                      "pharmacist_id": "%s"
                    }
                  }
                ]
                """.formatted(OWN_REPORT_ID, REVIEWER);

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + OWN_REPORT_ID)))
                .andRespond(withSuccess(ownReportJson, MediaType.APPLICATION_JSON));

        // Direct access to own case -> 403 Forbidden
        mvc.perform(get("/api/v1/clinical-reviews/" + OWN_REPORT_ID).header("Authorization", as(REVIEWER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error", containsString("Conflict of interest")));
    }

    @Test
    void getCaseDetailShowsMinimumDataAnonymized() throws Exception {
        String reportJson = """
                [
                  {
                    "id": "%s",
                    "reference": "KN000001",
                    "topic": "CONSULTATION",
                    "reason": "Dược sĩ tư vấn chưa đúng liều dùng",
                    "status": "OPEN",
                    "priority": "NORMAL",
                    "attachments": [{"id": "m-1", "content": "Tin nhắn mẫu"}],
                    "created_at": "2026-10-14T10:00:00Z",
                    "session": {
                      "id": "s-1",
                      "topic": "Tư vấn dinh dưỡng",
                      "rating": 2,
                      "feedback": "Hơi thất vọng",
                      "created_at": "2026-10-14T09:00:00Z",
                      "ended_at": "2026-10-14T09:15:00Z",
                      "pharmacist_id": "%s"
                    }
                  }
                ]
                """.formatted(REPORT_ID, TARGET_PHARMACIST);

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_ID)))
                .andRespond(withSuccess(reportJson, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_ID)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(get("/api/v1/clinical-reviews/" + REPORT_ID).header("Authorization", as(REVIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(REPORT_ID)))
                .andExpect(jsonPath("$.reference", is("KN000001")))
                .andExpect(jsonPath("$.reason", is("Dược sĩ tư vấn chưa đúng liều dùng")))
                .andExpect(jsonPath("$.attachments", hasSize(1)))
                .andExpect(jsonPath("$.session_summary.rating", is(2)))
                .andExpect(jsonPath("$.session_summary.duration_seconds", is(900)))
                .andExpect(jsonPath("$.reporter").doesNotExist()) // Patient is completely anonymized!
                .andExpect(jsonPath("$.can_claim", is(true)));
    }

    @Test
    void claimCaseSuccess() throws Exception {
        String reportJson = """
                [
                  {
                    "id": "%s",
                    "status": "OPEN",
                    "session": {
                      "pharmacist_id": "%s"
                    }
                  }
                ]
                """.formatted(REPORT_ID, TARGET_PHARMACIST);

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_ID)))
                .andRespond(withSuccess(reportJson, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_ID)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/report_assessments")))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_ID)))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        mvc.perform(post("/api/v1/clinical-reviews/" + REPORT_ID + "/claim").header("Authorization", as(REVIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("CLAIMED")))
                .andExpect(jsonPath("$.report_id", is(REPORT_ID)));
    }

    @Test
    void submitAssessmentUnsafeUpdatesPriorityToHigh() throws Exception {
        String assessmentJson = """
                [
                  {
                    "id": "ass-1",
                    "report_id": "%s",
                    "reviewer_id": "%s",
                    "status": "CLAIMED",
                    "locked_at": null
                  }
                ]
                """.formatted(REPORT_ID, REVIEWER);

        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_ID)))
                .andRespond(withSuccess(assessmentJson, MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_ID)))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        // AC5: Finding is UNSAFE -> Case priority becomes High
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_ID)))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        mvc.perform(post("/api/v1/clinical-reviews/" + REPORT_ID + "/assessment").header("Authorization", as(REVIEWER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"finding\":\"UNSAFE\",\"rationale\":\"Chỉ định thuốc chống chỉ định tuyệt đối\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status", is("COMPLETED")))
                .andExpect(jsonPath("$.finding", is("UNSAFE")));
    }

    @Test
    void submitAssessmentRefusesInvalidFinding() throws Exception {
        mvc.perform(post("/api/v1/clinical-reviews/" + REPORT_ID + "/assessment").header("Authorization", as(REVIEWER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"finding\":\"UNKNOWN_FINDING\",\"rationale\":\"Lý do\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void requestMoreInfoSuccess() throws Exception {
        String assessmentJson = """
                [
                  {
                    "id": "ass-1",
                    "report_id": "%s",
                    "reviewer_id": "%s",
                    "status": "CLAIMED",
                    "locked_at": null
                  }
                ]
                """.formatted(REPORT_ID, REVIEWER);

        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_ID)))
                .andRespond(withSuccess(assessmentJson, MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_ID)))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        mvc.perform(post("/api/v1/clinical-reviews/" + REPORT_ID + "/request-info").header("Authorization", as(REVIEWER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"notes\":\"Đề nghị Admin hỏi thêm ảnh chụp toa thuốc ban đầu\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("REQUESTED")))
                .andExpect(jsonPath("$.notes", containsString("ảnh chụp toa thuốc")));
    }

    @Test
    void conflictOfInterestEnforcedWhenSessionReturnedAsListAndStripsAttachmentPii() throws Exception {
        String ownReportWithListSession = """
                [
                  {
                    "id": "%s",
                    "reference": "KN000002",
                    "topic": "CONSULTATION",
                    "reason": "Khiếu nại chính mình dạng list embed",
                    "status": "OPEN",
                    "session": [
                      {
                        "id": "s-2",
                        "pharmacist_id": "%s"
                      }
                    ]
                  }
                ]
                """.formatted(OWN_REPORT_ID, REVIEWER);

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + OWN_REPORT_ID)))
                .andRespond(withSuccess(ownReportWithListSession, MediaType.APPLICATION_JSON));

        mvc.perform(get("/api/v1/clinical-reviews/" + OWN_REPORT_ID).header("Authorization", as(REVIEWER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error", containsString("Conflict of interest")));

        db.reset();
        String reportWithAttachmentPii = """
                [
                  {
                    "id": "%s",
                    "reference": "KN000003",
                    "topic": "CONSULTATION",
                    "reason": "Tư vấn sai",
                    "status": "OPEN",
                    "attachments": [
                      {
                        "id": "m-1",
                        "sender_id": "pat-1",
                        "sender_name": "Nguyễn Văn A",
                        "phone": "0909123456",
                        "avatar_url": "https://cdn/pat.jpg",
                        "sender_role": "PATIENT",
                        "content": "Tôi bị đau dạ dày"
                      }
                    ],
                    "session": [
                      {
                        "id": "s-3",
                        "pharmacist_id": "%s"
                      }
                    ]
                  }
                ]
                """.formatted(REPORT_ID, TARGET_PHARMACIST);

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_ID)))
                .andRespond(withSuccess(reportWithAttachmentPii, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_ID)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(get("/api/v1/clinical-reviews/" + REPORT_ID).header("Authorization", as(REVIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attachments[0].content", is("Tôi bị đau dạ dày")))
                .andExpect(jsonPath("$.attachments[0].sender_role", is("PATIENT")))
                .andExpect(jsonPath("$.attachments[0].sender_id").doesNotExist())
                .andExpect(jsonPath("$.attachments[0].sender_name").doesNotExist())
                .andExpect(jsonPath("$.attachments[0].phone").doesNotExist())
                .andExpect(jsonPath("$.attachments[0].avatar_url").doesNotExist());
    }

    @Test
    void nonClinicalReportIsRefusedAndLockedAssessmentReturns409() throws Exception {
        String paymentReportJson = """
                [
                  {
                    "id": "%s",
                    "reference": "KN000009",
                    "topic": "PAYMENT",
                    "reason": "Trừ tiền 2 lần",
                    "status": "OPEN"
                  }
                ]
                """.formatted(REPORT_ID);

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_ID)))
                .andRespond(withSuccess(paymentReportJson, MediaType.APPLICATION_JSON));

        mvc.perform(get("/api/v1/clinical-reviews/" + REPORT_ID).header("Authorization", as(REVIEWER)))
                .andExpect(status().isForbidden());

        db.reset();
        String lockedAssessmentJson = """
                [
                  {
                    "id": "ass-1",
                    "report_id": "%s",
                    "reviewer_id": "%s",
                    "status": "COMPLETED",
                    "locked_at": "2026-10-15T10:00:00Z"
                  }
                ]
                """.formatted(REPORT_ID, REVIEWER);

        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_ID)))
                .andRespond(withSuccess(lockedAssessmentJson, MediaType.APPLICATION_JSON));

        mvc.perform(post("/api/v1/clinical-reviews/" + REPORT_ID + "/assessment").header("Authorization", as(REVIEWER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"finding\":\"APPROPRIATE\",\"rationale\":\"Sửa lại sau khi khóa\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void claimRaceConditionUniqueViolationReturns409InsteadOf502() throws Exception {
        String reportJson = """
                [
                  {
                    "id": "%s",
                    "topic": "CONSULTATION",
                    "status": "OPEN",
                    "session": {
                      "pharmacist_id": "%s"
                    }
                  }
                ]
                """.formatted(REPORT_ID, TARGET_PHARMACIST);

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_ID)))
                .andRespond(withSuccess(reportJson, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_ID)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments")))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.CONFLICT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"23505\",\"message\":\"duplicate key value violates unique constraint\"}"));

        mvc.perform(post("/api/v1/clinical-reviews/" + REPORT_ID + "/claim").header("Authorization", as(REVIEWER)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error", containsString("đã được nhận bởi dược sĩ khác")));
    }

    @Test
    void assignedSafetyReportAppearsInMineTabAndDetailIsAccessibleToAssignedReviewer() throws Exception {
        String myAssessmentsJson = """
                [
                  {
                    "id": "ass-safety-1",
                    "report_id": "%s",
                    "reviewer_id": "%s",
                    "status": "CLAIMED",
                    "locked_at": null
                  }
                ]
                """.formatted(REPORT_ID, REVIEWER);
        String safetyReportJson = """
                [
                  {
                    "id": "%s",
                    "reference": "KN000099",
                    "topic": "CONSULTATION",
                    "category": "SAFETY",
                    "queue": "SAFETY",
                    "reason": "Phản ứng phụ nghiêm trọng",
                    "status": "OPEN",
                    "priority": "HIGH",
                    "created_at": "2026-11-13T10:00:00Z",
                    "target_pharmacist_id": "%s",
                    "reporter_id": "%s",
                    "session": {
                      "id": "s-99",
                      "pharmacist_id": "%s"
                    },
                    "report_assessments": [
                      {
                        "reviewer_id": "%s"
                      }
                    ]
                  }
                ]
                """.formatted(REPORT_ID, TARGET_PHARMACIST, NORMAL_USER, TARGET_PHARMACIST, REVIEWER);

        db.expect(requestTo(containsString("/rest/v1/report_assessments?reviewer_id=eq." + REVIEWER)))
                .andRespond(withSuccess(myAssessmentsJson, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/reports?id=in.(" + REPORT_ID + ")")))
                .andRespond(withSuccess(safetyReportJson, MediaType.APPLICATION_JSON));

        mvc.perform(get("/api/v1/clinical-reviews?tab=mine").header("Authorization", as(REVIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_items", is(1)))
                .andExpect(jsonPath("$.data[0].id", is(REPORT_ID)))
                .andExpect(jsonPath("$.data[0].category", is("SAFETY")))
                .andExpect(jsonPath("$.data[0].assessment_status", is("CLAIMED")));

        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_ID)))
                .andRespond(withSuccess(safetyReportJson, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_ID)))
                .andRespond(withSuccess(myAssessmentsJson, MediaType.APPLICATION_JSON));

        mvc.perform(get("/api/v1/clinical-reviews/" + REPORT_ID).header("Authorization", as(REVIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(REPORT_ID)))
                .andExpect(jsonPath("$.is_claimed_by_me", is(true)))
                .andExpect(jsonPath("$.can_assess", is(true)))
                .andExpect(jsonPath("$.reporter").doesNotExist());
    }
}
