package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.payment.AdminPaymentService;
import com.dfoi.drfamilyoi.payment.PayoutFailedException;
import com.dfoi.drfamilyoi.payment.PayoutGateway;
import com.dfoi.drfamilyoi.payment.PayoutService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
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
    static final String OWNER = "00000000-0000-0000-0000-0000000000c1";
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
    Inbox inbox;
    @MockitoBean
    PharmacistService pharmacists;
    @MockitoBean
    ReminderJob jobs;
    @MockitoBean
    PayoutGateway gateway;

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

    @Test
    void everyAdminEndpointRefusesNonAdmins() throws Exception {
        String auth = as(USER);
        mvc.perform(post("/admin/payouts/" + PAYOUT + "/retry").header("Authorization", auth)).andExpect(status().isForbidden());
        for (String path : new String[]{"/admin/payouts", "/admin/payments", "/admin/order-commission", "/admin/payouts/" + PAYOUT, "/admin/payments/" + PAYOUT}) {
            mvc.perform(get(path).header("Authorization", auth)).andExpect(status().isForbidden());
        }
        db.verify();   // nothing reached PostgREST
    }

    @Test
    void orderCommissionUpdatesItsOwnSetting() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/admin_update_order_commission"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_admin").value(ADMIN))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_rate").value(0.075))
                .andRespond(withSuccess("{\"commissionRate\":0.075}", MediaType.APPLICATION_JSON));
        mvc.perform(put("/admin/order-commission").header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"commissionRate\":0.075}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commissionRate").value(0.075));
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
    void payoutJobNeedsTheCronSecret() throws Exception {
        mvc.perform(post("/jobs/payouts/run").header("X-Cron-Secret", "nope")).andExpect(status().isUnauthorized());
        db.verify();
    }

    @Test
    void payoutListFiltersByStatusAndFlagsThreeFailures() throws Exception {
        db.expect(once(), requestTo(startsWith(DB + "/pharmacist_payouts")))
                .andExpect(query("status=eq.FAILED")).andExpect(query("period=eq.2026-09-01"))
                .andRespond(withSuccess("[{\"id\":\"" + PAYOUT + "\",\"pharmacist_id\":\"" + PHARM + "\",\"status\":\"FAILED\","
                        + "\"attempts\":3,\"net_vnd\":73500}]", MediaType.APPLICATION_JSON).header("Content-Range", "0-0/1"));
        db.expect(ExpectedCount.manyTimes(), requestTo(startsWith(DB + "/users")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        mvc.perform(get("/admin/payouts?period=2026-09&status=FAILED").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].needsAttention").value(true));
        db.verify();
    }

    @Test
    void adminRetryTransfersSynchronously() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/admin_retry_payout"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_admin").value(ADMIN))
                .andRespond(withSuccess("{\"payoutId\":\"" + PAYOUT + "\",\"netVnd\":73500,\"bank\":{\"bankBin\":\"970436\","
                        + "\"accountNumber\":\"0123456789\",\"accountHolderName\":\"N\"}}", MediaType.APPLICATION_JSON));
        when(gateway.transfer(any())).thenReturn(new PayoutGateway.Transfer("SBPO-" + PAYOUT));
        db.expect(once(), requestTo(DB + "/rpc/complete_payout"))
                .andRespond(withSuccess("{\"changed\":true,\"netVnd\":73500,\"period\":\"2026-09-01\",\"accountNumber\":\"0123456789\","
                        + "\"token\":null}", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/pharmacist_payouts")))
                .andRespond(withSuccess("[{\"id\":\"" + PAYOUT + "\",\"pharmacist_id\":\"" + PHARM + "\",\"status\":\"PAID\",\"attempts\":3}]",
                        MediaType.APPLICATION_JSON));
        db.expect(ExpectedCount.manyTimes(), requestTo(startsWith(DB + "/users")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/pharmacist_earnings")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        mvc.perform(post("/admin/payouts/" + PAYOUT + "/retry").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID"));
        db.verify();
    }

    @Test
    void approveStartsTheTransfer() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/admin_approve_payout"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_admin").value(ADMIN))
                .andRespond(withSuccess("{\"payoutId\":\"" + PAYOUT + "\",\"netVnd\":73500,\"bank\":{\"bankBin\":\"970436\","
                        + "\"accountNumber\":\"0123456789\",\"accountHolderName\":\"N\"}}", MediaType.APPLICATION_JSON));
        when(gateway.transfer(any())).thenReturn(new PayoutGateway.Transfer("SBPO-" + PAYOUT));
        db.expect(once(), requestTo(DB + "/rpc/complete_payout"))
                .andRespond(withSuccess("{\"changed\":true,\"netVnd\":73500,\"period\":\"2026-09-01\",\"accountNumber\":\"0123456789\","
                        + "\"token\":null}", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/pharmacist_payouts")))
                .andRespond(withSuccess("[{\"id\":\"" + PAYOUT + "\",\"pharmacist_id\":\"" + PHARM + "\",\"status\":\"PAID\",\"attempts\":3}]",
                        MediaType.APPLICATION_JSON));
        db.expect(ExpectedCount.manyTimes(), requestTo(startsWith(DB + "/users")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/pharmacist_earnings")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        mvc.perform(post("/admin/payouts/" + PAYOUT + "/approve").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID"));
     }
  
    @Test
    void adminReadsAnOwnersCallQuotaLedger() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/admin_call_quota_ledger"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_admin").value(ADMIN))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_owner").value(OWNER))
                .andRespond(withSuccess("{\"ownerId\":\"" + OWNER + "\",\"groupRemaining\":3,\"entries\":[]}",
                        MediaType.APPLICATION_JSON));
        mvc.perform(get("/admin/call-quota/" + OWNER).header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groupRemaining").value(3));
        mvc.perform(get("/admin/call-quota/" + OWNER).header("Authorization", as(USER))).andExpect(status().isForbidden());
        db.verify();
    }

    @Test
    void adjustmentsAndSummaryForwardAndRefuseNonAdmins() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/admin_add_adjustment"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_amount_vnd").value(-5000))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_reason").value("Trừ phiên lỗi"))
                .andRespond(withSuccess("{\"id\":\"a1\"}", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(DB + "/rpc/admin_finance_summary"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_month").value("2026-09-01"))
                .andRespond(withSuccess("{\"commissionVnd\":31500,\"payoutsNetVnd\":73500,\"refundsVnd\":0}", MediaType.APPLICATION_JSON));
        mvc.perform(post("/admin/earnings/adjustments").header("Authorization", as(ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pharmacistId\":\"" + PHARM + "\",\"amountVnd\":-5000,\"reason\":\"Trừ phiên lỗi\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/admin/finance/summary?month=2026-09").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.commissionVnd").value(31500));
        String user = as(USER);
        mvc.perform(post("/admin/earnings/adjustments").header("Authorization", user).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isForbidden());
        mvc.perform(get("/admin/finance/summary?month=2026-09").header("Authorization", user)).andExpect(status().isForbidden());
        db.verify();
    }

    @Test
    void adminRetryWhoseTransferFailsStillReturnsTheDetail() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/admin_retry_payout"))
                .andRespond(withSuccess("{\"payoutId\":\"" + PAYOUT + "\",\"netVnd\":1,\"bank\":{}}", MediaType.APPLICATION_JSON));
        when(gateway.transfer(any())).thenThrow(new PayoutFailedException("bank down"));
        db.expect(once(), requestTo(DB + "/rpc/fail_payout"))
                .andRespond(withSuccess("{\"attempts\":4,\"escalated\":true,\"token\":\"\"}", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/pharmacist_payouts")))
                .andRespond(withSuccess("[{\"id\":\"" + PAYOUT + "\",\"pharmacist_id\":\"" + PHARM + "\",\"status\":\"FAILED\",\"attempts\":4}]",
                        MediaType.APPLICATION_JSON));
        db.expect(ExpectedCount.manyTimes(), requestTo(startsWith(DB + "/users")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/pharmacist_earnings")))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        mvc.perform(post("/admin/payouts/" + PAYOUT + "/retry").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));
        db.verify();
    }

    @Test
    void badAdjustmentAndSummaryInputIsA400() throws Exception {
        String auth = as(ADMIN);
        String who = "{\"pharmacistId\":\"" + PHARM + "\",";
        for (String body : new String[]{
                who + "\"amountVnd\":\"5000\",\"reason\":\"x\"}",
                who + "\"amountVnd\":5.5,\"reason\":\"x\"}",
                who + "\"amountVnd\":-5000,\"reason\":7}",
                who + "\"amountVnd\":-5000}"}) {
            mvc.perform(post("/admin/earnings/adjustments").header("Authorization", auth)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
        mvc.perform(get("/admin/finance/summary?month=bad").header("Authorization", auth)).andExpect(status().isBadRequest());
        db.verify();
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

        db.expect(once(), requestTo(DB + "/rpc/admin_update_platform_pricing"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_commission_rate").value(0.25))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_min_fee_vnd").value(50000))
                .andRespond(withSuccess("{\"commissionRate\":0.25,\"minConsultationFeeVnd\":50000}", MediaType.APPLICATION_JSON));
        mvc.perform(put("/admin/consultation-pricing").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"commissionRate\":0.25,\"minConsultationFeeVnd\":50000}"))
                .andExpect(status().isOk());
        db.verify();
        db.reset();

        db.expect(once(), requestTo(DB + "/rpc/admin_set_years_experience"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_pharmacist").value(PHARM))
                .andExpect(MockRestRequestMatchers.jsonPath("$.p_years").value(7))
                .andRespond(withSuccess("{\"yearsExperience\":7,\"tier\":2,\"feeVnd\":45000}", MediaType.APPLICATION_JSON));
        mvc.perform(put("/admin/pharmacists/" + PHARM + "/years-experience").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"years\":7}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tier").doesNotExist())
                .andExpect(jsonPath("$.feeVnd").doesNotExist());
        db.verify();
    }

    @Test
    void pricingAndInvoicesAreReadable() throws Exception {
        db.expect(once(), requestTo(startsWith(DB + "/platform_settings")))
                .andRespond(withSuccess("[{\"commission_rate\":0.3,\"min_consultation_fee_vnd\":50000}]", MediaType.APPLICATION_JSON));
        mvc.perform(get("/admin/consultation-pricing").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commissionRate").value(0.3))
                .andExpect(jsonPath("$.minConsultationFeeVnd").value(50000))
                .andExpect(jsonPath("$.tiers").doesNotExist());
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
                .content("{\"commissionRate\":0.25,\"minConsultationFeeVnd\":50000}")).andExpect(status().isForbidden());
        mvc.perform(put("/admin/pharmacists/" + PHARM + "/years-experience").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content("{\"years\":7}")).andExpect(status().isForbidden());
        db.verify();
    }

    @Test
    void badMoneyInputIsA400() throws Exception {
        String auth = as(ADMIN);
        mvc.perform(get("/admin/payments?purpose=SUBSCRIPTIONS").header("Authorization", auth)).andExpect(status().isBadRequest());
        mvc.perform(put("/admin/consultation-pricing").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"commissionRate\":\"x\",\"minConsultationFeeVnd\":50000}")).andExpect(status().isBadRequest());
        mvc.perform(put("/admin/consultation-pricing").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"commissionRate\":0.25,\"minConsultationFeeVnd\":\"50000\"}")).andExpect(status().isBadRequest());
        db.verify();
    }
}
