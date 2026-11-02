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

        // 3. Consultation sessions (tháng này: 3 phiên vào 01/10 (T5) và 04/10 (CN); tháng trước: 2 phiên)
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/consultation_sessions?select=created_at"),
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
                        org.hamcrest.Matchers.containsString("created_at.gte.2026-08-31T17:00:00Z"))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "0-0/2"));

        // 4. Payments PAID (tháng này: 3 giao dịch vào 01/10, 03/10, 05/10; tháng trước: 500000)
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/payments?select=amount,paid_at,payment_method,gateway"),
                        org.hamcrest.Matchers.containsString("status=eq.PAID"),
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
                        org.hamcrest.Matchers.containsString("status=eq.PAID"),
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
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/rest/v1/pharmacist_profiles?"),
                        org.hamcrest.Matchers.containsString("licence_expires_on=lt.2026-10-10"))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {"user_id":"p1","licence_number":"99/HN-CCHN","licence_expires_on":"2026-10-01","created_at":"2026-01-01T00:00:00Z"}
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
                .andExpect(jsonPath("$.needsAttention[4].items[0].id", is("p1")));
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
                        org.hamcrest.Matchers.containsString("/rest/v1/pharmacist_profiles?"),
                        org.hamcrest.Matchers.containsString("licence_expires_on=lt." + todayIso))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));
    }
}
