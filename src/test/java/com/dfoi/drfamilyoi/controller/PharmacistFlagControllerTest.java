package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.service.ApplicationPrecheckService;
import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.payment.PaymentNotices;
import com.dfoi.drfamilyoi.service.ComplaintService;
import com.dfoi.drfamilyoi.service.ConsultationWorkspaceService;
import com.dfoi.drfamilyoi.service.PharmacistFlagService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.service.ReportManagementService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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

import java.time.Clock;
import java.time.Instant;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {
        PharmacistController.class,
        ReportManagementController.class,
        ConsultationWorkspaceController.class
})
@Import({
        SecurityConfig.class,
        PharmacistService.class,
        PharmacistFlagService.class,
        ReportManagementService.class,
        ComplaintService.class,
        ConsultationWorkspaceService.class,
        ConsultationRpc.class
})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test"
})
class PharmacistFlagControllerTest {

    static final String DB = "https://example.supabase.co/rest/v1";
    static final String ADMIN_ID = "00000000-0000-0000-0000-0000000000ad";
    static final String ADMIN_2_ID = "00000000-0000-0000-0000-000000000ad2";
    static final String PHARMACIST_1 = "11111111-1111-4111-8111-111111111111";
    static final String PHARMACIST_2 = "22222222-2222-4222-8222-222222222222";
    static final String PATIENT_ID = "33333333-3333-4333-8333-333333333333";

    static final String SESSION_1 = "aaaa1111-1111-4111-8111-111111111111";
    static final String SESSION_2 = "aaaa2222-2222-4222-8222-222222222222";
    static final String SESSION_3 = "aaaa3333-3333-4333-8333-333333333333";
    static final String SESSION_4 = "aaaa4444-4444-4444-8444-444444444444";
    static final String SESSION_5 = "aaaa5555-5555-4555-8555-555555555555";

    static final String REPORT_1 = "bbbb1111-1111-4111-8111-111111111111";
    static final String REPORT_2 = "bbbb2222-2222-4222-8222-222222222222";
    static final String REPORT_3 = "bbbb3333-3333-4333-8333-333333333333";
    static final String REPORT_4 = "bbbb4444-4444-4444-8444-444444444444";
    static final String REPORT_5 = "bbbb5555-5555-4555-8555-555555555555";

    @Autowired
    MockMvc mvc;

    @Autowired
    PharmacistFlagService flagService;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    ApplicationPrecheckService prechecks;
    @MockitoBean
    FcmClient fcm;
    @MockitoBean
    Inbox inbox;
    @MockitoBean
    PaymentNotices notices;

    MockRestServiceServer db;

    @BeforeEach
    void setUp() {
        // Fixed clock: 2026-11-10T03:00:00Z = 2026-11-10T10:00:00+07:00 (VN today = 2026-11-10)
        // 30-day window in VN dates: [2026-10-12, 2026-11-10] inclusive
        flagService.setClock(Clock.fixed(Instant.parse("2026-11-10T03:00:00Z"), PharmacistFlagService.VN_ZONE));

        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
        when(supabase.asUser(any())).thenAnswer(inv -> real.asUser(inv.getArgument(0)));
        when(fcm.send(any())).thenReturn(true);
    }

    private String authAs(String userId, String role) {
        Jwt jwt = Jwt.withTokenValue("tok-" + userId)
                .header("alg", "ES256")
                .subject(userId)
                .claim("aud", "authenticated")
                .claim("email", "user@drfamilyoi.vn")
                .claim("app_metadata", Map.of("role", role))
                .build();
        when(jwtDecoder.decode("tok-" + userId)).thenReturn(jwt);

        db.expect(requestTo(containsString("/rest/v1/users?id=eq." + userId + "&select=role")))
                .andRespond(withSuccess("[{\"role\":\"" + role + "\"}]", MediaType.APPLICATION_JSON));
        return "Bearer tok-" + userId;
    }

    private void expectSettings(int threshold, int windowDays) {
        db.expect(requestTo(containsString("/rest/v1/platform_settings")))
                .andRespond(withSuccess(
                        "[{\"repeat_complaint_threshold\":" + threshold + ",\"repeat_complaint_window_days\":" + windowDays + "}]",
                        MediaType.APPLICATION_JSON));
    }

    // =========================================================================
    // 1. Phân quyền ADMIN & Ẩn cờ với Dược sĩ (AC5)
    // =========================================================================

