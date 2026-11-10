package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.service.DashboardService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.service.UserManagementService;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(DashboardController.class)
@Import({SecurityConfig.class, DashboardService.class, UserManagementService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "supabase.secret-key=sb_secret_test"
})
class DashboardControllerTest {

    static final String ADMIN = "00000000-0000-0000-0000-0000000000ad";
    static final String PATIENT = "11111111-1111-1111-1111-111111111111";
    static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    @Autowired
    MockMvc mvc;

    @Autowired
    DashboardService dashboardService;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    PharmacistService pharmacists;
    @MockitoBean
    FcmClient fcm;

    MockRestServiceServer db;
    JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, json);
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
        when(pharmacists.isAdmin(ADMIN)).thenReturn(true);
        when(pharmacists.isAdmin(PATIENT)).thenReturn(false);

        // Chạy tuần tự trên thread test để MockRestServiceServer kiểm tra deterministically
        dashboardService.setExecutor(Runnable::run);
    }

    private String as(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    @Test
    void nonAdminReceives403AndUnauthenticatedReceives401() throws Exception {
        mvc.perform(get("/admin/dashboard")).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/dashboard").header("Authorization", as(PATIENT)))
                .andExpect(status().isForbidden());
    }

    @Test
    void revenueCardTotalMatchesDailySeriesSumAndAllBlocksPopulate() throws Exception {
        // Giả lập thời điểm: 2026-10-05 10:00:00+07:00 (03:00:00Z)
        dashboardService.setClock(Clock.fixed(Instant.parse("2026-10-05T03:00:00Z"), VN_ZONE));

        // 1. Patients card (total + newThisMonth)
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/users?"),
                        org.hamcrest.Matchers.containsString("role=eq.PATIENT"),
                        org.hamcrest.Matchers.containsString("deleted_at=is.null"),
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("created_at")))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "0-0/120"));
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/users?"),
                        org.hamcrest.Matchers.containsString("role=eq.PATIENT"),
                        org.hamcrest.Matchers.containsString("deleted_at=is.null"),
                        org.hamcrest.Matchers.containsString("created_at.gte.2026-09-30T17:00:00Z"))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "0-0/15"));

        // 2. Pharmacists card (active + onDuty)
        db.expect(requestTo("https://example.supabase.co/rest/v1/pharmacist_profiles?select=user_id&suspended=eq.false"))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "0-0/18"));
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/pharmacist_profiles?"),
                        org.hamcrest.Matchers.containsString("suspended=eq.false"),
                        org.hamcrest.Matchers.containsString("on_duty=eq.true"))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "0-0/6"));

        // 3. Consultation sessions COMPLETED (tháng này: 3 phiên vào 01/10 (T5) và 04/10 (CN); tháng trước: 2 phiên)
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/consultation_sessions?select=created_at"),
                        org.hamcrest.Matchers.containsString("status=eq.COMPLETED"),
                        org.hamcrest.Matchers.containsString("created_at.gte.2026-09-30T17:00:00Z"))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {"created_at": "2026-10-01T01:00:00Z"},
                          {"created_at": "2026-10-01T08:30:00Z"},
                          {"created_at": "2026-10-04T12:00:00Z"}
                        ]
                        """, MediaType.APPLICATION_JSON));
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/consultation_sessions?select=id"),
                        org.hamcrest.Matchers.containsString("status=eq.COMPLETED"),
                        org.hamcrest.Matchers.containsString("created_at.gte.2026-08-31T17:00:00Z"))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "0-0/2"));

        // 4. Payments hợp lệ (gói đăng ký PAID + tư vấn SETTLED)
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/payments?select=amount,paid_at,payment_method,gateway"),
                        org.hamcrest.Matchers.containsString("purpose.eq.CONSULTATION,status.eq.SETTLED"),
                        org.hamcrest.Matchers.containsString("status.eq.PAID"),
                        org.hamcrest.Matchers.containsString("paid_at.gte.2026-09-30T17:00:00Z"))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {"amount": 199000, "paid_at": "2026-09-30T18:00:00Z", "payment_method": "VNPAY", "gateway": "VNPAY"},
                          {"amount": 399000, "paid_at": "2026-10-03T05:00:00Z", "payment_method": null, "gateway": "MOMO"},
                          {"amount": 199000, "paid_at": "2026-10-05T01:00:00Z", "payment_method": "VNPAY", "gateway": "VNPAY"}
                        ]
                        """, MediaType.APPLICATION_JSON));
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/payments?select=amount,paid_at"),
                        org.hamcrest.Matchers.containsString("purpose.eq.CONSULTATION,status.eq.SETTLED"),
                        org.hamcrest.Matchers.containsString("status.eq.PAID"),
                        org.hamcrest.Matchers.containsString("paid_at.gte.2026-08-31T17:00:00Z"))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {"amount": 500000, "paid_at": "2026-09-15T05:00:00Z"}
                        ]
                        """, MediaType.APPLICATION_JSON));

        // 5. needsAttention (5 bảng, tối đa 5 dòng mỗi mục)
        expectEmptyNeedsAttention("2026-10-05");

        MvcResult res = mvc.perform(get("/admin/dashboard").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cards.patients.total", is(120)))
                .andExpect(jsonPath("$.cards.patients.newThisMonth", is(15)))
                .andExpect(jsonPath("$.cards.pharmacists.total", is(18)))
                .andExpect(jsonPath("$.cards.pharmacists.onDuty", is(6)))
                .andExpect(jsonPath("$.cards.sessions.total", is(3)))
                .andExpect(jsonPath("$.cards.sessions.previousMonth", is(2)))
                .andExpect(jsonPath("$.cards.sessions.growthPercent", is(50.0)))
                .andExpect(jsonPath("$.cards.revenue.total", is(797000)))
                .andExpect(jsonPath("$.cards.revenue.previousMonth", is(500000)))
                .andExpect(jsonPath("$.cards.revenue.growthPercent", is(59.4)))
                .andExpect(jsonPath("$.dailySeries", hasSize(5))) // Từ 01/10 đến 05/10
                .andExpect(jsonPath("$.paymentMethods", hasSize(2)))
                .andExpect(jsonPath("$.paymentMethods[0].method", is("VNPAY")))
                .andExpect(jsonPath("$.paymentMethods[0].count", is(2)))
                .andExpect(jsonPath("$.paymentMethods[1].method", is("MOMO")))
                .andExpect(jsonPath("$.paymentMethods[1].count", is(1)))
                .andExpect(jsonPath("$.sessionsByWeekday", hasSize(7)))
                .andExpect(jsonPath("$.needsAttention", hasSize(5)))
                .andReturn();

        // Kiểm tra bất biến: Tổng doanh thu trên thẻ == Tổng doanh thu trong dailySeries
        JsonNode root = json.readTree(res.getResponse().getContentAsString());
        BigDecimal cardRevenue = root.path("cards").path("revenue").path("total").decimalValue();
        BigDecimal seriesRevenueSum = BigDecimal.ZERO;
        for (JsonNode day : root.path("dailySeries")) {
            seriesRevenueSum = seriesRevenueSum.add(day.path("revenue").decimalValue());
        }
        assertEquals(0, cardRevenue.compareTo(seriesRevenueSum),
                "Tổng doanh thu ở thẻ phải khớp tuyệt đối với tổng dailySeries.revenue");
        db.verify();
    }

    @Test
    void firstDayOfMonthAndEmptyMonthDoNotDivideByZero() throws Exception {
        // Ngày đầu tháng: 2026-10-01 00:05:00 giờ VN (2026-09-30T17:05:00Z), tháng không có dữ liệu
        dashboardService.setClock(Clock.fixed(Instant.parse("2026-09-30T17:05:00Z"), VN_ZONE));

        expectZeroCountsAndEmptyData("2026-10-01");

        mvc.perform(get("/admin/dashboard").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cards.sessions.total", is(0)))
                .andExpect(jsonPath("$.cards.sessions.previousMonth", is(0)))
                .andExpect(jsonPath("$.cards.sessions.growthPercent").value(nullValue()))
                .andExpect(jsonPath("$.cards.revenue.total", is(0)))
                .andExpect(jsonPath("$.cards.revenue.previousMonth", is(0)))
                .andExpect(jsonPath("$.cards.revenue.growthPercent").value(nullValue()))
                .andExpect(jsonPath("$.dailySeries", hasSize(1))) // Ngày đầu tháng chỉ có 1 điểm (2026-10-01)
                .andExpect(jsonPath("$.dailySeries[0].date", is("2026-10-01")))
                .andExpect(jsonPath("$.dailySeries[0].sessions", is(0)))
                .andExpect(jsonPath("$.dailySeries[0].revenue", is(0)))
                .andExpect(jsonPath("$.paymentMethods", hasSize(0)))
                .andExpect(jsonPath("$.sessionsByWeekday", hasSize(7)));
        db.verify();
    }

    @Test
    void lastDayOfMonthGeneratesAllDaysOfMonth() throws Exception {
        // Ngày cuối tháng: 2026-10-31 23:30:00 giờ VN (2026-10-31T16:30:00Z)
        dashboardService.setClock(Clock.fixed(Instant.parse("2026-10-31T16:30:00Z"), VN_ZONE));

        expectZeroCountsAndEmptyData("2026-10-31");

        mvc.perform(get("/admin/dashboard").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dailySeries", hasSize(31)))
                .andExpect(jsonPath("$.dailySeries[0].date", is("2026-10-01")))
                .andExpect(jsonPath("$.dailySeries[30].date", is("2026-10-31")));
        db.verify();
    }

    @Test
    void partialBlockFailureReturnsNullForFailedBlockOnly() throws Exception {
        dashboardService.setClock(Clock.fixed(Instant.parse("2026-10-10T03:00:00Z"), VN_ZONE));

        // Cho phép khối patients bị lỗi 500 từ Supabase, các khối khác vẫn thành công
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/users")))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        db.expect(requestTo("https://example.supabase.co/rest/v1/pharmacist_profiles?select=user_id&suspended=eq.false"))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "0-0/5"));
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/pharmacist_profiles?"),
                        org.hamcrest.Matchers.containsString("on_duty=eq.true"))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "0-0/2"));

        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/consultation_sessions?select=created_at")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/consultation_sessions?select=id")))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));

        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/payments?select=amount,paid_at,payment_method,gateway")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/payments?select=amount,paid_at&")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        expectEmptyNeedsAttention("2026-10-10");

        mvc.perform(get("/admin/dashboard").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cards.patients").value(nullValue()))
                .andExpect(jsonPath("$.cards.pharmacists.total", is(5)))
                .andExpect(jsonPath("$.cards.pharmacists.onDuty", is(2)))
                .andExpect(jsonPath("$.needsAttention", hasSize(5)));
    }

    @Test
    void needsAttentionCapsItemsAtFiveWhileReportingExactCount() throws Exception {
        dashboardService.setClock(Clock.fixed(Instant.parse("2026-10-10T03:00:00Z"), VN_ZONE));

        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/users?"),
                        org.hamcrest.Matchers.containsString("role=eq.PATIENT"),
                        org.hamcrest.Matchers.containsString("deleted_at=is.null"),
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("created_at")))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/users?"),
                        org.hamcrest.Matchers.containsString("created_at.gte."))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));

        db.expect(requestTo("https://example.supabase.co/rest/v1/pharmacist_profiles?select=user_id&suspended=eq.false"))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/pharmacist_profiles?"),
                        org.hamcrest.Matchers.containsString("on_duty=eq.true"))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));

        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/consultation_sessions?select=created_at")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/consultation_sessions?select=id")))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));

        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/payments?select=amount,paid_at,payment_method,gateway")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/payments?select=amount,paid_at&")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // pharmacist_applications trả về 6 dòng nhưng Content-Range báo tổng 12 -> items bị giới hạn tối đa 5 dòng, count = 12
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/pharmacist_applications?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {"id":"a1","licence_number":"01/HCM-CCHN","created_at":"2026-10-10T01:00:00Z"},
                          {"id":"a2","licence_number":"02/HCM-CCHN","created_at":"2026-10-09T01:00:00Z"},
                          {"id":"a3","licence_number":"03/HCM-CCHN","created_at":"2026-10-08T01:00:00Z"},
                          {"id":"a4","licence_number":"04/HCM-CCHN","created_at":"2026-10-07T01:00:00Z"},
                          {"id":"a5","licence_number":"05/HCM-CCHN","created_at":"2026-10-06T01:00:00Z"},
                          {"id":"a6","licence_number":"06/HCM-CCHN","created_at":"2026-10-05T01:00:00Z"}
                        ]
                        """, MediaType.APPLICATION_JSON).header("Content-Range", "0-4/12"));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/pharmacist_fee_change_requests?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/withdraw_requests?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/reports?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));
        // EXPIRED_LICENCES giờ đếm chứng chỉ KHÔNG phải CCHN đã quá hạn, không đọc licence_expires_on.
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/pharmacist_credentials?"),
                        org.hamcrest.Matchers.containsString("kind=neq.CCHN"),
                        org.hamcrest.Matchers.containsString("expires_on=lt.2026-10-10"),
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("licence_expires_on")))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {"id":"c1","user_id":"p1","kind":"CME","title":"CME 2025","expires_on":"2026-10-01","created_at":"2026-01-01T00:00:00Z"}
                        ]
                        """, MediaType.APPLICATION_JSON).header("Content-Range", "0-0/1"));

        mvc.perform(get("/admin/dashboard").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.needsAttention[0].type", is("PHARMACIST_APPLICATIONS")))
                .andExpect(jsonPath("$.needsAttention[0].count", is(12)))
                .andExpect(jsonPath("$.needsAttention[0].items", hasSize(5)))
                .andExpect(jsonPath("$.needsAttention[0].items[0].id", is("a1")))
                .andExpect(jsonPath("$.needsAttention[0].items[0].label", is("Hồ sơ CCHN: 01/HCM-CCHN")))
                .andExpect(jsonPath("$.needsAttention[1].type", is("FEE_CHANGE_REQUESTS")))
                .andExpect(jsonPath("$.needsAttention[4].type", is("EXPIRED_LICENCES")))
                .andExpect(jsonPath("$.needsAttention[4].count", is(1)))
                .andExpect(jsonPath("$.needsAttention[4].items[0].id", is("p1")))
                .andExpect(jsonPath("$.needsAttention[4].items[0].label", is("CME 2025 (hết hạn 2026-10-01)")));
        db.verify();
    }

    private void expectZeroCountsAndEmptyData(String todayIso) {
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/users?"),
                        org.hamcrest.Matchers.containsString("role=eq.PATIENT"),
                        org.hamcrest.Matchers.containsString("deleted_at=is.null"),
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("created_at")))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/users?"),
                        org.hamcrest.Matchers.containsString("created_at.gte."))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));

        db.expect(requestTo("https://example.supabase.co/rest/v1/pharmacist_profiles?select=user_id&suspended=eq.false"))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/pharmacist_profiles?"),
                        org.hamcrest.Matchers.containsString("on_duty=eq.true"))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));

        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/consultation_sessions?select=created_at")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/consultation_sessions?select=id")))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/0"));

        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/payments?select=amount,paid_at,payment_method,gateway")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/payments?select=amount,paid_at&")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        expectEmptyNeedsAttention(todayIso);
    }

    // =========================================================================
    // Kiểm thử GET /admin/dashboard/sessions & GET /admin/dashboard/revenue
    // =========================================================================

    @Test
    void timeFilterEndpointsRejectNonAdminWith403AndUnauthenticatedWith401() throws Exception {
        mvc.perform(get("/admin/dashboard/sessions?granularity=day"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/dashboard/revenue?granularity=month"))
                .andExpect(status().isUnauthorized());

        mvc.perform(get("/admin/dashboard/sessions?granularity=day").header("Authorization", as(PATIENT)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/admin/dashboard/revenue?granularity=month").header("Authorization", as(PATIENT)))
                .andExpect(status().isForbidden());
    }

    @Test
    void timeFilterEndpointsReturn400OnInvalidGranularityOrAnchor() throws Exception {
        dashboardService.setClock(Clock.fixed(Instant.parse("2026-11-05T03:00:00Z"), VN_ZONE));
        String auth = as(ADMIN);

        // Thiếu hoặc sai granularity
        mvc.perform(get("/admin/dashboard/sessions").header("Authorization", auth))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/dashboard/sessions?granularity=hour").header("Authorization", auth))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/dashboard/revenue").header("Authorization", auth))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/dashboard/revenue?granularity=day").header("Authorization", auth))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/dashboard/revenue?granularity=week").header("Authorization", auth))
                .andExpect(status().isBadRequest());

        // Sai anchor
        mvc.perform(get("/admin/dashboard/sessions?granularity=day&anchor=not-a-date").header("Authorization", auth))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/dashboard/sessions?granularity=day&anchor=2026-02-30").header("Authorization", auth))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/dashboard/sessions?granularity=day&anchor=2026-10").header("Authorization", auth))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/dashboard/revenue?granularity=month&anchor=2026").header("Authorization", auth))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/dashboard/revenue?granularity=month&anchor=2026-13").header("Authorization", auth))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/dashboard/revenue?granularity=year&anchor=abcd").header("Authorization", auth))
                .andExpect(status().isBadRequest());
    }

    @Test
    void sessionsDayWeekMonthYearReturn30And12And12And5BucketsWithZeroFillAndCompletedKpi() throws Exception {
        // Giả lập hôm nay: Thứ Năm 2026-11-05 giờ VN
        dashboardService.setClock(Clock.fixed(Instant.parse("2026-11-05T03:00:00Z"), VN_ZONE));
        String auth = as(ADMIN);

        // 1. day = 30 ngày (2026-10-07 đến 2026-11-05)
        db.expect(requestTo("https://example.supabase.co/rest/v1/rpc/get_dashboard_sessions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {
                          "granularity": "day",
                          "from": "2026-10-07",
                          "to": "2026-11-05",
                          "buckets": [
                            {"start": "2026-11-01", "label": "01/11", "completed": 4, "cancelled": 1, "expired": 2, "active": 1, "total": 8},
                            {"start": "2026-11-05", "label": "05/11", "completed": 2, "cancelled": 0, "expired": 0, "active": 1, "total": 3}
                          ],
                          "total": 6,
                          "previousTotal": 4,
                          "growthPercent": 50.0
                        }
                        """, MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/dashboard/sessions?granularity=day&anchor=2026-11-05").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.granularity", is("day")))
                .andExpect(jsonPath("$.from", is("2026-10-07")))
                .andExpect(jsonPath("$.to", is("2026-11-05")))
                .andExpect(jsonPath("$.buckets", hasSize(30)))
                .andExpect(jsonPath("$.buckets[0].start", is("2026-10-07")))
                .andExpect(jsonPath("$.buckets[0].completed", is(0)))
                .andExpect(jsonPath("$.buckets[0].total", is(0)))
                .andExpect(jsonPath("$.buckets[25].start", is("2026-11-01")))
                .andExpect(jsonPath("$.buckets[25].completed", is(4)))
                .andExpect(jsonPath("$.buckets[25].cancelled", is(1)))
                .andExpect(jsonPath("$.buckets[25].expired", is(2)))
                .andExpect(jsonPath("$.buckets[25].active", is(1)))
                .andExpect(jsonPath("$.buckets[25].total", is(8)))
                .andExpect(jsonPath("$.buckets[29].start", is("2026-11-05")))
                .andExpect(jsonPath("$.buckets[29].completed", is(2)))
                .andExpect(jsonPath("$.total", is(6))) // KPI total = tổng số phiên COMPLETED (4 + 2)
                .andExpect(jsonPath("$.previousTotal", is(4)))
                .andExpect(jsonPath("$.growthPercent", is(50.0)));

        // 2. week = 12 tuần (Thứ Hai đến Chủ Nhật, tuần chứa 2026-11-05 bắt đầu Thứ Hai 2026-11-02 -> Chủ Nhật 2026-11-08)
        db.reset();
        db.expect(requestTo("https://example.supabase.co/rest/v1/rpc/get_dashboard_sessions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {
                          "granularity": "week",
                          "buckets": [],
                          "total": 0,
                          "previousTotal": 0,
                          "growthPercent": null
                        }
                        """, MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/dashboard/sessions?granularity=week&anchor=2026-11-05").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.granularity", is("week")))
                .andExpect(jsonPath("$.from", is("2026-08-17"))) // 11 tuần trước 2026-11-02 (Thứ Hai)
                .andExpect(jsonPath("$.to", is("2026-11-08")))   // Chủ Nhật của tuần chứa anchor
                .andExpect(jsonPath("$.buckets", hasSize(12)))
                .andExpect(jsonPath("$.buckets[0].start", is("2026-08-17")))
                .andExpect(jsonPath("$.buckets[11].start", is("2026-11-02")))
                .andExpect(jsonPath("$.buckets[11].label", is("02/11 - 08/11")))
                .andExpect(jsonPath("$.total", is(0)))
                .andExpect(jsonPath("$.previousTotal", is(0)))
                .andExpect(jsonPath("$.growthPercent").value(nullValue()));

        // 3. month = 12 tháng (2025-12-01 đến 2026-11-30)
        db.reset();
        db.expect(requestTo("https://example.supabase.co/rest/v1/rpc/get_dashboard_sessions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {
                          "granularity": "month",
                          "buckets": [
                            {"start": "2026-11-01", "label": "11/2026", "completed": 10, "cancelled": 2, "expired": 1, "active": 0, "total": 13}
                          ],
                          "total": 10,
                          "previousTotal": 8,
                          "growthPercent": 25.0
                        }
                        """, MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/dashboard/sessions?granularity=month&anchor=2026-11-05").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.granularity", is("month")))
                .andExpect(jsonPath("$.from", is("2025-12-01")))
                .andExpect(jsonPath("$.to", is("2026-11-30")))
                .andExpect(jsonPath("$.buckets", hasSize(12)))
                .andExpect(jsonPath("$.buckets[11].start", is("2026-11-01")))
                .andExpect(jsonPath("$.buckets[11].label", is("11/2026")))
                .andExpect(jsonPath("$.buckets[11].completed", is(10)))
                .andExpect(jsonPath("$.total", is(10)))
                .andExpect(jsonPath("$.previousTotal", is(8)))
                .andExpect(jsonPath("$.growthPercent", is(25.0)));

        // 4. year = 5 năm (2022-01-01 đến 2026-12-31)
        db.reset();
        db.expect(requestTo("https://example.supabase.co/rest/v1/rpc/get_dashboard_sessions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {
                          "granularity": "year",
                          "buckets": [
                            {"start": "2026-01-01", "label": "2026", "completed": 150, "cancelled": 20, "expired": 10, "active": 5, "total": 185}
                          ],
                          "total": 150,
                          "previousTotal": 100,
                          "growthPercent": 50.0
                        }
                        """, MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/dashboard/sessions?granularity=year&anchor=2026-11-05").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.granularity", is("year")))
                .andExpect(jsonPath("$.from", is("2022-01-01")))
                .andExpect(jsonPath("$.to", is("2026-12-31")))
                .andExpect(jsonPath("$.buckets", hasSize(5)))
                .andExpect(jsonPath("$.buckets[0].start", is("2022-01-01")))
                .andExpect(jsonPath("$.buckets[4].start", is("2026-01-01")))
                .andExpect(jsonPath("$.buckets[4].completed", is(150)))
                .andExpect(jsonPath("$.total", is(150)))
                .andExpect(jsonPath("$.previousTotal", is(100)))
                .andExpect(jsonPath("$.growthPercent", is(50.0)));

        db.verify();
    }

    @Test
    void revenueMonthAndYearComputePlatformAndCommissionAndClampFutureAnchor() throws Exception {
        // Giả lập thời điểm: 2026-11-01 00:30:00 giờ VN (tức 2026-10-31T17:30:00Z) -> thuộc tháng 11/2026 theo giờ VN
        dashboardService.setClock(Clock.fixed(Instant.parse("2026-10-31T17:30:00Z"), VN_ZONE));
        String auth = as(ADMIN);

        // Anchor ở tương lai (2028-05) -> tự lùi về kỳ hiện tại (2026-11-01)
        db.expect(requestTo("https://example.supabase.co/rest/v1/rpc/get_dashboard_revenue"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.p_granularity").value("month"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.p_anchor").value("2026-11-01"))
                .andRespond(withSuccess("""
                        {
                          "granularity": "month",
                          "from": "2025-12-01",
                          "to": "2026-11-30",
                          "buckets": [
                            {
                              "start": "2026-11-01",
                              "label": "11/2026",
                              "subscription": 199000,
                              "consultationGross": 200000,
                              "consultationCommission": 60000,
                              "total": 399000,
                              "platform": 259000
                            }
                          ],
                          "total": 399000,
                          "previousTotal": 0,
                          "growthPercent": null
                        }
                        """, MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/dashboard/revenue?granularity=month&anchor=2028-05").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.granularity", is("month")))
                .andExpect(jsonPath("$.from", is("2025-12-01")))
                .andExpect(jsonPath("$.to", is("2026-11-30")))
                .andExpect(jsonPath("$.buckets", hasSize(12)))
                .andExpect(jsonPath("$.buckets[0].start", is("2025-12-01")))
                .andExpect(jsonPath("$.buckets[0].total", is(0)))
                .andExpect(jsonPath("$.buckets[11].start", is("2026-11-01")))
                .andExpect(jsonPath("$.buckets[11].subscription", is(199000)))
                .andExpect(jsonPath("$.buckets[11].consultationGross", is(200000)))
                .andExpect(jsonPath("$.buckets[11].consultationCommission", is(60000)))
                .andExpect(jsonPath("$.buckets[11].total", is(399000)))
                .andExpect(jsonPath("$.buckets[11].platform", is(259000)))
                .andExpect(jsonPath("$.total", is(399000)))
                .andExpect(jsonPath("$.previousTotal", is(0)))
                .andExpect(jsonPath("$.growthPercent").value(nullValue()));

        // Kỳ năm (5 năm: 2022 - 2026) và kiểm tra cache Caffeine 5 phút + phản hồi < 2s
        db.reset();
        db.expect(org.springframework.test.web.client.ExpectedCount.once(),
                        requestTo("https://example.supabase.co/rest/v1/rpc/get_dashboard_revenue"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.p_granularity").value("year"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.p_anchor").value("2026-01-01"))
                .andRespond(withSuccess("""
                        {
                          "granularity": "year",
                          "buckets": [
                            {
                              "start": "2026-01-01",
                              "label": "2026",
                              "subscription": 1000000,
                              "consultationGross": 500000,
                              "consultationCommission": 125000,
                              "total": 1500000,
                              "platform": 1125000
                            }
                          ],
                          "total": 1500000,
                          "previousTotal": 1000000,
                          "growthPercent": 50.0
                        }
                        """, MediaType.APPLICATION_JSON));

        // Lần gọi 1: nạp vào cache
        mvc.perform(get("/admin/dashboard/revenue?granularity=year&anchor=2026").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.buckets", hasSize(5)))
                .andExpect(jsonPath("$.buckets[4].platform", is(1125000)))
                .andExpect(jsonPath("$.total", is(1500000)))
                .andExpect(jsonPath("$.growthPercent", is(50.0)));

        // Lần gọi 2 (cùng kỳ sau khi lùi anchor tương lai 2030 -> 2026): lấy từ Caffeine cache, không gọi lại DB, < 2s
        long t0 = System.nanoTime();
        mvc.perform(get("/admin/dashboard/revenue?granularity=year&anchor=2030").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.buckets", hasSize(5)))
                .andExpect(jsonPath("$.total", is(1500000)));
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
        org.junit.jupiter.api.Assertions.assertTrue(elapsedMs < 2000,
                "Phản hồi kỳ năm khi cache ấm phải dưới 2 giây, thực tế: " + elapsedMs + "ms");

        db.verify();
    }

    private void expectEmptyNeedsAttention(String todayIso) {
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/pharmacist_applications?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/pharmacist_fee_change_requests?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/withdraw_requests?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/reports?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/pharmacist_credentials?"),
                        org.hamcrest.Matchers.containsString("kind=neq.CCHN"),
                        org.hamcrest.Matchers.containsString("expires_on=lt." + todayIso),
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("licence_expires_on")))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));
    }
}
