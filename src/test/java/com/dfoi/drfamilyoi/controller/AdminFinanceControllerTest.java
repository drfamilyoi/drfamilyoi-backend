package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.payment.AdminPaymentService;
import com.dfoi.drfamilyoi.payment.PayoutService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** DFOI-16/17 admin endpoints and the payout jobs, over a scripted PostgREST. */
@WebMvcTest(AdminFinanceController.class)
@Import({SecurityConfig.class, PayoutService.class, AdminPaymentService.class, ConsultationRpc.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class AdminFinanceControllerTest {

    static final String ADMIN = "00000000-0000-0000-0000-0000000000ad";
    static final String PHARM = "00000000-0000-0000-0000-0000000000a1";
    static final String USER = "00000000-0000-0000-0000-00000000000a";
    static final String PAYOUT = "22222222-2222-2222-2222-222222222222";
    static final String DB = "https://example.supabase.co/rest/v1";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    FcmClient fcm;
    @MockitoBean
    PharmacistService pharmacists;
    @MockitoBean
    ReminderJob jobs;

    MockRestServiceServer db;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
        when(fcm.send(any())).thenReturn(true);
        when(pharmacists.isAdmin(ADMIN)).thenReturn(true);
        when(jobs.cronAuthorised(anyString())).thenAnswer(inv -> "s3cret".equals(inv.getArgument(0)));
    }

    private String as(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    /** The decoded query string contains [text] (PostgREST filters are percent-encoded on the wire). */
    private static RequestMatcher query(String text) {
        return request -> {
            String q = URLDecoder.decode(request.getURI().getRawQuery(), StandardCharsets.UTF_8);
            assertTrue(q.contains(text), "query " + q + " should contain " + text);
        };
    }

    private static String payoutRow(String status, String display) {
        return "{\"id\":\"" + PAYOUT + "\",\"pharmacist_id\":\"" + PHARM + "\",\"period\":\"2026-09-01\",\"payable_calls\":3,"
                + "\"rate_vnd\":30000,\"amount_vnd\":90000,\"due_date\":\"2026-10-05\",\"status\":\"" + status + "\","
                + "\"display_status\":\"" + display + "\",\"paid_at\":null,\"recorded_by\":null,\"bank_snapshot\":null,"
                + "\"created_at\":\"2026-10-01T00:00:00+00:00\"}";
    }

    private void expectDetailReads(String status) {
        db.expect(once(), requestTo(startsWith(DB + "/pharmacist_payout_status")))
                .andExpect(query("id=eq." + PAYOUT))
                .andRespond(withSuccess("[" + payoutRow(status, status) + "]", MediaType.APPLICATION_JSON));
        db.expect(ExpectedCount.manyTimes(), requestTo(startsWith(DB + "/users")))
                .andRespond(withSuccess("[{\"id\":\"" + PHARM + "\",\"full_name\":\"DS P\",\"email\":\"p@x\",\"fcm_token\":\"tok-p\"}]",
                        MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/payout_accounts")))
                .andExpect(query("status=eq.VERIFIED"))
                .andRespond(withSuccess("[{\"bank_name\":\"Vietcombank\",\"bank_bin\":\"970436\",\"account_number\":\"0011\","
                        + "\"account_holder_name\":\"NGUYEN P\"}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/payable_calls")))
                // September in Vietnam starts 2026-08-31T17:00Z — never a '+07:00' on the wire.
                .andExpect(query("ended_at.gte.2026-08-31T17:00:00Z"))
                .andExpect(query("ended_at.lt.2026-09-30T17:00:00Z"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
    }

    @Test
    void everyAdminEndpointRefusesNonAdmins() throws Exception {
        String auth = as(USER);
        for (String path : new String[]{"/admin/payouts", "/admin/payments", "/admin/payouts/" + PAYOUT, "/admin/payments/" + PAYOUT}) {
            mvc.perform(get(path).header("Authorization", auth)).andExpect(status().isForbidden());
        }
        mvc.perform(post("/admin/payouts/" + PAYOUT + "/paid").header("Authorization", auth)).andExpect(status().isForbidden());
        db.verify();   // nothing reached PostgREST
    }

    @Test
    void payoutListFiltersAndPagesServerSide() throws Exception {
        db.expect(once(), requestTo(startsWith(DB + "/pharmacist_payout_status")))
                .andExpect(query("period=eq.2026-09-01"))
                .andExpect(query("display_status=eq.OVERDUE"))
                .andExpect(query("limit=10"))
                .andExpect(query("offset=10"))
                .andExpect(MockRestRequestMatchers.header("Prefer", "count=exact"))
                .andRespond(withSuccess("[" + payoutRow("PENDING", "OVERDUE") + "]", MediaType.APPLICATION_JSON)
                        .headers(headers("10-10/11")));
        db.expect(once(), requestTo(startsWith(DB + "/users")))
                .andRespond(withSuccess("[{\"id\":\"" + PHARM + "\",\"full_name\":\"DS P\",\"email\":\"p@x\"}]", MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/payouts").header("Authorization", as(ADMIN))
                        .param("period", "2026-09").param("status", "OVERDUE").param("page", "1").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].display_status").value("OVERDUE"))
                .andExpect(jsonPath("$.content[0].pharmacist.full_name").value("DS P"))
                .andExpect(jsonPath("$.total").value(11))
                .andExpect(jsonPath("$.totalPages").value(2));
        db.verify();
    }

    @Test
    void badFiltersAre400() throws Exception {
        String auth = as(ADMIN);
        mvc.perform(get("/admin/payouts").header("Authorization", auth).param("status", "LATE")).andExpect(status().isBadRequest());
        mvc.perform(get("/admin/payouts").header("Authorization", auth).param("period", "09-2026")).andExpect(status().isBadRequest());
        mvc.perform(get("/admin/payouts").header("Authorization", auth).param("size", "500")).andExpect(status().isBadRequest());
        mvc.perform(get("/admin/payments").header("Authorization", auth).param("package", "FREE")).andExpect(status().isBadRequest());
        mvc.perform(get("/admin/payments").header("Authorization", auth).param("from", "2026-10-09").param("to", "2026-10-01"))
                .andExpect(status().isBadRequest());
        db.verify();
    }

    @Test
    void recordingAPayoutPushesThePharmacistAndReturnsTheDetail() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/record_payout_paid"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_payout").value(PAYOUT))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_admin").value(ADMIN))
                .andRespond(withSuccess(payoutRow("PAID", "PAID"), MediaType.APPLICATION_JSON));
        expectDetailReads("PAID");

        mvc.perform(post("/admin/payouts/" + PAYOUT + "/paid").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.verifiedBank.account_number").value("0011"));
        db.verify();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("tok-p", sent.getValue().token());
        assertEquals("Đã thanh toán kỳ tháng 09/2026", sent.getValue().title());
        assertTrue(sent.getValue().body().startsWith("90.000₫"), sent.getValue().body());
    }

    @Test
    void recordingTwiceIs409AndWithoutAVerifiedAccountIs422() throws Exception {
        String auth = as(ADMIN);
        db.expect(once(), requestTo(DB + "/rpc/record_payout_paid"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"payout " + PAYOUT + " already paid\"}"));
        mvc.perform(post("/admin/payouts/" + PAYOUT + "/paid").header("Authorization", auth)).andExpect(status().isConflict());
        db.verify();
        db.reset();
        db.expect(once(), requestTo(DB + "/rpc/record_payout_paid"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"no verified bank account\"}"));
        mvc.perform(post("/admin/payouts/" + PAYOUT + "/paid").header("Authorization", auth))
                .andExpect(status().isUnprocessableContent());
        db.verify();
        verify(fcm, never()).send(any());
    }

    @Test
    void paymentSearchMatchesReferenceOrPayerAndUsesVietnamDays() throws Exception {
        db.expect(once(), requestTo(startsWith(DB + "/users?select=id&")))
                .andExpect(query("email.ilike.*lan*"))
                .andRespond(withSuccess("[{\"id\":\"" + USER + "\"}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/payments")))
                .andExpect(query("package=not.is.null"))
                .andExpect(query("or=(reference.ilike.*lan*,patient_id.in.(" + USER + "))"))
                .andExpect(query("created_at.gte.2026-09-30T17:00:00Z"))
                .andExpect(query("created_at.lt.2026-10-09T17:00:00Z"))
                .andExpect(query("gateway=eq.MOMO"))
                .andRespond(withSuccess("[{\"id\":\"p1\",\"patient_id\":\"" + USER + "\",\"reference\":\"DFOI7\",\"package\":\"GOLD\","
                        + "\"gateway\":\"MOMO\",\"amount\":399999,\"status\":\"PAID\"}]", MediaType.APPLICATION_JSON)
                        .headers(headers("0-0/1")));
        db.expect(once(), requestTo(startsWith(DB + "/users?select=id,full_name")))
                .andRespond(withSuccess("[{\"id\":\"" + USER + "\",\"full_name\":\"Lan\",\"email\":\"lan@x\"}]", MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/payments").header("Authorization", as(ADMIN))
                        .param("q", "lan").param("from", "2026-10-01").param("to", "2026-10-09").param("gateway", "MOMO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].reference").value("DFOI7"))
                .andExpect(jsonPath("$.content[0].user.email").value("lan@x"))
                .andExpect(jsonPath("$.total").value(1));
        db.verify();
    }

    @Test
    void jobsNeedTheCronSecret() throws Exception {
        mvc.perform(post("/jobs/payouts/compute")).andExpect(status().isUnauthorized());
        mvc.perform(post("/jobs/payouts/overdue").header("X-Cron-Secret", "wrong")).andExpect(status().isUnauthorized());
        db.verify();
    }

    @Test
    void computeTakesAMonthAndRefusesAnOpenOne() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/compute_monthly_payouts"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_period").value("2026-09-01"))
                .andRespond(withSuccess("4", MediaType.APPLICATION_JSON));
        mvc.perform(post("/jobs/payouts/compute").header("X-Cron-Secret", "s3cret").param("period", "2026-09"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(4));
        db.verify();
        db.reset();
        db.expect(once(), requestTo(DB + "/rpc/compute_monthly_payouts"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"period 2026-10-01 not closed yet\"}"));
        mvc.perform(post("/jobs/payouts/compute").header("X-Cron-Secret", "s3cret").param("period", "2026-10"))
                .andExpect(status().isBadRequest());
        db.verify();
    }

    @Test
    void overdueRemindsEveryAdminWithADevice() throws Exception {
        db.expect(once(), requestTo(startsWith(DB + "/pharmacist_payout_status")))
                .andExpect(query("display_status=eq.OVERDUE"))
                .andRespond(withSuccess("[{\"amount_vnd\":90000},{\"amount_vnd\":30000}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/users")))
                .andExpect(query("role=eq.ADMIN"))
                .andRespond(withSuccess("[{\"fcm_token\":\"tok-admin\"}]", MediaType.APPLICATION_JSON));
        mvc.perform(post("/jobs/payouts/overdue").header("X-Cron-Secret", "s3cret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overdue").value(2))
                .andExpect(jsonPath("$.totalVnd").value(120000))
                .andExpect(jsonPath("$.notified").value(1));
        db.verify();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("2 khoản chi trả dược sĩ quá hạn", sent.getValue().title());
    }

    private static HttpHeaders headers(String contentRange) {
        HttpHeaders h = new HttpHeaders();
        h.set("Content-Range", contentRange);
        return h;
    }

    @Test
    void consultationPaymentsFilterByStatusAndEscalation() throws Exception {
        db.expect(once(), requestTo(startsWith(DB + "/payments")))
                .andExpect(query("purpose=eq.CONSULTATION"))
                .andExpect(query("status=eq.REFUND_PENDING"))
                .andExpect(query("refund_escalated_at=not.is.null"))
                .andRespond(withSuccess("[{\"id\":\"" + PAYOUT + "\",\"patient_id\":\"" + USER + "\",\"pharmacist_id\":\"" + PHARM
                        + "\",\"status\":\"REFUND_PENDING\",\"refund_attempts\":3}]", MediaType.APPLICATION_JSON)
                        .header("Content-Range", "0-0/1"));
        db.expect(ExpectedCount.manyTimes(), requestTo(startsWith(DB + "/users")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        mvc.perform(get("/admin/payments?purpose=CONSULTATION&status=REFUND_PENDING&escalated=true").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].refund_attempts").value(3))
                .andExpect(jsonPath("$.total").value(1));
        db.verify();
    }

    @Test
    void moneyAdminActionsForwardToTheirFunctions() throws Exception {
        String auth = as(ADMIN);
        db.expect(once(), requestTo(DB + "/rpc/admin_retry_refund"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_admin").value(ADMIN))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_payment").value(PAYOUT))
                .andRespond(withSuccess("{\"id\":\"" + PAYOUT + "\",\"status\":\"REFUND_PENDING\"}", MediaType.APPLICATION_JSON));
        mvc.perform(post("/admin/payments/" + PAYOUT + "/refund-retry").header("Authorization", auth)).andExpect(status().isOk());
        db.verify();
        db.reset();

        db.expect(once(), requestTo(DB + "/rpc/admin_update_pricing"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_base_fee_vnd").value(35000))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_commission_rate").value(0.25))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_tiers[0].minYears").value(0))
                .andRespond(withSuccess("{\"baseFeeVnd\":35000}", MediaType.APPLICATION_JSON));
        mvc.perform(put("/admin/consultation-pricing").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baseFeeVnd\":35000,\"commissionRate\":0.25,\"tiers\":[{\"tier\":1,\"minYears\":0,\"multiplier\":1.0}]}"))
                .andExpect(status().isOk());
        db.verify();
        db.reset();

        db.expect(once(), requestTo(DB + "/rpc/admin_set_years_experience"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_pharmacist").value(PHARM))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_years").value(7))
                .andRespond(withSuccess("{\"yearsExperience\":7}", MediaType.APPLICATION_JSON));
        mvc.perform(put("/admin/pharmacists/" + PHARM + "/years-experience").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"years\":7}"))
                .andExpect(status().isOk());
        db.verify();
    }

    @Test
    void pricingAndInvoicesAreReadable() throws Exception {
        db.expect(once(), requestTo(startsWith(DB + "/platform_settings")))
                .andRespond(withSuccess("[{\"base_fee_vnd\":30000,\"commission_rate\":0.3}]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/consultation_price_tiers")))
                .andRespond(withSuccess("[{\"tier\":1,\"min_years\":0,\"multiplier\":1.0}]", MediaType.APPLICATION_JSON));
        mvc.perform(get("/admin/consultation-pricing").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settings.base_fee_vnd").value(30000))
                .andExpect(jsonPath("$.tiers[0].multiplier").value(1.0));
        db.verify();
        db.reset();
        db.expect(once(), requestTo(startsWith(DB + "/consultation_invoices")))
                .andExpect(query("order=issued_at.desc"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));
        mvc.perform(get("/admin/invoices").header("Authorization", as(ADMIN))).andExpect(status().isOk());
        db.verify();
    }

    @Test
    void newMoneyEndpointsRefuseNonAdmins() throws Exception {
        String auth = as(USER);
        mvc.perform(get("/admin/consultation-pricing").header("Authorization", auth)).andExpect(status().isForbidden());
        mvc.perform(get("/admin/invoices").header("Authorization", auth)).andExpect(status().isForbidden());
        mvc.perform(post("/admin/payments/" + PAYOUT + "/refund-retry").header("Authorization", auth)).andExpect(status().isForbidden());
        mvc.perform(put("/admin/consultation-pricing").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"baseFeeVnd\":35000,\"commissionRate\":0.25,\"tiers\":[]}")).andExpect(status().isForbidden());
        mvc.perform(put("/admin/pharmacists/" + PHARM + "/years-experience").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content("{\"years\":7}")).andExpect(status().isForbidden());
        db.verify();
    }

    @Test
    void badMoneyInputIsA400() throws Exception {
        String auth = as(ADMIN);
        mvc.perform(get("/admin/payments?purpose=SUBSCRIPTIONS").header("Authorization", auth)).andExpect(status().isBadRequest());
        mvc.perform(put("/admin/consultation-pricing").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"baseFeeVnd\":\"35000\",\"commissionRate\":0.25,\"tiers\":[]}")).andExpect(status().isBadRequest());
        mvc.perform(put("/admin/consultation-pricing").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"baseFeeVnd\":35000,\"commissionRate\":\"x\",\"tiers\":[]}")).andExpect(status().isBadRequest());
        mvc.perform(put("/admin/consultation-pricing").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"baseFeeVnd\":35000,\"commissionRate\":0.25,\"tiers\":{}}")).andExpect(status().isBadRequest());
        db.verify();
    }
}