    @Test
    @DisplayName("Non-admin bị chặn 403 trên các API xem cờ và dismiss cờ")
    void nonAdminCannotAccessFlagEndpoints() throws Exception {
        String phAuth = authAs(PHARMACIST_1, "PHARMACIST");
        mvc.perform(get("/admin/pharmacists/" + PHARMACIST_1 + "/flag").header("Authorization", phAuth))
                .andExpect(status().isForbidden());

        db.reset();
        String phAuth2 = authAs(PHARMACIST_1, "PHARMACIST");
        mvc.perform(post("/admin/pharmacists/" + PHARMACIST_1 + "/flag/dismiss")
                        .header("Authorization", phAuth2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Lý do hợp lệ đủ trên 10 ký tự\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("AC5: API phía dược sĩ (/api/v1/auth/pharmacist/session) không bao giờ trả về flagStatus hay upheldCount30d")
    void pharmacistSessionNeverExposesFlagFields() throws Exception {
        Jwt jwt = Jwt.withTokenValue("tok-ph")
                .header("alg", "ES256")
                .subject(PHARMACIST_1)
                .claim("aud", "authenticated")
                .claim("email", "ph@drfamilyoi.vn")
                .build();
        when(jwtDecoder.decode("tok-ph")).thenReturn(jwt);

        db.expect(requestTo(containsString("/rest/v1/users")))
                .andRespond(withSuccess("""
                        [{
                          "full_name": "DS. Nguyễn Văn A",
                          "email": "ph@drfamilyoi.vn",
                          "avatar_url": "https://example.supabase.co/storage/v1/object/public/avatars/ph/avatar.jpg",
                          "role": "PHARMACIST",
                          "pharmacist_applications": [{"status": "APPROVED"}],
                          "pharmacist_profiles": [{"suspended": false}]
                        }]
                        """, MediaType.APPLICATION_JSON));

        mvc.perform(get("/api/v1/auth/pharmacist/session").header("Authorization", "Bearer tok-ph"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.flagStatus").doesNotExist())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.upheldCount30d").doesNotExist())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.flagStatus").doesNotExist());
    }

    // =========================================================================
    // 2. Đếm đúng cửa sổ 30 ngày theo giờ VN & loại trừ ca declined / kỹ thuật
    // =========================================================================

    @Test
    @DisplayName("GET /admin/pharmacists/{id}/flag: Đếm đúng cửa sổ 30 ngày theo giờ VN (ranh giới ngày) và loại trừ ca declined/kỹ thuật")
    void flagDetailCountsVietnamDayBoundaryAndExcludesDeclinedOrTechnical() throws Exception {
        String adminAuth = authAs(ADMIN_ID, "ADMIN");

        db.expect(requestTo(containsString("/rest/v1/pharmacist_profiles?user_id=eq." + PHARMACIST_1)))
                .andRespond(withSuccess("[{\"user_id\":\"" + PHARMACIST_1 + "\"}]", MediaType.APPLICATION_JSON));

        expectSettings(3, 30);

        // Today VN = 2026-11-10 -> 30-day window in VN dates is [2026-10-12 .. 2026-11-10].
        // - REPORT_1: created 45 days ago (2026-09-25), resolved at 2026-10-11T17:30:00Z (= 2026-10-12 00:30 VN) + REFUND COMPLAINT -> UPHELD #1 (inside window!)
        // - REPORT_2: resolved at 2026-10-11T16:30:00Z (= 2026-10-11 23:30 VN) + REFUND COMPLAINT -> OUTSIDE window (day 31)!
        // - REPORT_3: resolved at 2026-11-05T10:00:00Z + CLINICAL INAPPROPRIATE (no refund) -> UPHELD #2
        // - REPORT_4: resolved at 2026-11-06T10:00:00Z + CLINICAL APPROPRIATE (no refund) -> DECLINED (not counted, AC4)
        // - REPORT_5: resolved at 2026-11-07T10:00:00Z + topic=TECHNICAL with refund -> TECHNICAL (not counted!)
        String reportsJson = """
                [
                  {
                    "id": "%s",
                    "reference": "KN000001",
                    "status": "RESOLVED",
                    "topic": "CONSULTATION",
                    "session_id": "%s",
                    "created_at": "2026-09-25T08:00:00Z",
                    "resolved_at": "2026-10-11T17:30:00Z",
                    "updated_at": "2026-10-11T17:30:00Z",
                    "session": {"id": "%s", "pharmacist_id": "%s"}
                  },
                  {
                    "id": "%s",
                    "reference": "KN000002",
                    "status": "RESOLVED",
                    "topic": "CONSULTATION",
                    "session_id": "%s",
                    "created_at": "2026-10-10T08:00:00Z",
                    "resolved_at": "2026-10-11T16:30:00Z",
                    "updated_at": "2026-11-09T08:00:00Z",
                    "session": {"id": "%s", "pharmacist_id": "%s"}
                  },
                  {
                    "id": "%s",
                    "reference": "KN000003",
                    "status": "RESOLVED",
                    "topic": "CONSULTATION",
                    "session_id": "%s",
                    "created_at": "2026-11-01T08:00:00Z",
                    "resolved_at": "2026-11-05T10:00:00Z",
                    "updated_at": "2026-11-05T10:00:00Z",
                    "session": {"id": "%s", "pharmacist_id": "%s"}
                  },
                  {
                    "id": "%s",
                    "reference": "KN000004",
                    "status": "RESOLVED",
                    "topic": "CONSULTATION",
                    "session_id": "%s",
                    "created_at": "2026-11-02T08:00:00Z",
                    "resolved_at": "2026-11-06T10:00:00Z",
                    "updated_at": "2026-11-06T10:00:00Z",
                    "session": {"id": "%s", "pharmacist_id": "%s"}
                  },
                  {
                    "id": "%s",
                    "reference": "KN000005",
                    "status": "RESOLVED",
                    "topic": "TECHNICAL",
                    "session_id": "%s",
                    "created_at": "2026-11-03T08:00:00Z",
                    "resolved_at": "2026-11-07T10:00:00Z",
                    "updated_at": "2026-11-07T10:00:00Z",
                    "session": {"id": "%s", "pharmacist_id": "%s"}
                  }
                ]
                """.formatted(
                REPORT_1, SESSION_1, SESSION_1, PHARMACIST_1,
                REPORT_2, SESSION_2, SESSION_2, PHARMACIST_1,
                REPORT_3, SESSION_3, SESSION_3, PHARMACIST_1,
                REPORT_4, SESSION_4, SESSION_4, PHARMACIST_1,
                REPORT_5, SESSION_5, SESSION_5, PHARMACIST_1
        );

        db.expect(requestTo(containsString("/rest/v1/reports?status=eq.RESOLVED")))
                .andRespond(withSuccess(reportsJson, MediaType.APPLICATION_JSON));

        String paymentsJson = """
                [
                  {"id": "p1", "session_id": "%s", "status": "REFUNDED", "refund_reason": "COMPLAINT"},
                  {"id": "p2", "session_id": "%s", "status": "REFUNDED", "refund_reason": "COMPLAINT"},
                  {"id": "p5", "session_id": "%s", "status": "REFUNDED", "refund_reason": "COMPLAINT"}
                ]
                """.formatted(SESSION_1, SESSION_2, SESSION_5);

        db.expect(requestTo(containsString("/rest/v1/payments?refund_reason=eq.COMPLAINT")))
                .andRespond(withSuccess(paymentsJson, MediaType.APPLICATION_JSON));

        String assessmentsJson = """
                [
                  {"id": "a3", "report_id": "%s", "finding": "INAPPROPRIATE", "status": "COMPLETED", "locked_at": "2026-11-05T10:00:00Z"},
                  {"id": "a4", "report_id": "%s", "finding": "APPROPRIATE", "status": "COMPLETED", "locked_at": "2026-11-06T10:00:00Z"}
                ]
                """.formatted(REPORT_3, REPORT_4);

        db.expect(requestTo(containsString("/rest/v1/report_assessments")))
                .andRespond(withSuccess(assessmentsJson, MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/pharmacist_flag_events?pharmacist_id=eq." + PHARMACIST_1)))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/pharmacists/" + PHARMACIST_1 + "/flag").header("Authorization", adminAuth))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.threshold", is(3)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.windowDays", is(30)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.upheldCount30d", is(2)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.flagStatus", is("NONE")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.upheldReports", hasSize(2)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.upheldReports[0].reference", is("KN000003")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.upheldReports[0].decisionType", is("CLINICAL_INAPPROPRIATE")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.upheldReports[1].reference", is("KN000001")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.upheldReports[1].decisionType", is("REFUND")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.upheldReports[1].decisionDate", is("2026-10-12")));
    }

    // =========================================================================
    // 3. Đạt ngưỡng -> RAISED đúng 1 lần + Thông báo Admin, gọi lặp không trùng
    // =========================================================================

    @Test
    @DisplayName("Khi quyết định upheld thứ 3 được lưu: ghi RAISED, thông báo Admin đúng 1 lần, không suspend/ban, gọi lặp không trùng")
    void resolvingThirdUpheldComplaintRaisesFlagAndNotifiesAdminsOnce() throws Exception {
        Jwt adminJwt = Jwt.withTokenValue("tok-admin")
                .header("alg", "ES256")
                .subject(ADMIN_ID)
                .claim("aud", "authenticated")
                .build();
        when(jwtDecoder.decode("tok-admin")).thenReturn(adminJwt);

        // 1. RPC admin_resolve_report_with_refund
        db.expect(requestTo(DB + "/rpc/admin_resolve_report_with_refund"))
                .andRespond(withSuccess("""
                        {
                          "report": {"id": "%s", "reference": "KN000003", "status": "RESOLVED", "reporterToken": ""},
                          "payment": {"id": "p3", "status": "REFUND_PENDING", "refundReason": "COMPLAINT"}
                        }
                        """.formatted(REPORT_3), MediaType.APPLICATION_JSON));

        // 2. Hook onReportResolved queries the resolved report
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_3)))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "reference": "KN000003",
                          "status": "RESOLVED",
                          "topic": "CONSULTATION",
                          "session_id": "%s",
                          "resolved_at": "2026-11-10T02:59:00Z",
                          "session": {"id": "%s", "pharmacist_id": "%s"}
                        }]
                        """.formatted(REPORT_3, SESSION_3, SESSION_3, PHARMACIST_1), MediaType.APPLICATION_JSON));

        expectSettings(3, 30);

        // 3 upheld reports in window
        String threeUpheldReports = """
                [
                  {
                    "id": "%s",
                    "reference": "KN000001",
                    "status": "RESOLVED",
                    "topic": "CONSULTATION",
                    "session_id": "%s",
                    "resolved_at": "2026-11-01T10:00:00Z",
                    "session": {"id": "%s", "pharmacist_id": "%s"}
                  },
                  {
                    "id": "%s",
                    "reference": "KN000002",
                    "status": "RESOLVED",
                    "topic": "CONDUCT",
                    "session_id": "%s",
                    "resolved_at": "2026-11-05T10:00:00Z",
                    "session": {"id": "%s", "pharmacist_id": "%s"}
                  },
                  {
                    "id": "%s",
                    "reference": "KN000003",
                    "status": "RESOLVED",
                    "topic": "CONSULTATION",
                    "session_id": "%s",
                    "resolved_at": "2026-11-10T02:59:00Z",
                    "session": {"id": "%s", "pharmacist_id": "%s"}
                  }
                ]
                """.formatted(
                REPORT_1, SESSION_1, SESSION_1, PHARMACIST_1,
                REPORT_2, SESSION_2, SESSION_2, PHARMACIST_1,
                REPORT_3, SESSION_3, SESSION_3, PHARMACIST_1
        );

        db.expect(requestTo(containsString("/rest/v1/reports?status=eq.RESOLVED")))
                .andRespond(withSuccess(threeUpheldReports, MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/payments?refund_reason=eq.COMPLAINT")))
                .andRespond(withSuccess("""
                        [
                          {"id": "p1", "session_id": "%s", "status": "REFUNDED", "refund_reason": "COMPLAINT"},
                          {"id": "p2", "session_id": "%s", "status": "REFUNDED", "refund_reason": "COMPLAINT"},
                          {"id": "p3", "session_id": "%s", "status": "REFUND_PENDING", "refund_reason": "COMPLAINT"}
                        ]
                        """.formatted(SESSION_1, SESSION_2, SESSION_3), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/report_assessments")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // Currently no flag event
        db.expect(requestTo(containsString("/rest/v1/pharmacist_flag_events")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // Atomic RPC raise_pharmacist_flag returns true on first raise
        db.expect(requestTo(DB + "/rpc/raise_pharmacist_flag"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.p_pharmacist_id").value(PHARMACIST_1))
                .andRespond(withSuccess("true", MediaType.APPLICATION_JSON));

        // Queries ADMIN accounts to notify
        db.expect(requestTo(containsString("/rest/v1/users?role=eq.ADMIN&select=id")))
                .andRespond(withSuccess("""
                        [{"id": "%s"}, {"id": "%s"}]
                        """.formatted(ADMIN_ID, ADMIN_2_ID), MediaType.APPLICATION_JSON));

        mvc.perform(patch("/admin/reports/" + REPORT_3)
                        .header("Authorization", "Bearer tok-admin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\",\"adminNotes\":\"Hoàn tiền do tư vấn sai\",\"refund\":true}"))
                .andExpect(status().isOk());

        // Verified: Admin 1 and Admin 2 each receive 1 notification; Pharmacist NEVER receives a notification
        verify(inbox, times(1)).record(eq(ADMIN_ID), isNull(), anyString(), anyString(), any());
        verify(inbox, times(1)).record(eq(ADMIN_2_ID), isNull(), anyString(), anyString(), any());
        verify(inbox, never()).record(eq(PHARMACIST_1), any(), any(), any(), any());
    }

    @Test
    @DisplayName("Gọi lặp hoặc đồng thời khi đã RAISED (hoặc RPC trả false) không tạo thông báo trùng")
    void concurrentOrRepeatedRaiseDoesNotDuplicateAdminNotification() {
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_3)))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "reference": "KN000003",
                          "status": "RESOLVED",
                          "topic": "CONSULTATION",
                          "session_id": "%s",
                          "resolved_at": "2026-11-10T02:59:00Z",
                          "session": {"id": "%s", "pharmacist_id": "%s"}
                        }]
                        """.formatted(REPORT_3, SESSION_3, SESSION_3, PHARMACIST_1), MediaType.APPLICATION_JSON));

        expectSettings(1, 30);

        db.expect(requestTo(containsString("/rest/v1/reports?status=eq.RESOLVED")))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "reference": "KN000003",
                          "status": "RESOLVED",
                          "topic": "CONSULTATION",
                          "session_id": "%s",
                          "resolved_at": "2026-11-10T02:59:00Z",
                          "session": {"id": "%s", "pharmacist_id": "%s"}
                        }]
                        """.formatted(REPORT_3, SESSION_3, SESSION_3, PHARMACIST_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/payments?refund_reason=eq.COMPLAINT")))
                .andRespond(withSuccess("""
                        [{"id": "p3", "session_id": "%s", "status": "REFUNDED", "refund_reason": "COMPLAINT"}]
                        """.formatted(SESSION_3), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/report_assessments")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // Simulate concurrent race: pre-check sees empty, but atomic RPC returns false because another tx just raised
        db.expect(requestTo(containsString("/rest/v1/pharmacist_flag_events")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        db.expect(requestTo(DB + "/rpc/raise_pharmacist_flag"))
                .andRespond(withSuccess("false", MediaType.APPLICATION_JSON));

        flagService.onReportResolved(REPORT_3);

        verify(inbox, never()).record(anyString(), any(), any(), any(), any());
    }

    // =========================================================================
    // 4. Dismiss cờ (AC7, AC10): 400 reason ngắn, 409 khi không FLAGGED, 200 thành công
    // =========================================================================

    @Test
    @DisplayName("Dismiss: reason thiếu hoặc < 10 ký tự sau khi trim trả 400 Bad Request (AC7)")
    void dismissRejectsShortOrMissingReasonWith400() throws Exception {
        for (String invalidBody : new String[]{"{}", "{\"reason\":\"   \"}", "{\"reason\":\"   ngắn  \"}"}) {
            db.reset();
            String adminAuth = authAs(ADMIN_ID, "ADMIN");
            mvc.perform(post("/admin/pharmacists/" + PHARMACIST_1 + "/flag/dismiss")
                            .header("Authorization", adminAuth)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(invalidBody))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    @DisplayName("Dismiss: trả 409 Conflict nếu dược sĩ đang NONE hoặc đã DISMISSED")
    void dismissReturns409WhenNotFlagged() throws Exception {
        String adminAuth = authAs(ADMIN_ID, "ADMIN");

        db.expect(requestTo(containsString("/rest/v1/pharmacist_profiles?user_id=eq." + PHARMACIST_1)))
                .andRespond(withSuccess("[{\"user_id\":\"" + PHARMACIST_1 + "\"}]", MediaType.APPLICATION_JSON));

        // Latest event is DISMISSED (not FLAGGED)
        db.expect(requestTo(containsString("/rest/v1/pharmacist_flag_events")))
                .andRespond(withSuccess("""
                        [{
                          "id": "ev-1",
                          "pharmacist_id": "%s",
                          "type": "DISMISSED",
                          "reason": "Đã nhắc nhở dược sĩ lần trước",
                          "actor_id": "%s",
                          "created_at": "2026-11-09T10:00:00Z"
                        }]
                        """.formatted(PHARMACIST_1, ADMIN_ID), MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/pharmacists/" + PHARMACIST_1 + "/flag/dismiss")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Đã kiểm tra hồ sơ và xác nhận xử lý xong\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("Dismiss thành công: lấy actor_id từ JWT, giữ nguyên upheldCount30d, đổi trạng thái sang DISMISSED và không thông báo dược sĩ (AC10)")
    void dismissSuccessRecordsActorFromJwtPreservesCountAndDoesNotNotifyPharmacist() throws Exception {
        String adminAuth = authAs(ADMIN_ID, "ADMIN");

        db.expect(requestTo(containsString("/rest/v1/pharmacist_profiles?user_id=eq." + PHARMACIST_1)))
                .andRespond(withSuccess("[{\"user_id\":\"" + PHARMACIST_1 + "\"}]", MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/pharmacist_flag_events")))
                .andRespond(withSuccess("""
                        [{
                          "id": "ev-raise-1",
                          "pharmacist_id": "%s",
                          "type": "RAISED",
                          "reason": "Đạt ngưỡng 3/3",
                          "actor_id": null,
                          "created_at": "2026-11-08T10:00:00Z"
                        }]
                        """.formatted(PHARMACIST_1), MediaType.APPLICATION_JSON));

        expectSettings(3, 30);

        db.expect(requestTo(containsString("/rest/v1/reports?status=eq.RESOLVED")))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "reference": "KN000001",
                          "status": "RESOLVED",
                          "topic": "CONSULTATION",
                          "session_id": "%s",
                          "resolved_at": "2026-11-08T09:00:00Z",
                          "session": {"id": "%s", "pharmacist_id": "%s"}
                        }]
                        """.formatted(REPORT_1, SESSION_1, SESSION_1, PHARMACIST_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/payments?refund_reason=eq.COMPLAINT")))
                .andRespond(withSuccess("""
                        [{"id": "p1", "session_id": "%s", "status": "REFUNDED", "refund_reason": "COMPLAINT"}]
                        """.formatted(SESSION_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/report_assessments")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // Verify POST /rest/v1/pharmacist_flag_events uses ADMIN_ID from JWT even if client sends actor_id in body
        db.expect(requestTo(DB + "/pharmacist_flag_events"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.pharmacist_id").value(PHARMACIST_1))
                .andExpect(jsonPath("$.type").value("DISMISSED"))
                .andExpect(jsonPath("$.reason").value("Đã trao đổi trực tiếp và nhắc nhở dược sĩ"))
                .andExpect(jsonPath("$.actor_id").value(ADMIN_ID))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/pharmacists/" + PHARMACIST_1 + "/flag/dismiss")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"  Đã trao đổi trực tiếp và nhắc nhở dược sĩ  \",\"actor_id\":\"" + PATIENT_ID + "\"}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.flagStatus", is("DISMISSED")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.upheldCount30d", is(1)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.actorId", is(ADMIN_ID)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.reason", is("Đã trao đổi trực tiếp và nhắc nhở dược sĩ")));

        verify(inbox, never()).record(anyString(), any(), any(), any(), any());
        verify(fcm, never()).send(any());
    }

    // =========================================================================
    // 5. AC9: Sau khi DISMISSED, tổng còn >= ngưỡng:
    //    - Không có upheld mới (hoặc ca mới bị declined) -> KHÔNG raise lại
    //    - Có thêm 1 upheld MỚI sau thời điểm dismiss -> RAISE lại
    // =========================================================================

    @Test
    @DisplayName("AC9: Đã DISMISSED mà tổng vẫn >= ngưỡng: không có upheld mới sau thời điểm dismiss thì KHÔNG raise lại; có upheld mới thì RAISE lại")
    void afterDismissOnlyNewUpheldComplaintAfterDismissTimeReRaisesFlag() {
        // Case A: 3 upheld complaints resolved BEFORE dismiss time (2026-11-09T10:00:00Z) -> must NOT re-raise
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_1)))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "reference": "KN000001",
                          "status": "RESOLVED",
                          "topic": "CONSULTATION",
                          "session_id": "%s",
                          "resolved_at": "2026-11-08T10:00:00Z",
                          "session": {"id": "%s", "pharmacist_id": "%s"}
                        }]
                        """.formatted(REPORT_1, SESSION_1, SESSION_1, PHARMACIST_1), MediaType.APPLICATION_JSON));

        expectSettings(1, 30);

        db.expect(requestTo(containsString("/rest/v1/reports?status=eq.RESOLVED")))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "reference": "KN000001",
                          "status": "RESOLVED",
                          "topic": "CONSULTATION",
                          "session_id": "%s",
                          "resolved_at": "2026-11-08T10:00:00Z",
                          "session": {"id": "%s", "pharmacist_id": "%s"}
                        }]
                        """.formatted(REPORT_1, SESSION_1, SESSION_1, PHARMACIST_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/payments?refund_reason=eq.COMPLAINT")))
                .andRespond(withSuccess("""
                        [{"id": "p1", "session_id": "%s", "status": "REFUNDED", "refund_reason": "COMPLAINT"}]
                        """.formatted(SESSION_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/report_assessments")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/pharmacist_flag_events")))
                .andRespond(withSuccess("""
                        [{
                          "id": "ev-dismiss",
                          "pharmacist_id": "%s",
                          "type": "DISMISSED",
                          "reason": "Đã xử lý nhắc nhở",
                          "actor_id": "%s",
                          "created_at": "2026-11-09T10:00:00Z"
                        }]
                        """.formatted(PHARMACIST_1, ADMIN_ID), MediaType.APPLICATION_JSON));

        flagService.onReportResolved(REPORT_1);
        verify(inbox, never()).record(anyString(), any(), any(), any(), any());

        // Case B: A NEW upheld complaint (REPORT_2) is resolved at 2026-11-10T02:00:00Z (AFTER dismiss time 2026-11-09T10:00:00Z) -> RE-RAISES!
        db.reset();
        db.expect(requestTo(containsString("/rest/v1/reports?id=eq." + REPORT_2)))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "reference": "KN000002",
                          "status": "RESOLVED",
                          "topic": "CONSULTATION",
                          "session_id": "%s",
                          "resolved_at": "2026-11-10T02:00:00Z",
                          "session": {"id": "%s", "pharmacist_id": "%s"}
                        }]
                        """.formatted(REPORT_2, SESSION_2, SESSION_2, PHARMACIST_1), MediaType.APPLICATION_JSON));

        expectSettings(1, 30);

        db.expect(requestTo(containsString("/rest/v1/reports?status=eq.RESOLVED")))
                .andRespond(withSuccess("""
                        [
                          {
                            "id": "%s",
                            "reference": "KN000001",
                            "status": "RESOLVED",
                            "topic": "CONSULTATION",
                            "session_id": "%s",
                            "resolved_at": "2026-11-08T10:00:00Z",
                            "session": {"id": "%s", "pharmacist_id": "%s"}
                          },
                          {
                            "id": "%s",
                            "reference": "KN000002",
                            "status": "RESOLVED",
                            "topic": "CONSULTATION",
                            "session_id": "%s",
                            "resolved_at": "2026-11-10T02:00:00Z",
                            "session": {"id": "%s", "pharmacist_id": "%s"}
                          }
                        ]
                        """.formatted(
                        REPORT_1, SESSION_1, SESSION_1, PHARMACIST_1,
                        REPORT_2, SESSION_2, SESSION_2, PHARMACIST_1
                ), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/payments?refund_reason=eq.COMPLAINT")))
                .andRespond(withSuccess("""
                        [
                          {"id": "p1", "session_id": "%s", "status": "REFUNDED", "refund_reason": "COMPLAINT"},
                          {"id": "p2", "session_id": "%s", "status": "REFUNDED", "refund_reason": "COMPLAINT"}
                        ]
                        """.formatted(SESSION_1, SESSION_2), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/report_assessments")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/pharmacist_flag_events")))
                .andRespond(withSuccess("""
                        [{
                          "id": "ev-dismiss",
                          "pharmacist_id": "%s",
                          "type": "DISMISSED",
                          "reason": "Đã xử lý nhắc nhở",
                          "actor_id": "%s",
                          "created_at": "2026-11-09T10:00:00Z"
                        }]
                        """.formatted(PHARMACIST_1, ADMIN_ID), MediaType.APPLICATION_JSON));

        db.expect(requestTo(DB + "/rpc/raise_pharmacist_flag"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.p_pharmacist_id").value(PHARMACIST_1))
                .andRespond(withSuccess("true", MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/users?role=eq.ADMIN&select=id")))
                .andRespond(withSuccess("[{\"id\":\"" + ADMIN_ID + "\"}]", MediaType.APPLICATION_JSON));

        flagService.onReportResolved(REPORT_2);
        verify(inbox, times(1)).record(eq(ADMIN_ID), isNull(), anyString(), anyString(), any());
    }

    // =========================================================================
    // 6. Danh sách dược sĩ & hàng chờ khiếu nại: lọc theo flagStatus & giảm số cần chú ý sau dismiss
    // =========================================================================

    @Test
    @DisplayName("GET /admin/pharmacists: trả upheldCount30d, flagStatus, stats.total_flagged và lọc theo flagStatus")
    void pharmacistListIncludesFlagFieldsAndSupportsFiltering() throws Exception {
        String adminAuth = authAs(ADMIN_ID, "ADMIN");

        db.expect(requestTo(containsString("/rest/v1/pharmacist_profiles")))
                .andRespond(withSuccess("""
                        [
                          {"user_id": "%s", "suspended": false, "on_duty": true, "years_experience": 5},
                          {"user_id": "%s", "suspended": false, "on_duty": false, "years_experience": 3}
                        ]
                        """.formatted(PHARMACIST_1, PHARMACIST_2), MediaType.APPLICATION_JSON));

        expectSettings(3, 30);

        db.expect(requestTo(containsString("/rest/v1/reports?status=eq.RESOLVED")))
                .andRespond(withSuccess("""
                        [{
                          "id": "%s",
                          "reference": "KN000001",
                          "status": "RESOLVED",
                          "topic": "CONSULTATION",
                          "session_id": "%s",
                          "resolved_at": "2026-11-08T10:00:00Z",
                          "session": {"id": "%s", "pharmacist_id": "%s"}
                        }]
                        """.formatted(REPORT_1, SESSION_1, SESSION_1, PHARMACIST_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/payments?refund_reason=eq.COMPLAINT")))
                .andRespond(withSuccess("""
                        [{"id": "p1", "session_id": "%s", "status": "REFUNDED", "refund_reason": "COMPLAINT"}]
                        """.formatted(SESSION_1), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/report_assessments")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // PHARMACIST_1 is FLAGGED, PHARMACIST_2 is DISMISSED
        db.expect(requestTo(containsString("/rest/v1/pharmacist_flag_events")))
                .andRespond(withSuccess("""
                        [
                          {"id": "ev1", "pharmacist_id": "%s", "type": "RAISED", "created_at": "2026-11-08T10:00:00Z"},
                          {"id": "ev2", "pharmacist_id": "%s", "type": "DISMISSED", "reason": "Đã xử lý xong", "created_at": "2026-11-09T10:00:00Z"}
                        ]
                        """.formatted(PHARMACIST_1, PHARMACIST_2), MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/pharmacists")
                        .param("flagStatus", "FLAGGED")
                        .header("Authorization", adminAuth))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.stats.total_flagged", is(1)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.flaggedCount", is(1)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data", hasSize(1)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].user_id", is(PHARMACIST_1)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].upheldCount30d", is(1)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].flagStatus", is("FLAGGED")));
    }

    @Test
    @DisplayName("GET /admin/reports: chỉ gắn cờ pharmacist_flagged=true khi dược sĩ đang FLAGGED (DISMISSED hoặc NONE thì false)")
    void reportQueueMarksPharmacistFlaggedOnlyWhenFlagged() throws Exception {
        String adminAuth = authAs(ADMIN_ID, "ADMIN");

        db.expect(requestTo(containsString("/rest/v1/reports")))
                .andRespond(withSuccess("""
                        [
                          {
                            "id": "%s",
                            "reporter_id": "%s",
                            "session_id": "%s",
                            "topic": "CONSULTATION",
                            "reason": "Khiếu nại 1",
                            "status": "OPEN",
                            "reference": "KN000001",
                            "created_at": "2026-11-09T10:00:00Z",
                            "session": {
                              "id": "%s",
                              "pharmacist": {"id": "%s", "full_name": "DS Flagged"}
                            }
                          },
                          {
                            "id": "%s",
                            "reporter_id": "%s",
                            "session_id": "%s",
                            "topic": "CONSULTATION",
                            "reason": "Khiếu nại 2",
                            "status": "OPEN",
                            "reference": "KN000002",
                            "created_at": "2026-11-09T11:00:00Z",
                            "session": {
                              "id": "%s",
                              "pharmacist": {"id": "%s", "full_name": "DS Dismissed"}
                            }
                          }
                        ]
                        """.formatted(
                        REPORT_1, PATIENT_ID, SESSION_1, SESSION_1, PHARMACIST_1,
                        REPORT_2, PATIENT_ID, SESSION_2, SESSION_2, PHARMACIST_2
                ), MediaType.APPLICATION_JSON));

        db.expect(requestTo(containsString("/rest/v1/pharmacist_flag_events")))
                .andRespond(withSuccess("""
                        [
                          {"id": "ev1", "pharmacist_id": "%s", "type": "RAISED", "created_at": "2026-11-08T10:00:00Z"},
                          {"id": "ev2", "pharmacist_id": "%s", "type": "DISMISSED", "reason": "Đã xử lý xong", "created_at": "2026-11-09T10:00:00Z"}
                        ]
                        """.formatted(PHARMACIST_1, PHARMACIST_2), MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/reports").header("Authorization", adminAuth))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.reports", hasSize(2)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.reports[0].pharmacist_flagged", is(true)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.reports[0].session.pharmacist.flagged", is(true)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.reports[1].pharmacist_flagged", is(false)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.reports[1].session.pharmacist.flagged", is(false)));
    }
}
