package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.payment.AdminPaymentService;
import com.dfoi.drfamilyoi.payment.FeeChangeService;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdminFinanceController.class)
@Import({SecurityConfig.class, PayoutService.class, AdminPaymentService.class, ConsultationRpc.class, FeeChangeService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class FeeChangeControllerTest {

    static final String ADMIN = "00000000-0000-0000-0000-0000000000ad";
    static final String PHARM = "00000000-0000-0000-0000-0000000000a1";
    static final String USER = "00000000-0000-0000-0000-00000000000a";
    static final String PAYOUT = "22222222-2222-2222-2222-222222222222";
    static final String REQ = "33333333-3333-3333-3333-333333333333";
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
    @MockitoBean
    PayoutGateway gateway;
    @MockitoBean
    Inbox inbox;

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
    void pricingHasNoTiers() throws Exception {
        db.expect(once(), requestTo(startsWith(DB + "/platform_settings")))
                .andRespond(withSuccess("[{\"commission_rate\":0.3,\"min_consultation_fee_vnd\":50000}]", MediaType.APPLICATION_JSON));
        mvc.perform(get("/admin/consultation-pricing").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commissionRate").value(0.3))
                .andExpect(jsonPath("$.minConsultationFeeVnd").value(50000))
                .andExpect(jsonPath("$.tiers").doesNotExist());
        db.verify();
    }

    @Test
    void approveCallsTheRpcAndPushesThePharmacist() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/admin_review_fee_change"))
                .andExpect(content().json("{\"p_admin\":\"" + ADMIN + "\",\"p_request\":\"" + REQ + "\",\"p_approve\":true}"))
                .andRespond(withSuccess("{\"id\":\"" + REQ + "\",\"pharmacistId\":\"" + PHARM + "\",\"status\":\"APPROVED\","
                        + "\"currentFeeVnd\":50000,\"requestedFeeVnd\":60000}", MediaType.APPLICATION_JSON));
        db.expect(once(), requestTo(startsWith(DB + "/users?select=fcm_token")))
                .andRespond(withSuccess("[{\"fcm_token\":\"tok\"}]", MediaType.APPLICATION_JSON));
        mvc.perform(post("/admin/fee-change-requests/" + REQ + "/approve").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        verify(fcm).send(argThat(n -> "FEE_CHANGE_APPROVED".equals(n.data().get("type"))));
        db.verify();
    }

    @Test
    void secondAdminGets409() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/admin_review_fee_change"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"conflict: Đề nghị đã được xử lý\"}"));
        mvc.perform(post("/admin/fee-change-requests/" + REQ + "/reject").header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Giá tăng quá nhanh\"}"))
                .andExpect(status().isConflict());
        verify(fcm, never()).send(any());
    }

    @Test
    void rejectNeedsAReason() throws Exception {
        mvc.perform(post("/admin/fee-change-requests/" + REQ + "/reject").header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        db.verify();
    }

    @Test
    void listPassesStatusAndPaging() throws Exception {
        db.expect(once(), requestTo(DB + "/rpc/admin_fee_change_requests"))
                .andExpect(content().json("{\"p_status\":\"PENDING\",\"p_limit\":20,\"p_offset\":0}"))
                .andRespond(withSuccess("{\"total\":0,\"items\":[]}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/admin/fee-change-requests?status=PENDING").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        db.verify();
    }
}
