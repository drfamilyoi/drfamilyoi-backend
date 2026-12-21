package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.service.ReportManagementService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ReportManagementController.class)
@Import({SecurityConfig.class, ReportManagementService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class ReportManagementControllerTest {

    static final String ADMIN = "00000000-0000-0000-0000-0000000000ad";
    static final String USER = "00000000-0000-0000-0000-00000000000a";
    static final String REPORT_ID = "11111111-1111-1111-1111-111111111111";
    static final String SESSION_ID = "22222222-2222-2222-2222-222222222222";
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
        when(pharmacists.isAdmin(ADMIN)).thenReturn(true);
        when(pharmacists.isAdmin(USER)).thenReturn(false);
    }

    private String as(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    @Test
    void listReportsRefusesNonAdmin() throws Exception {
        mvc.perform(get("/admin/reports").header("Authorization", as(USER)))
                .andExpect(status().isForbidden());
    }

    @Test
    void listReportsSuccessWithStatsAndSearch() throws Exception {
        String reportJson = """
                [
                  {
                    "id": "%s",
                    "reporter_id": "%s",
                    "session_id": "%s",
                    "topic": "CONSULTATION",
                    "reason": "Dược sĩ tư vấn chưa đúng liều dùng thuốc",
                    "status": "OPEN",
                    "reference": "KN000001",
                    "created_at": "2026-10-13T10:00:00Z",
                    "attachments": [{"id": "m-1", "content": "Thuốc này uống sao bạn?"}],
                    "reporter": {
                      "id": "%s",
                      "full_name": "Nguyễn Văn A",
                      "email": "vana@example.com",
                      "phone": "0901234567"
                    },
                    "session": {
                      "id": "%s",
                      "topic": "Tư vấn tiêu hóa",
                      "status": "COMPLETED",
                      "pharmacist": {
                        "id": "33333333-3333-3333-3333-333333333333",
                        "full_name": "DS. Trần Văn B"
                      }
                    }
                  }
                ]
                """.formatted(REPORT_ID, USER, SESSION_ID, USER, SESSION_ID);

        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/reports")))
                .andRespond(withSuccess(reportJson, MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports")
                        .param("search", "KN000001")
                        .param("status", "OPEN")
                        .header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stats.total", is(1)))
                .andExpect(jsonPath("$.stats.open", is(1)))
                .andExpect(jsonPath("$.stats.in_progress", is(0)))
                .andExpect(jsonPath("$.stats.resolved", is(0)))
                .andExpect(jsonPath("$.reports", hasSize(1)))
                .andExpect(jsonPath("$.reports[0].reference", is("KN000001")))
                .andExpect(jsonPath("$.reports[0].reporter.full_name", is("Nguyễn Văn A")))
                .andExpect(jsonPath("$.reports[0].attachment_count", is(1)));
    }

    @Test
    void detailReportSuccessWithRelatedPayments() throws Exception {
        String reportJson = """
                [
                  {
                    "id": "%s",
                    "reporter_id": "%s",
                    "session_id": "%s",
                    "topic": "CONSULTATION",
                    "reason": "Dược sĩ tư vấn chưa đúng liều dùng thuốc",
                    "status": "OPEN",
                    "reference": "KN000001",
                    "created_at": "2026-10-13T10:00:00Z",
                    "attachments": [{"id": "m-1", "content": "Tin nhắn đính kèm"}],
                    "reporter": {
                      "id": "%s",
                      "full_name": "Nguyễn Văn A",
                      "email": "vana@example.com",
                      "phone": "0901234567"
                    },
                    "session": {
                      "id": "%s",
                      "topic": "Tư vấn tiêu hóa",
                      "status": "COMPLETED"
                    }
                  }
                ]
                """.formatted(REPORT_ID, USER, SESSION_ID, USER, SESSION_ID);

        String paymentJson = """
                [
                  {
                    "id": "pay-1",
                    "patient_id": "%s",
                    "session_id": "%s",
                    "amount": 50000,
                    "currency": "VND",
                    "payment_method": "VNPAY",
                    "status": "PAID",
                    "created_at": "2026-10-13T09:30:00Z"
                  }
                ]
                """.formatted(USER, SESSION_ID);

        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/reports?id=eq." + REPORT_ID)))
                .andRespond(withSuccess(reportJson, MediaType.APPLICATION_JSON));

        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/payments?session_id=eq." + SESSION_ID)))
                .andRespond(withSuccess(paymentJson, MediaType.APPLICATION_JSON));

        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/payments?patient_id=eq." + USER)))
                .andRespond(withSuccess(paymentJson, MediaType.APPLICATION_JSON));

        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_ID)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports/" + REPORT_ID).header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(REPORT_ID)))
                .andExpect(jsonPath("$.reference", is("KN000001")))
                .andExpect(jsonPath("$.reporter.email", is("vana@example.com")))
                .andExpect(jsonPath("$.related_payments", hasSize(1)))
                .andExpect(jsonPath("$.related_payments[0].id", is("pay-1")));
    }

    @Test
    void detailReportWithClinicalAssessment() throws Exception {
        String reportJson = """
                [
                  {
                    "id": "%s",
                    "reporter_id": "%s",
                    "session_id": "%s",
                    "topic": "CONSULTATION",
                    "reason": "Dược sĩ tư vấn sai liều",
                    "status": "IN_PROGRESS",
                    "reference": "KN000002",
                    "created_at": "2026-10-13T10:00:00Z"
                  }
                ]
                """.formatted(REPORT_ID, USER, SESSION_ID);

        String assessmentJson = """
                [
                  {
                    "id": "ass-1",
                    "finding": "INAPPROPRIATE",
                    "rationale": "Liều dùng quá cao cho bệnh nhân suy thận",
                    "status": "COMPLETED",
                    "created_at": "2026-10-13T11:00:00Z",
                    "completed_at": "2026-10-13T11:30:00Z",
                    "reviewer": {
                      "id": "rev-1",
                      "full_name": "DS. Lê Văn C"
                    }
                  }
                ]
                """;

        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/reports?id=eq." + REPORT_ID)))
                .andRespond(withSuccess(reportJson, MediaType.APPLICATION_JSON));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/payments?session_id=eq." + SESSION_ID)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/payments?patient_id=eq." + USER)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_ID)))
                .andRespond(withSuccess(assessmentJson, MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports/" + REPORT_ID).header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clinical_assessment.finding", is("INAPPROPRIATE")))
                .andExpect(jsonPath("$.clinical_assessment.rationale", is("Liều dùng quá cao cho bệnh nhân suy thận")))
                .andExpect(jsonPath("$.clinical_assessment.label", is("Đánh giá chuyên môn (Tham vấn)")))
                .andExpect(jsonPath("$.clinical_assessment.reviewer.full_name", is("DS. Lê Văn C")));
    }

    @Test
    void detailReportNotFound() throws Exception {
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/reports?id=eq." + REPORT_ID)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports/" + REPORT_ID).header("Authorization", as(ADMIN)))
                .andExpect(status().isNotFound());
    }

    @Test
    void listReportsDefaultOrderingIsLiloWithOldestFirstAndNewestLast() throws Exception {
        String reportJson = """
                [
                  {
                    "id": "11111111-1111-1111-1111-111111111111",
                    "reference": "KN000001",
                    "created_at": "2026-10-01T10:00:00Z",
                    "status": "OPEN",
                    "topic": "CONSULTATION",
                    "reason": "Old complaint"
                  },
                  {
                    "id": "22222222-2222-2222-2222-222222222222",
                    "reference": "KN000002",
                    "created_at": "2026-10-21T10:00:00Z",
                    "status": "OPEN",
                    "topic": "CONSULTATION",
                    "reason": "New complaint submitted by customer"
                  }
                ]
                """;

        db.expect(requestTo(allOf(
                containsString("/rest/v1/reports"),
                containsString("order=created_at.asc"),
                containsString("id.asc")
        ))).andRespond(withSuccess(reportJson, MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reports", hasSize(2)))
                .andExpect(jsonPath("$.reports[0].reference", is("KN000001")))
                .andExpect(jsonPath("$.reports[1].reference", is("KN000002")));
    }

    @Test
    void listReportsDeterministicTieBreakerOnEqualTimestamps() throws Exception {
        String reportJson = """
                [
                  {
                    "id": "11111111-1111-1111-1111-111111111111",
                    "reference": "KN-TIE-A",
                    "created_at": "2026-10-21T10:00:00Z",
                    "status": "OPEN"
                  },
                  {
                    "id": "22222222-2222-2222-2222-222222222222",
                    "reference": "KN-TIE-B",
                    "created_at": "2026-10-21T10:00:00Z",
                    "status": "OPEN"
                  }
                ]
                """;

        db.expect(requestTo(allOf(
                containsString("/rest/v1/reports"),
                containsString("order=created_at.asc"),
                containsString("id.asc")
        ))).andRespond(withSuccess(reportJson, MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reports", hasSize(2)))
                .andExpect(jsonPath("$.reports[0].id", is("11111111-1111-1111-1111-111111111111")))
                .andExpect(jsonPath("$.reports[1].id", is("22222222-2222-2222-2222-222222222222")));
    }

    @Test
    void listReportsExplicitSortRespected() throws Exception {
        db.expect(requestTo(allOf(
                containsString("/rest/v1/reports"),
                containsString("order=created_at.desc"),
                containsString("id.asc")
        ))).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports")
                        .param("sortBy", "created_at")
                        .param("sortDir", "desc")
                        .header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reports", hasSize(0)));
    }

    @Test
    void listReportsRejectsInvalidSortColumn() throws Exception {
        mvc.perform(get("/admin/reports")
                        .param("sortBy", "invalid_column;--")
                        .header("Authorization", as(ADMIN)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listReportsRejectsInvalidSortDirection() throws Exception {
        mvc.perform(get("/admin/reports")
                        .param("sortDir", "invalid_dir")
                        .header("Authorization", as(ADMIN)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listReportsIncludesClinicalAssessmentWithReviewer() throws Exception {
        String reviewerId = "44444444-4444-4444-4444-444444444444";
        String reportJson = """
                [
                  {
                    "id": "%s",
                    "reporter_id": "%s",
                    "topic": "CONSULTATION",
                    "category": "CONSULTATION_QUALITY",
                    "queue": "CLINICAL",
                    "priority": "NORMAL",
                    "status": "IN_PROGRESS",
                    "reference": "KN000010",
                    "created_at": "2026-10-13T10:00:00Z",
                    "clinical_assessment": {
                      "id": "ass-10",
                      "status": "CLAIMED",
                      "reviewer_id": "%s",
                      "created_at": "2026-10-13T10:05:00Z",
                      "reviewer": {
                        "id": "%s",
                        "full_name": "DS. Kiểm Duyệt",
                        "email": "reviewer@drfamilyoi.test",
                        "avatar_url": "https://cdn.test/avatar.png"
                      }
                    }
                  },
                  {
                    "id": "22222222-2222-2222-2222-222222222222",
                    "reporter_id": "%s",
                    "topic": "PAYMENT",
                    "category": "PAYMENT",
                    "queue": "FINANCE",
                    "priority": "NORMAL",
                    "status": "OPEN",
                    "reference": "KN000011",
                    "created_at": "2026-10-13T10:01:00Z",
                    "clinical_assessment": null
                  },
                  {
                    "id": "33333333-3333-3333-3333-333333333333",
                    "reporter_id": "%s",
                    "topic": "CONSULTATION",
                    "category": "CONSULTATION_QUALITY",
                    "queue": "CLINICAL",
                    "priority": "NORMAL",
                    "status": "IN_PROGRESS",
                    "reference": "KN000028",
                    "created_at": "2026-10-13T10:02:00Z",
                    "clinical_assessment": [{
                      "id": "ass-28",
                      "status": "CLAIMED",
                      "reviewer_id": "%s",
                      "created_at": "2026-10-13T10:06:00Z",
                      "reviewer": {
                        "id": "%s",
                        "full_name": "DS. Array Form",
                        "email": "array@drfamilyoi.test",
                        "avatar_url": null
                      }
                    }]
                  }
                ]
                """.formatted(REPORT_ID, USER, reviewerId, reviewerId, USER, USER, reviewerId, reviewerId);

        db.expect(requestTo(allOf(
                containsString("/rest/v1/reports"),
                containsString("clinical_assessment:report_assessments")
        ))).andRespond(withSuccess(reportJson, MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reports", hasSize(3)))
                .andExpect(jsonPath("$.reports[0].clinical_assessment.id", is("ass-10")))
                .andExpect(jsonPath("$.reports[0].clinical_assessment.status", is("CLAIMED")))
                .andExpect(jsonPath("$.reports[0].clinical_assessment.reviewer_id", is(reviewerId)))
                .andExpect(jsonPath("$.reports[0].clinical_assessment.reviewer.id", is(reviewerId)))
                .andExpect(jsonPath("$.reports[0].clinical_assessment.reviewer.full_name", is("DS. Kiểm Duyệt")))
                .andExpect(jsonPath("$.reports[0].clinical_assessment.reviewer.email", is("reviewer@drfamilyoi.test")))
                .andExpect(jsonPath("$.reports[0].clinical_assessment.reviewer.avatar_url", is("https://cdn.test/avatar.png")))
                .andExpect(jsonPath("$.reports[0].clinical_assessment.reviewer_name", is("DS. Kiểm Duyệt")))
                .andExpect(jsonPath("$.reports[0].clinical_assessment.reviewer_email", is("reviewer@drfamilyoi.test")))
                .andExpect(jsonPath("$.reports[1].clinical_assessment").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.reports[2].clinical_assessment.id", is("ass-28")))
                .andExpect(jsonPath("$.reports[2].clinical_assessment.status", is("CLAIMED")))
                .andExpect(jsonPath("$.reports[2].clinical_assessment.reviewer_id", is(reviewerId)))
                .andExpect(jsonPath("$.reports[2].clinical_assessment.reviewer.full_name", is("DS. Array Form")))
                .andExpect(jsonPath("$.reports[2].clinical_assessment.reviewer_name", is("DS. Array Form")));
    }
}
