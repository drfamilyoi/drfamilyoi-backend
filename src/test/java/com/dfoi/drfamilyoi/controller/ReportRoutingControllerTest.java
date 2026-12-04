package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.payment.PaymentNotices;
import com.dfoi.drfamilyoi.service.ClinicalReviewService;
import com.dfoi.drfamilyoi.service.ComplaintService;
import com.dfoi.drfamilyoi.service.ConsultationWorkspaceService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.service.ReportManagementService;
import com.dfoi.drfamilyoi.service.ReportRoutingService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({
        ConsultationWorkspaceController.class,
        ReportManagementController.class,
        ClinicalReviewController.class
})
@Import({
        SecurityConfig.class,
        ConsultationRpc.class,
        ConsultationWorkspaceService.class,
        ComplaintService.class,
        ReportManagementService.class,
        ReportRoutingService.class,
        ClinicalReviewService.class
})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class ReportRoutingControllerTest {

    static final String ADMIN_1 = "00000000-0000-4000-8000-000000000ad1";
    static final String ADMIN_2 = "00000000-0000-4000-8000-000000000ad2";
    static final String PATIENT = "11111111-1111-4111-8111-111111111111";
    static final String PHARMACIST = "22222222-2222-4222-8222-222222222222";
    static final String REVIEWER = "33333333-3333-4333-8333-333333333333";
    static final String STRANGER = "44444444-4444-4444-8444-444444444444";
    static final String SESSION = "55555555-5555-4555-8555-555555555555";
    static final String REPORT_1 = "66666666-6666-4666-8666-666666666661";
    static final String REPORT_2 = "66666666-6666-4666-8666-666666666662";
    static final String REPORT_3 = "66666666-6666-4666-8666-666666666663";
    static final String REPORT_4 = "66666666-6666-4666-8666-666666666664";
    static final String DB = "https://example.supabase.co/rest/v1";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    PharmacistService pharmacists;
    @MockitoBean
    FcmClient fcm;
    @MockitoBean
    Inbox inbox;
    @MockitoBean
    PaymentNotices notices;

    MockRestServiceServer db;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());

        when(pharmacists.isAdmin(ADMIN_1)).thenReturn(true);
        when(pharmacists.isAdmin(ADMIN_2)).thenReturn(true);
        when(pharmacists.isAdmin(PATIENT)).thenReturn(false);
        when(pharmacists.isAdmin(PHARMACIST)).thenReturn(false);
        when(pharmacists.isClinicalReviewer(REVIEWER)).thenReturn(true);
    }

    private String asWithRole(String uid, String role) {
        when(jwtDecoder.decode(anyString())).thenReturn(
                Jwt.withTokenValue("t")
                        .header("alg", "ES256")
                        .subject(uid)
                        .claim("aud", "authenticated")
                        .claim("app_metadata", Map.of("role", role))
                        .build()
        );
        return "Bearer t";
    }

    // =========================================================================
    // 1. TẠO KHIẾU NẠI & ROUTING THEO ROLE + CATEGORY WHITELIST
    // =========================================================================

    @Test
    void patientSubmitConsultationQualityRoutesToClinicalAndDerivesTargetPharmacistAndStripsInternalFields() throws Exception {
        // 1) Kiểm tra session thuộc về patient và lấy pharmacist_id
        db.expect(requestTo(containsString("/rest/v1/consultation_sessions?id=eq." + SESSION)))
                .andRespond(withSuccess("""
                        [{"id": "%s", "patient_id": "%s", "pharmacist_id": "%s"}]
                        """.formatted(SESSION, PATIENT, PHARMACIST), MediaType.APPLICATION_JSON));

        // 2) Tra quy tắc định tuyến (PATIENT, CONSULTATION_QUALITY) -> (CLINICAL, NORMAL)
        db.expect(requestTo(containsString("/rest/v1/report_routing_rules?sender_role=eq.PATIENT&category=eq.CONSULTATION_QUALITY")))
                .andRespond(withSuccess("""
                        [{"queue": "CLINICAL", "default_priority": "NORMAL"}]
                        """, MediaType.APPLICATION_JSON));

        // 3) Gọi RPC submit_report
        db.expect(requestTo(DB + "/rpc/submit_report"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {
                          "id": "%s",
                          "reference": "KN000101",
                          "status": "OPEN",
                          "reason": "Tư vấn liều thuốc chưa rõ",
                          "queue": "CLINICAL",
                          "priority": "NORMAL",
                          "assigned_to": "%s",
                          "admin_notes": "Nội bộ",
                          "target_pharmacist_id": "%s"
                        }
                        """.formatted(REPORT_1, ADMIN_1, PHARMACIST), MediaType.APPLICATION_JSON));

        // 4) PATCH cập nhật category, queue, priority, target_pharmacist_id trên bảng reports
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect( org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.category").value("CONSULTATION_QUALITY"))
                .andExpect( org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.queue").value("CLINICAL"))
                .andExpect( org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.priority").value("NORMAL"))
                .andExpect( org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.target_pharmacist_id").value(PHARMACIST))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // 5) Ghi sự kiện ROUTED vào report_events (actor_id = null)
        db.expect(requestTo(DB + "/rest/v1/report_events".replace("/rest/v1", "")))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.report_id").value(REPORT_1))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.type").value("ROUTED"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.actor_id").value(nullValue()))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.to_value").value("CLINICAL:NORMAL"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // Client cố tình truyền queue=SAFETY, priority=HIGH, target_pharmacist_id giả -> Server bỏ qua hoàn toàn
        mvc.perform(post("/api/v1/reports")
                        .header("Authorization", asWithRole(PATIENT, "PATIENT"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "category": "CONSULTATION_QUALITY",
                                  "reason": "Tư vấn liều thuốc chưa rõ",
                                  "sessionId": "%s",
                                  "queue": "SAFETY",
                                  "priority": "HIGH",
                                  "target_pharmacist_id": "%s"
                                }
                                """.formatted(SESSION, STRANGER)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id", is(REPORT_1)))
                .andExpect(jsonPath("$.reference", is("KN000101")))
                .andExpect(jsonPath("$.category", is("CONSULTATION_QUALITY")))
                .andExpect(jsonPath("$.categoryLabel", is("Chất lượng tư vấn")))
                .andExpect(jsonPath("$.status", is("OPEN")))
                // AC8: Không lộ trường nội bộ cho người gửi
                .andExpect(jsonPath("$.queue").doesNotExist())
                .andExpect(jsonPath("$.priority").doesNotExist())
                .andExpect(jsonPath("$.assigned_to").doesNotExist())
                .andExpect(jsonPath("$.admin_notes").doesNotExist())
                .andExpect(jsonPath("$.target_pharmacist_id").doesNotExist())
                .andExpect(jsonPath("$.events").doesNotExist());

        db.verify();
    }

    @Test
    void pharmacistSubmitComplaintDoesNotAssignSelfAsTargetPharmacist() throws Exception {
        db.expect(requestTo(containsString("/rest/v1/consultation_sessions?id=eq." + SESSION)))
                .andRespond(withSuccess("""
                        [{"id": "%s", "patient_id": "%s", "pharmacist_id": "%s"}]
                        """.formatted(SESSION, PATIENT, PHARMACIST), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/report_routing_rules?sender_role=eq.PHARMACIST&category=eq.PAYOUT")))
                .andRespond(withSuccess("""
                        [{"queue": "FINANCE", "default_priority": "NORMAL"}]
                        """, MediaType.APPLICATION_JSON));

        db.expect(requestTo(DB + "/rpc/submit_report"))
                .andRespond(withSuccess("""
                        {"id": "%s", "reference": "KN000102", "status": "OPEN"}
                        """.formatted(REPORT_1), MediaType.APPLICATION_JSON));

        // Khi dược sĩ là người gửi khiếu nại, target_pharmacist_id PHẢI là null (không tự gán chính mình)
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.category").value("PAYOUT"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.queue").value("FINANCE"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.priority").value("NORMAL"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.target_pharmacist_id").value(nullValue()))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        db.expect(requestTo(DB + "/report_events"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/api/v1/reports")
                        .header("Authorization", asWithRole(PHARMACIST, "PHARMACIST"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "category": "PAYOUT",
                                  "reason": "Chưa nhận được tiền đối soát ca tư vấn",
                                  "sessionId": "%s"
                                }
                                """.formatted(SESSION)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.category", is("PAYOUT")))
                .andExpect(jsonPath("$.categoryLabel", is("Đối soát / Thu nhập dược sĩ")));

        db.verify();
    }

    @Test
    void wrongCategoryForRoleReturns400AndSessionNotOwnedByCallerReturns400() throws Exception {
        // 1) Patient gửi PAYOUT (chỉ dành cho Pharmacist) -> 400
        mvc.perform(post("/api/v1/reports")
                        .header("Authorization", asWithRole(PATIENT, "PATIENT"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"category": "PAYOUT", "reason": "Thử gửi category của dược sĩ"}
                                """))
                .andExpect(status().isBadRequest());

        // 2) Pharmacist gửi CONSULTATION_QUALITY (chỉ dành cho Patient) -> 400
        mvc.perform(post("/api/v1/reports")
                        .header("Authorization", asWithRole(PHARMACIST, "PHARMACIST"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"category": "CONSULTATION_QUALITY", "reason": "Thử gửi category của bệnh nhân"}
                                """))
                .andExpect(status().isBadRequest());

        // 3) Stranger gửi khiếu nại gắn sessionId của người khác -> 400
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/consultation_sessions?id=eq." + SESSION)))
                .andRespond(withSuccess("""
                        [{"id": "%s", "patient_id": "%s", "pharmacist_id": "%s"}]
                        """.formatted(SESSION, PATIENT, PHARMACIST), MediaType.APPLICATION_JSON));

        mvc.perform(post("/api/v1/reports")
                        .header("Authorization", asWithRole(STRANGER, "PATIENT"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "category": "CONSULTATION_QUALITY",
                                  "reason": "Thử gắn session của người khác",
                                  "sessionId": "%s"
                                }
                                """.formatted(SESSION)))
                .andExpect(status().isBadRequest());
    }

    // =========================================================================
    // 2. KHIẾU NẠI SAFETY: PRIORITY HIGH, THÔNG BÁO ADMIN KHÔNG CHỨA NỘI DUNG, DƯỢC SĨ KHÔNG NHẬN GÌ
    // =========================================================================

    @Test
    void safetyComplaintPinsHighPriorityAndNotifiesAdminWithoutHealthContentAndNeverNotifiesPharmacist() throws Exception {
        String sensitiveReason = "Bệnh nhân bị dị ứng nặng sau khi uống Amoxicillin 500mg theo đơn";

        db.expect(requestTo(containsString("/rest/v1/consultation_sessions?id=eq." + SESSION)))
                .andRespond(withSuccess("""
                        [{"id": "%s", "patient_id": "%s", "pharmacist_id": "%s"}]
                        """.formatted(SESSION, PATIENT, PHARMACIST), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/report_routing_rules?sender_role=eq.PATIENT&category=eq.SAFETY")))
                .andRespond(withSuccess("""
                        [{"queue": "SAFETY", "default_priority": "HIGH"}]
                        """, MediaType.APPLICATION_JSON));

        db.expect(requestTo(DB + "/rpc/submit_report"))
                .andRespond(withSuccess("""
                        {"id": "%s", "reference": "KN000999", "status": "OPEN"}
                        """.formatted(REPORT_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.category").value("SAFETY"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.queue").value("SAFETY"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.priority").value("HIGH"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        db.expect(requestTo(DB + "/report_events"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/users?role=eq.ADMIN&select=id")))
                .andRespond(withSuccess("""
                        [{"id": "%s"}]
                        """.formatted(ADMIN_1), MediaType.APPLICATION_JSON));

        mvc.perform(post("/api/v1/reports")
                        .header("Authorization", asWithRole(PATIENT, "PATIENT"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "category": "SAFETY",
                                  "reason": "%s",
                                  "sessionId": "%s"
                                }
                                """.formatted(sensitiveReason, SESSION)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.category", is("SAFETY")))
                .andExpect(jsonPath("$.priority").doesNotExist())
                .andExpect(jsonPath("$.queue").doesNotExist());

        // Kiểm tra thông báo gửi cho Admin: chỉ chứa mã KN000999, TUYỆT ĐỐI không chứa nội dung nhạy cảm
        ArgumentCaptor<String> titleCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> bodyCap = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> dataCap = ArgumentCaptor.forClass(Map.class);

        verify(inbox).record(eq(ADMIN_1), org.mockito.ArgumentMatchers.isNull(),
                titleCap.capture(), bodyCap.capture(), dataCap.capture());

        org.junit.jupiter.api.Assertions.assertEquals(
                ReportRoutingService.SAFETY_NOTIFICATION_TYPE, dataCap.getValue().get("type"));
        assertTrue(bodyCap.getValue().contains("KN000999"));
        assertFalse(bodyCap.getValue().contains("Amoxicillin"));
        assertFalse(bodyCap.getValue().contains(sensitiveReason));
        assertFalse(dataCap.getValue().toString().contains("Amoxicillin"));

        // Tuyệt đối không gửi thông báo cho dược sĩ liên quan
        verify(inbox, never()).record(eq(PHARMACIST), anyString(), anyString(), anyString(), any());
        verify(fcm, never()).send(any());
    }

    // =========================================================================
    // 3. CLAIM ĐỒNG THỜI (ATOMIC), UNASSIGN & REASSIGN
    // =========================================================================

    @Test
    void concurrentClaimAllowsFirstAdminAndReturns409OnSecondRequest() throws Exception {
        // Request 1: Admin 1 claim thành công (PATCH với assigned_to=is.null trả về 1 dòng)
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id": "%s", "reference": "KN000001", "status": "OPEN", "queue": "CLINICAL", "priority": "NORMAL", "assigned_to": null}]
                        """.formatted(REPORT_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                containsString("/rest/v1/reports"),
                containsString("id=eq." + REPORT_1),
                containsString("assigned_to=is.null")
        )))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(header("Prefer", "return=representation"))
                .andRespond(withSuccess("""
                        [{"id": "%s", "reference": "KN000001", "status": "OPEN", "queue": "CLINICAL", "priority": "NORMAL", "assigned_to": "%s"}]
                        """.formatted(REPORT_1, ADMIN_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(DB + "/report_events"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.type").value("CLAIMED"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.actor_id").value(ADMIN_1))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.to_value").value(ADMIN_1))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/claim")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assigned_to", is(ADMIN_1)));

        // Request 2 (đồng thời): Admin 2 claim cùng report -> PATCH assigned_to=is.null trả về [] -> 409 Conflict
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id": "%s", "reference": "KN000001", "status": "OPEN", "assigned_to": "%s"}]
                        """.formatted(REPORT_1, ADMIN_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                containsString("/rest/v1/reports"),
                containsString("id=eq." + REPORT_1),
                containsString("assigned_to=is.null")
        )))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/claim")
                        .header("Authorization", asWithRole(ADMIN_2, "ADMIN")))
                .andExpect(status().isConflict());
    }

    @Test
    void unassignAndReassignRecordEventsAndValidateTargetAdmin() throws Exception {
        // 1) Unassign thành công và ghi sự kiện UNASSIGNED
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id": "%s", "reference": "KN000001", "status": "OPEN", "assigned_to": "%s"}]
                        """.formatted(REPORT_1, ADMIN_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.assigned_to").value(nullValue()))
                .andRespond(withSuccess("""
                        [{"id": "%s", "status": "OPEN", "assigned_to": null}]
                        """.formatted(REPORT_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(DB + "/report_events"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.type").value("UNASSIGNED"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.actor_id").value(ADMIN_1))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.from_value").value(ADMIN_1))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.to_value").value(nullValue()))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/unassign")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assigned_to").value(nullValue()))
                .andExpect(jsonPath("$.previous_assigned_to", is(ADMIN_1)));

        // 2) Reassign từ ADMIN_1 sang ADMIN_2 -> ghi REASSIGNED kèm từ ai sang ai
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id": "%s", "reference": "KN000001", "status": "OPEN", "assigned_to": "%s"}]
                        """.formatted(REPORT_1, ADMIN_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.assigned_to").value(ADMIN_2))
                .andRespond(withSuccess("""
                        [{"id": "%s", "status": "OPEN", "assigned_to": "%s"}]
                        """.formatted(REPORT_1, ADMIN_2), MediaType.APPLICATION_JSON));

        db.expect(requestTo(DB + "/report_events"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.type").value("REASSIGNED"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.actor_id").value(ADMIN_1))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.from_value").value(ADMIN_1))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.to_value").value(ADMIN_2))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/reassign")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"assigneeId": "%s"}
                                """.formatted(ADMIN_2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from_assigned_to", is(ADMIN_1)))
                .andExpect(jsonPath("$.assigned_to", is(ADMIN_2)));

        // 3) Reassign cho một user KHÔNG phải Admin -> 400 Bad Request
        db.reset();
        mvc.perform(post("/admin/reports/" + REPORT_1 + "/reassign")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"assigneeId": "%s"}
                                """.formatted(PATIENT)))
                .andExpect(status().isBadRequest());
    }

    // =========================================================================
    // 4. RECLASSIFY: BẮT BUỘC REASON (10-500), TÍNH LẠI QUEUE/PRIORITY, NGƯỜI GỬI THẤY NHÃN MỚI
    // =========================================================================

    @Test
    void reclassifyValidatesReasonAndRecomputesQueuePriorityAndUpdatesSenderLabel() throws Exception {
        // 1) Reason ngắn hơn 10 ký tự -> 400
        mvc.perform(post("/admin/reports/" + REPORT_1 + "/reclassify")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"category": "CONSULTATION_QUALITY", "reason": "ngắn"}
                                """))
                .andExpect(status().isBadRequest());

        // 2) Reclassify hợp lệ từ OTHER sang CONSULTATION_QUALITY
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "reference": "KN000001",
                          "reporter_id": "%s",
                          "category": "OTHER",
                          "queue": "SUPPORT",
                          "priority": "NORMAL",
                          "status": "OPEN",
                          "reporter": {"id": "%s", "role": "PATIENT"}
                        }]
                        """.formatted(REPORT_1, PATIENT, PATIENT), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/report_routing_rules?sender_role=eq.PATIENT&category=eq.CONSULTATION_QUALITY")))
                .andRespond(withSuccess("""
                        [{"queue": "CLINICAL", "default_priority": "NORMAL"}]
                        """, MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.category").value("CONSULTATION_QUALITY"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.queue").value("CLINICAL"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.priority").value("NORMAL"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        db.expect(requestTo(DB + "/report_events"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.type").value("RECLASSIFIED"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.from_value").value("OTHER"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.to_value").value("CONSULTATION_QUALITY"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.reason").value("Nội dung phản ánh thuộc về chuyên môn tư vấn thuốc"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/reclassify")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "category": "CONSULTATION_QUALITY",
                                  "reason": "  Nội dung phản ánh thuộc về chuyên môn tư vấn thuốc  "
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.previous_category", is("OTHER")))
                .andExpect(jsonPath("$.category", is("CONSULTATION_QUALITY")))
                .andExpect(jsonPath("$.category_label", is("Chất lượng tư vấn")))
                .andExpect(jsonPath("$.queue", is("CLINICAL")))
                .andExpect(jsonPath("$.priority", is("NORMAL")));

        // 3) Người gửi xem "My reports" (GET /api/v1/reports) thấy nhãn category mới và KHÔNG thấy trường nội bộ
        db.reset();
        db.expect(requestTo(DB + "/rpc/my_reports"))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "reference": "KN000001",
                          "topic": "CONSULTATION",
                          "status": "OPEN",
                          "reason": "Tư vấn thuốc",
                          "queue": "CLINICAL",
                          "priority": "NORMAL",
                          "assigned_to": "%s",
                          "admin_notes": "Ghi chú nội bộ"
                        }]
                        """.formatted(REPORT_1, ADMIN_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/reports?reporter_id=eq." + PATIENT)))
                .andRespond(withSuccess("""
                        [{"id": "%s", "category": "CONSULTATION_QUALITY"}]
                        """.formatted(REPORT_1), MediaType.APPLICATION_JSON));

        mvc.perform(get("/api/v1/reports")
                        .header("Authorization", asWithRole(PATIENT, "PATIENT")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id", is(REPORT_1)))
                .andExpect(jsonPath("$[0].category", is("CONSULTATION_QUALITY")))
                .andExpect(jsonPath("$[0].categoryLabel", is("Chất lượng tư vấn")))
                .andExpect(jsonPath("$[0].status", is("OPEN")))
                .andExpect(jsonPath("$[0].queue").doesNotExist())
                .andExpect(jsonPath("$[0].priority").doesNotExist())
                .andExpect(jsonPath("$[0].assigned_to").doesNotExist())
                .andExpect(jsonPath("$[0].admin_notes").doesNotExist());
    }

    // =========================================================================
    // 5. QUY TẮC ĐỊNH TUYẾN: SỬA QUY TẮC VÀ TỰ ĐỘNG TÍNH LẠI CÁC CA ĐANG MỞ
    // =========================================================================

    @Test
    void updatingRoutingRulesValidatesWhitelistAndCanSkipWhenApplyToExistingFalse() throws Exception {
        // 1) Queue sai whitelist -> 400
        mvc.perform(put("/admin/report-routing-rules")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "sender_role": "PATIENT",
                                  "category": "TECHNICAL",
                                  "queue": "INVALID_QUEUE",
                                  "default_priority": "HIGH"
                                }
                                """))
                .andExpect(status().isBadRequest());

        // 2) Cập nhật quy tắc (PATIENT, TECHNICAL) với apply_to_existing=false:
        //    CHỈ gọi PATCH /rest/v1/report_routing_rules, KHÔNG gọi PATCH /rest/v1/reports
        db.reset();
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                containsString("/rest/v1/report_routing_rules"),
                containsString("sender_role=eq.PATIENT"),
                containsString("category=eq.TECHNICAL")
        )))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("""
                        [{
                          "id": "rule-tech",
                          "sender_role": "PATIENT",
                          "category": "TECHNICAL",
                          "queue": "SUPPORT",
                          "default_priority": "HIGH"
                        }]
                        """, MediaType.APPLICATION_JSON));

        mvc.perform(patch("/admin/report-routing-rules")
                        .param("apply_to_existing", "false")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "sender_role": "PATIENT",
                                  "category": "TECHNICAL",
                                  "queue": "SUPPORT",
                                  "default_priority": "HIGH"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updated", is(1)))
                .andExpect(jsonPath("$.rules[0].default_priority", is("HIGH")))
                .andExpect(jsonPath("$.rerouted_count", is(0)));

        db.verify();
    }

    @Test
    void updatingRoutingRulesRecalculatesOpenReportsAndLogsEventsAndAffectsClinicalScope() throws Exception {
        // Cập nhật quy tắc (PATIENT, CONSULTATION_QUALITY) từ CLINICAL/NORMAL sang SUPPORT/LOW
        db.reset();
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                containsString("/rest/v1/report_routing_rules"),
                containsString("sender_role=eq.PATIENT"),
                containsString("category=eq.CONSULTATION_QUALITY")
        )))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("""
                        [{
                          "id": "rule-cq",
                          "sender_role": "PATIENT",
                          "category": "CONSULTATION_QUALITY",
                          "queue": "SUPPORT",
                          "default_priority": "LOW"
                        }]
                        """, MediaType.APPLICATION_JSON));

        // Quét các ca đang mở (status IN ('OPEN', 'IN_PROGRESS'))
        db.expect(requestTo(containsString("/rest/v1/report_routing_rules?select=sender_role,category,queue,default_priority")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        String openReportsJson = """
                [
                  {
                    "id": "%s",
                    "reference": "KN-OPEN-1",
                    "status": "OPEN",
                    "queue": "CLINICAL",
                    "priority": "NORMAL",
                    "category": "CONSULTATION_QUALITY",
                    "topic": "CONSULTATION",
                    "reporter_id": "%s",
                    "reporter": {"id": "%s", "role": "PATIENT"}
                  },
                  {
                    "id": "%s",
                    "reference": "KN-OPEN-2",
                    "status": "IN_PROGRESS",
                    "queue": "SUPPORT",
                    "priority": "NORMAL",
                    "category": "OTHER",
                    "topic": "OTHER",
                    "reporter_id": "%s",
                    "reporter": {"id": "%s", "role": "PATIENT"}
                  },
                  {
                    "id": "%s",
                    "reference": "KN-RESOLVED-3",
                    "status": "RESOLVED",
                    "queue": "CLINICAL",
                    "priority": "NORMAL",
                    "category": "CONSULTATION_QUALITY",
                    "topic": "CONSULTATION",
                    "reporter_id": "%s",
                    "reporter": {"id": "%s", "role": "PATIENT"}
                  }
                ]
                """.formatted(REPORT_1, PATIENT, PATIENT, REPORT_2, PATIENT, PATIENT, REPORT_3, PATIENT, PATIENT);

        db.expect(requestTo(containsString("/rest/v1/reports?status=in.(OPEN,IN_PROGRESS)")))
                .andRespond(withSuccess(openReportsJson, MediaType.APPLICATION_JSON));

        // Ca 1 (REPORT_1) có queue thay đổi (CLINICAL -> SUPPORT) và priority thay đổi (NORMAL -> LOW) -> PATCH report
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                        .string(org.hamcrest.Matchers.allOf(
                                containsString("\"queue\":\"SUPPORT\""),
                                containsString("\"priority\":\"LOW\""))))
                .andRespond(withSuccess());

        // Ca 1 ghi event ROUTED vào report_events
        db.expect(requestTo(DB + "/report_events"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                        .string(org.hamcrest.Matchers.allOf(
                                containsString("\"type\":\"ROUTED\""),
                                containsString("\"actor_id\":\"" + ADMIN_1 + "\""),
                                containsString("\"from_value\":\"CLINICAL:NORMAL\""),
                                containsString("\"to_value\":\"SUPPORT:LOW\""),
                                containsString("Tự động định tuyến lại theo quy tắc mới"))))
                .andRespond(withSuccess());

        // Ca 2 (REPORT_2) queue SUPPORT/NORMAL giữ nguyên -> không PATCH
        // Ca 3 (REPORT_3) status RESOLVED -> bỏ qua

        mvc.perform(put("/admin/report-routing-rules")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "sender_role": "PATIENT",
                                  "category": "CONSULTATION_QUALITY",
                                  "queue": "SUPPORT",
                                  "default_priority": "LOW"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updated", is(1)))
                .andExpect(jsonPath("$.rules[0].queue", is("SUPPORT")))
                .andExpect(jsonPath("$.rules[0].default_priority", is("LOW")))
                .andExpect(jsonPath("$.rerouted_count", is(1)));

        db.verify();

        // Kiểm tra phạm vi chuyên môn sau khi reroute: REPORT_1 giờ có queue = SUPPORT nên assignReviewer sẽ bị chặn 400!
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "topic": "CONSULTATION",
                          "category": "CONSULTATION_QUALITY",
                          "queue": "SUPPORT",
                          "priority": "LOW",
                          "status": "OPEN",
                          "reporter_id": "%s"
                        }]
                        """.formatted(REPORT_1, PATIENT), MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/assign-reviewer")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewerId\":\"" + REVIEWER + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("tuyến chuyên môn")));
    }

    // =========================================================================
    // 6. SẮP XẾP HÀNG CHỜ (SAFETY PINNED -> PRIORITY -> CREATED_AT ASC -> ID ASC) & LỌC
    // =========================================================================

    @Test
    void adminListSortsSafetyFirstThenPriorityThenCreatedAtAscThenIdAscAndPaginatesWithoutDuplicates() throws Exception {
        String reportsJson = """
                [
                  {
                    "id": "%s",
                    "reference": "KN-LOW",
                    "category": "OTHER",
                    "queue": "SUPPORT",
                    "priority": "LOW",
                    "status": "OPEN",
                    "assigned_to": null,
                    "created_at": "2026-10-01T08:00:00Z"
                  },
                  {
                    "id": "%s",
                    "reference": "KN-NORMAL-B",
                    "category": "CONSULTATION_QUALITY",
                    "queue": "CLINICAL",
                    "priority": "NORMAL",
                    "status": "OPEN",
                    "assigned_to": "%s",
                    "created_at": "2026-10-02T10:00:00Z"
                  },
                  {
                    "id": "%s",
                    "reference": "KN-NORMAL-A",
                    "category": "CONSULTATION_QUALITY",
                    "queue": "CLINICAL",
                    "priority": "NORMAL",
                    "status": "OPEN",
                    "assigned_to": "%s",
                    "created_at": "2026-10-02T10:00:00Z"
                  },
                  {
                    "id": "%s",
                    "reference": "KN-SAFETY",
                    "category": "SAFETY",
                    "queue": "SAFETY",
                    "priority": "HIGH",
                    "status": "OPEN",
                    "assigned_to": null,
                    "created_at": "2026-10-05T12:00:00Z"
                  }
                ]
                """.formatted(REPORT_4, REPORT_3, ADMIN_1, REPORT_2, ADMIN_1, REPORT_1);

        db.expect(requestTo(containsString("/rest/v1/reports")))
                .andRespond(withSuccess(reportsJson, MediaType.APPLICATION_JSON));

        // Trang 1 (size=2): Phải ra KN-SAFETY (ghim đầu) rồi đến KN-NORMAL-A (tie-breaker id ASC khi cùng created_at)
        mvc.perform(get("/admin/reports")
                        .param("page", "1")
                        .param("size", "2")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_items", is(4)))
                .andExpect(jsonPath("$.reports", hasSize(2)))
                .andExpect(jsonPath("$.reports[0].reference", is("KN-SAFETY")))
                .andExpect(jsonPath("$.reports[1].reference", is("KN-NORMAL-A")));

        // Trang 2 (size=2): Phải ra KN-NORMAL-B rồi đến KN-LOW (không trùng, không thiếu)
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports")))
                .andRespond(withSuccess(reportsJson, MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports")
                        .param("page", "2")
                        .param("size", "2")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reports", hasSize(2)))
                .andExpect(jsonPath("$.reports[0].reference", is("KN-NORMAL-B")))
                .andExpect(jsonPath("$.reports[1].reference", is("KN-LOW")));

        // Lọc theo queue=CLINICAL & assignee=me -> chỉ còn 2 ca của ADMIN_1
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports")))
                .andRespond(withSuccess(reportsJson, MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports")
                        .param("queue", "CLINICAL")
                        .param("assignee", "me")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_items", is(2)))
                .andExpect(jsonPath("$.reports[0].reference", is("KN-NORMAL-A")))
                .andExpect(jsonPath("$.reports[1].reference", is("KN-NORMAL-B")));
    }

    // =========================================================================
    // 7. QUYỀN RIÊNG TƯ DƯỢC SĨ (KHÔNG LỘ CA SAFETY) & PHÂN QUYỀN ADMIN (403)
    // =========================================================================

    @Test
    void pharmacistClinicalReviewQueueAndDetailNeverExposeSafetyReports() throws Exception {
        String reportsJson = """
                [
                  {
                    "id": "%s",
                    "reference": "KN-SAFETY-HIDDEN",
                    "topic": "CONSULTATION",
                    "category": "SAFETY",
                    "queue": "SAFETY",
                    "reason": "Phản ứng có hại nghiêm trọng",
                    "status": "OPEN",
                    "priority": "HIGH",
                    "created_at": "2026-10-14T10:00:00Z",
                    "session": {"id": "s-1", "pharmacist_id": "%s"}
                  },
                  {
                    "id": "%s",
                    "reference": "KN-CLINICAL-VISIBLE",
                    "topic": "CONSULTATION",
                    "category": "CONSULTATION_QUALITY",
                    "queue": "CLINICAL",
                    "reason": "Tư vấn chưa đủ thông tin",
                    "status": "OPEN",
                    "priority": "NORMAL",
                    "created_at": "2026-10-14T09:00:00Z",
                    "session": {"id": "s-2", "pharmacist_id": "%s"}
                  }
                ]
                """.formatted(REPORT_1, PHARMACIST, REPORT_2, PHARMACIST);

        db.expect(requestTo(containsString("/rest/v1/reports?topic=eq.CONSULTATION")))
                .andRespond(withSuccess(reportsJson, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // 1) Hàng chờ Reviewer tự động ẩn ca SAFETY, chỉ hiện ca CONSULTATION_QUALITY
        mvc.perform(get("/api/v1/clinical-reviews?tab=unclaimed")
                        .header("Authorization", asWithRole(REVIEWER, "PHARMACIST")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_items", is(1)))
                .andExpect(jsonPath("$.data[0].reference", is("KN-CLINICAL-VISIBLE")));

        // 2) Truy cập trực tiếp chi tiết ca SAFETY qua API dược sĩ bị chặn 403 Forbidden
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "reference": "KN-SAFETY-HIDDEN",
                          "topic": "CONSULTATION",
                          "category": "SAFETY",
                          "queue": "SAFETY",
                          "status": "OPEN",
                          "session": {"id": "s-1", "pharmacist_id": "%s"}
                        }]
                        """.formatted(REPORT_1, PHARMACIST), MediaType.APPLICATION_JSON));

        mvc.perform(get("/api/v1/clinical-reviews/" + REPORT_1)
                        .header("Authorization", asWithRole(REVIEWER, "PHARMACIST")))
                .andExpect(status().isForbidden());
    }

    @Test
    void nonAdminIsForbiddenOnAllRoutingAndAssignmentEndpoints() throws Exception {
        String token = asWithRole(PATIENT, "PATIENT");

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/claim").header("Authorization", token))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/reports/" + REPORT_1 + "/unassign").header("Authorization", token))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/reports/" + REPORT_1 + "/reassign").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"assigneeId\":\"" + ADMIN_1 + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/reports/" + REPORT_1 + "/reclassify").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"OTHER\",\"reason\":\"Lý do đủ mười ký tự\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/admin/report-routing-rules").header("Authorization", token))
                .andExpect(status().isForbidden());
        mvc.perform(put("/admin/report-routing-rules").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void allElevenSenderRoleCategoryPairsRouteCorrectlyAndMissingRuleFallsBackToSupport() throws Exception {
        // Kiểm tra đủ 6 cặp của PATIENT và 5 cặp của PHARMACIST
        String[][] matrix = new String[][]{
                {"PATIENT", "CONSULTATION_QUALITY", "CLINICAL", "NORMAL"},
                {"PATIENT", "PHARMACIST_CONDUCT", "SUPPORT", "NORMAL"},
                {"PATIENT", "SAFETY", "SAFETY", "HIGH"},
                {"PATIENT", "PAYMENT", "FINANCE", "NORMAL"},
                {"PATIENT", "TECHNICAL", "SUPPORT", "NORMAL"},
                {"PATIENT", "OTHER", "SUPPORT", "NORMAL"},
                {"PHARMACIST", "PAYOUT", "FINANCE", "NORMAL"},
                {"PHARMACIST", "PATIENT_CONDUCT", "SUPPORT", "NORMAL"},
                {"PHARMACIST", "SAFETY", "SAFETY", "HIGH"},
                {"PHARMACIST", "TECHNICAL", "SUPPORT", "NORMAL"},
                {"PHARMACIST", "OTHER", "SUPPORT", "NORMAL"}
        };

        for (String[] row : matrix) {
            String role = row[0];
            String category = row[1];
            String expectedQueue = row[2];
            String expectedPriority = row[3];
            String uid = "PATIENT".equals(role) ? PATIENT : PHARMACIST;

            db.reset();
            db.expect(requestTo(containsString("/rest/v1/report_routing_rules?sender_role=eq." + role + "&category=eq." + category)))
                    .andRespond(withSuccess("""
                            [{"queue": "%s", "default_priority": "%s"}]
                            """.formatted(expectedQueue, expectedPriority), MediaType.APPLICATION_JSON));

            db.expect(requestTo(DB + "/rpc/submit_report"))
                    .andRespond(withSuccess("""
                            {"id": "%s", "reference": "KN-MATRIX", "status": "OPEN"}
                            """.formatted(REPORT_1), MediaType.APPLICATION_JSON));

            db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                    .andExpect(method(HttpMethod.PATCH))
                    .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.category").value(category))
                    .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.queue").value(expectedQueue))
                    .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.priority").value(expectedPriority))
                    .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

            db.expect(requestTo(DB + "/report_events"))
                    .andExpect(method(HttpMethod.POST))
                    .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

            if ("SAFETY".equals(category)) {
                db.expect(requestTo(containsString("/rest/v1/users?role=eq.ADMIN&select=id")))
                        .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
            }

            mvc.perform(post("/api/v1/reports")
                            .header("Authorization", asWithRole(uid, role))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"category": "%s", "reason": "Kiểm tra phân luồng tự động"}
                                    """.formatted(category)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.category", is(category)));
            db.verify();
        }

        // Trường hợp không tìm thấy quy tắc trong DB -> Rơi về SUPPORT / NORMAL và cảnh báo log
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/report_routing_rules?sender_role=eq.PATIENT&category=eq.OTHER")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        db.expect(requestTo(DB + "/rpc/submit_report"))
                .andRespond(withSuccess("""
                        {"id": "%s", "reference": "KN-FALLBACK", "status": "OPEN"}
                        """.formatted(REPORT_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.queue").value("SUPPORT"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.priority").value("NORMAL"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        db.expect(requestTo(DB + "/report_events"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/api/v1/reports")
                        .header("Authorization", asWithRole(PATIENT, "PATIENT"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"category": "OTHER", "reason": "Kiểm tra fallback khi thiếu rule"}
                                """))
                .andExpect(status().isCreated());
        db.verify();
    }

    @Test
    void adminReportDetailIncludesRoutingFieldsAndEventHistoryAndStripsSlaFields() throws Exception {
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "reference": "KN000777",
                          "reporter_id": "%s",
                          "session_id": "%s",
                          "topic": "CONSULTATION",
                          "category": "CONSULTATION_QUALITY",
                          "queue": "CLINICAL",
                          "priority": "NORMAL",
                          "assigned_to": "%s",
                          "target_pharmacist_id": "%s",
                          "status": "IN_PROGRESS",
                          "sla": "24h",
                          "sla_deadline": "2026-10-20T00:00:00Z",
                          "created_at": "2026-10-19T10:00:00Z"
                        }]
                        """.formatted(REPORT_1, PATIENT, SESSION, ADMIN_1, PHARMACIST), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/payments?session_id=eq." + SESSION)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_1)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_events?report_id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [
                          {"id": "ev-1", "report_id": "%s", "type": "ROUTED", "actor_id": null, "to_value": "CLINICAL:NORMAL"},
                          {"id": "ev-2", "report_id": "%s", "type": "CLAIMED", "actor_id": "%s", "to_value": "%s"}
                        ]
                        """.formatted(REPORT_1, REPORT_1, ADMIN_1, ADMIN_1), MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports/" + REPORT_1)
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.category", is("CONSULTATION_QUALITY")))
                .andExpect(jsonPath("$.category_label", is("Chất lượng tư vấn")))
                .andExpect(jsonPath("$.queue", is("CLINICAL")))
                .andExpect(jsonPath("$.priority", is("NORMAL")))
                .andExpect(jsonPath("$.assigned_to", is(ADMIN_1)))
                .andExpect(jsonPath("$.target_pharmacist_id", is(PHARMACIST)))
                .andExpect(jsonPath("$.events", hasSize(2)))
                .andExpect(jsonPath("$.events[0].type", is("ROUTED")))
                .andExpect(jsonPath("$.events[1].type", is("CLAIMED")))
                // Không có trường SLA
                .andExpect(jsonPath("$.sla").doesNotExist())
                .andExpect(jsonPath("$.sla_deadline").doesNotExist());
    }

    // =========================================================================
    // 8. ADMIN PHÂN CÔNG / GỠ DƯỢC SĨ KIỂM DUYỆT VIÊN (CLINICAL REVIEWER)
    // =========================================================================

    @Test
    void assignReviewerCreatesAssessmentKeepsReportAssignedToRecordsEventAndNotifiesReviewer() throws Exception {
        String reviewer2 = "77777777-7777-4777-8777-777777777777";
        String reportRow = """
                [{
                  "id": "%s",
                  "reference": "KN000101",
                  "reporter_id": "%s",
                  "session_id": "%s",
                  "topic": "CONSULTATION",
                  "category": "SAFETY",
                  "queue": "SAFETY",
                  "priority": "HIGH",
                  "assigned_to": "%s",
                  "target_pharmacist_id": "%s",
                  "status": "OPEN",
                  "created_at": "2026-11-13T10:00:00Z"
                }]
                """.formatted(REPORT_1, PATIENT, SESSION, ADMIN_1, PHARMACIST);
        String reviewerProfile = """
                [{
                  "user_id": "%s",
                  "suspended": false,
                  "is_clinical_reviewer": true,
                  "users": {
                    "id": "%s",
                    "full_name": "DS. Thẩm Định",
                    "email": "reviewer@drfamilyoi.test",
                    "fcm_token": null,
                    "banned_at": null,
                    "deleted_at": null
                  }
                }]
                """.formatted(reviewer2, reviewer2);

        // assignReviewer flow
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(reportRow, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/pharmacist_profiles?user_id=eq." + reviewer2)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(reviewerProfile, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(DB + "/report_assessments"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                        .string(org.hamcrest.Matchers.allOf(
                                containsString("\"reviewer_id\":\"" + reviewer2 + "\""),
                                containsString("\"status\":\"CLAIMED\""))))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(DB + "/report_events"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                        .string(org.hamcrest.Matchers.allOf(
                                containsString("\"type\":\"REVIEWER_ASSIGNED\""),
                                containsString("\"to_value\":\"" + reviewer2 + "\""))))
                .andRespond(withSuccess());

        // getReportDetail flow returned as 200 OK
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(reportRow, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/payments?session_id=eq." + SESSION)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{
                          "id": "ass-101",
                          "status": "CLAIMED",
                          "created_at": "2026-11-13T12:00:00Z",
                          "reviewer": {"id": "%s", "full_name": "DS. Thẩm Định", "email": "reviewer@drfamilyoi.test"}
                        }]
                        """.formatted(reviewer2), MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_events?report_id=eq." + REPORT_1)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{
                          "id": "ev-99",
                          "report_id": "%s",
                          "type": "REVIEWER_ASSIGNED",
                          "actor_id": "%s",
                          "from_value": null,
                          "to_value": "%s",
                          "created_at": "2026-11-13T12:00:00Z",
                          "actor": {"id": "%s", "full_name": "Admin Một", "email": "admin@test", "role": "ADMIN"}
                        }]
                        """.formatted(REPORT_1, ADMIN_1, reviewer2, ADMIN_1), MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/users?id=in.(" + reviewer2 + ")")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [{"id": "%s", "full_name": "DS. Thẩm Định", "email": "reviewer@drfamilyoi.test"}]
                        """.formatted(reviewer2), MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/assign-reviewer")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewerId\":\"" + reviewer2 + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assigned_to", is(ADMIN_1)))
                .andExpect(jsonPath("$.clinical_assessment.id", is("ass-101")))
                .andExpect(jsonPath("$.clinical_assessment.status", is("CLAIMED")))
                .andExpect(jsonPath("$.clinical_assessment.reviewer_id", is(reviewer2)))
                .andExpect(jsonPath("$.clinical_assessment.reviewer.id", is(reviewer2)))
                .andExpect(jsonPath("$.clinical_assessment.reviewer_name", is("DS. Thẩm Định")))
                .andExpect(jsonPath("$.clinical_assessment.reviewer_email", is("reviewer@drfamilyoi.test")))
                .andExpect(jsonPath("$.events[0].type", is("REVIEWER_ASSIGNED")))
                .andExpect(jsonPath("$.events[0].reviewer_name", is("DS. Thẩm Định")));

        verify(inbox).record(eq(reviewer2), eq(null), anyString(), org.mockito.ArgumentMatchers.contains("KN000101"), any());
        db.verify();
    }

    @Test
    void orderComplaintSelectsOnlyPaymentsFromItsOwnOrder() throws Exception {
        String order = "00000000-0000-0000-0000-0000000000ab";
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{"id":"%s","order_id":"%s","session_id":"%s","reporter_id":"%s","status":"OPEN","queue":"FINANCE"}]
                        """.formatted(REPORT_1, order, SESSION, PATIENT), MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/payments?order_id=eq." + order + "&purpose=eq.ORDER")))
                .andRespond(withSuccess("""
                        [{"id":"open-checkout","purpose":"ORDER","status":"PENDING"},
                         {"id":"paid-checkout","purpose":"ORDER","status":"PAID","amount":90000,"order_payouts":{"id":"payout"}}]
                        """, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_1)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_events?report_id=eq." + REPORT_1)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports/" + REPORT_1).header("Authorization", asWithRole(ADMIN_1, "ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.viewer_id", is(ADMIN_1)))
                .andExpect(jsonPath("$.refundable_payment.id", is("paid-checkout")))
                .andExpect(jsonPath("$.requires_clinical_review", is(false)));
        db.verify();
    }

    @Test
    void assignReviewerReassignsWhenClaimedAndReturns409WhenCompletedOrResolved() throws Exception {
        String reviewer2 = "77777777-7777-4777-8777-777777777777";
        String openReport = """
                [{"id":"%s","reference":"KN000102","reporter_id":"%s","topic":"CONSULTATION","category":"CONSULTATION_QUALITY","queue":"CLINICAL","target_pharmacist_id":"%s","status":"IN_PROGRESS"}]
                """.formatted(REPORT_1, PATIENT, PHARMACIST);
        String reviewerProfile = """
                [{"user_id":"%s","suspended":false,"is_clinical_reviewer":true,"users":{"id":"%s","full_name":"DS. Mới","email":"new@test","fcm_token":null}}]
                """.formatted(reviewer2, reviewer2);

        // 1) Đổi reviewer khi đang CLAIMED -> PATCH thành công
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess(openReport, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/pharmacist_profiles?user_id=eq." + reviewer2)))
                .andRespond(withSuccess(reviewerProfile, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{"id":"ass-1","report_id":"%s","reviewer_id":"%s","status":"CLAIMED","locked_at":null}]
                        """.formatted(REPORT_1, REVIEWER), MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?id=eq.ass-1")))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("""
                        [{"id":"ass-1","report_id":"%s","reviewer_id":"%s","status":"CLAIMED"}]
                        """.formatted(REPORT_1, reviewer2), MediaType.APPLICATION_JSON));
        db.expect(requestTo(DB + "/report_events"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                        .string(org.hamcrest.Matchers.allOf(
                                containsString("\"from_value\":\"" + REVIEWER + "\""),
                                containsString("\"to_value\":\"" + reviewer2 + "\""))))
                .andRespond(withSuccess());
        // detail fetch
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess(openReport, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{"id":"ass-1","status":"CLAIMED","created_at":"2026-11-13T12:10:00Z","reviewer":{"id":"%s","full_name":"DS. Mới","email":"new@test"}}]
                        """.formatted(reviewer2), MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_events?report_id=eq." + REPORT_1)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/assign-reviewer")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewerId\":\"" + reviewer2 + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clinical_assessment.reviewer.id", is(reviewer2)));
        db.verify();

        // 2) Đã COMPLETED -> 409 Conflict
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess(openReport, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/pharmacist_profiles?user_id=eq." + reviewer2)))
                .andRespond(withSuccess(reviewerProfile, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{"id":"ass-1","report_id":"%s","reviewer_id":"%s","status":"COMPLETED","locked_at":null}]
                        """.formatted(REPORT_1, REVIEWER), MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/assign-reviewer")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewerId\":\"" + reviewer2 + "\"}"))
                .andExpect(status().isConflict());

        // 3) Report đã RESOLVED -> 409 Conflict
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{"id":"%s","topic":"CONSULTATION","category":"CONSULTATION_QUALITY","queue":"CLINICAL","status":"RESOLVED"}]
                        """.formatted(REPORT_1), MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/assign-reviewer")
                        .header("Authorization", asWithRole(ADMIN_1, "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewerId\":\"" + reviewer2 + "\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void assignReviewerRejectsInvalidScopeInactiveReviewerConflictOfInterestAndNotFound() throws Exception {
        String reviewer2 = "77777777-7777-4777-8777-777777777777";
        String adminAuth = asWithRole(ADMIN_1, "ADMIN");

        // 1) Report không tồn tại -> 404
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        mvc.perform(post("/admin/reports/" + REPORT_1 + "/assign-reviewer").header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewerId\":\"" + reviewer2 + "\"}"))
                .andExpect(status().isNotFound());

        // 2) Không thuộc tuyến chuyên môn (FINANCE / PAYMENT) -> 400
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{"id":"%s","topic":"PAYMENT","category":"PAYMENT","queue":"FINANCE","status":"OPEN"}]
                        """.formatted(REPORT_1), MediaType.APPLICATION_JSON));
        mvc.perform(post("/admin/reports/" + REPORT_1 + "/assign-reviewer").header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewerId\":\"" + reviewer2 + "\"}"))
                .andExpect(status().isBadRequest());

        // 3) Dược sĩ không có quyền is_clinical_reviewer -> 400
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{"id":"%s","topic":"CONSULTATION","category":"CONSULTATION_QUALITY","queue":"CLINICAL","status":"OPEN"}]
                        """.formatted(REPORT_1), MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/pharmacist_profiles?user_id=eq." + reviewer2)))
                .andRespond(withSuccess("""
                        [{"user_id":"%s","suspended":false,"is_clinical_reviewer":false}]
                        """.formatted(reviewer2), MediaType.APPLICATION_JSON));
        mvc.perform(post("/admin/reports/" + REPORT_1 + "/assign-reviewer").header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewerId\":\"" + reviewer2 + "\"}"))
                .andExpect(status().isBadRequest());

        // 4) Dược sĩ bị suspended -> 400
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{"id":"%s","topic":"CONSULTATION","category":"CONSULTATION_QUALITY","queue":"CLINICAL","status":"OPEN"}]
                        """.formatted(REPORT_1), MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/pharmacist_profiles?user_id=eq." + reviewer2)))
                .andRespond(withSuccess("""
                        [{"user_id":"%s","suspended":true,"is_clinical_reviewer":true}]
                        """.formatted(reviewer2), MediaType.APPLICATION_JSON));
        mvc.perform(post("/admin/reports/" + REPORT_1 + "/assign-reviewer").header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewerId\":\"" + reviewer2 + "\"}"))
                .andExpect(status().isBadRequest());

        // 5) Xung đột lợi ích: reviewer trùng target_pharmacist_id -> 400
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{"id":"%s","reporter_id":"%s","topic":"CONSULTATION","category":"CONSULTATION_QUALITY","queue":"CLINICAL","target_pharmacist_id":"%s","status":"OPEN"}]
                        """.formatted(REPORT_1, PATIENT, PHARMACIST), MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/pharmacist_profiles?user_id=eq." + PHARMACIST)))
                .andRespond(withSuccess("""
                        [{"user_id":"%s","suspended":false,"is_clinical_reviewer":true,"users":{"id":"%s","full_name":"DS. Bị Phản Ánh"}}]
                        """.formatted(PHARMACIST, PHARMACIST), MediaType.APPLICATION_JSON));
        mvc.perform(post("/admin/reports/" + REPORT_1 + "/assign-reviewer").header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reviewerId\":\"" + PHARMACIST + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("Xung đột lợi ích")));
    }

    @Test
    void unassignReviewerDeletesClaimedAssessmentAndRejectsCompleted() throws Exception {
        String openReport = """
                [{"id":"%s","reference":"KN000105","reporter_id":"%s","topic":"CONSULTATION","category":"CONSULTATION_QUALITY","queue":"CLINICAL","status":"IN_PROGRESS"}]
                """.formatted(REPORT_1, PATIENT);
        String adminAuth = asWithRole(ADMIN_1, "ADMIN");

        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess(openReport, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{"id":"ass-5","report_id":"%s","reviewer_id":"%s","status":"CLAIMED","locked_at":null}]
                        """.formatted(REPORT_1, REVIEWER), MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?id=eq.ass-5")))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess("""
                        [{"id":"ass-5","reviewer_id":"%s"}]
                        """.formatted(REVIEWER), MediaType.APPLICATION_JSON));
        db.expect(requestTo(DB + "/report_events"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                        .string(containsString("\"type\":\"REVIEWER_UNASSIGNED\"")))
                .andRespond(withSuccess());
        // detail fetch
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess(openReport, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_1)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_events?report_id=eq." + REPORT_1)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/unassign-reviewer").header("Authorization", adminAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.clinical_assessment").value(nullValue()));
        db.verify();

        // Đã COMPLETED -> 409 Conflict
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess(openReport, MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/report_assessments?report_id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{"id":"ass-5","report_id":"%s","reviewer_id":"%s","status":"COMPLETED","locked_at":null}]
                        """.formatted(REPORT_1, REVIEWER), MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/reports/" + REPORT_1 + "/unassign-reviewer").header("Authorization", adminAuth))
                .andExpect(status().isConflict());
    }
}
