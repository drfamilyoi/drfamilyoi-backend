package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.payment.Gateways;
import com.dfoi.drfamilyoi.payment.GatewayVerifierTest;
import com.dfoi.drfamilyoi.payment.PaymentProperties;
import com.dfoi.drfamilyoi.payment.PaymentService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The HTTP edge of the money endpoints, with Supabase mocked out: what gets
 * refused before any database call, and that the webhook needs no bearer token.
 */
@WebMvcTest(PaymentController.class)
@Import({SecurityConfig.class, PaymentService.class, Gateways.class})
@EnableConfigurationProperties(PaymentProperties.class)
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        // MoMo configured, VNPay deliberately not.
        "payments.momo-secret-key=" + GatewayVerifierTest.MOMO_SECRET,
        "payments.momo-access-key=" + GatewayVerifierTest.MOMO_ACCESS_KEY,
})
class PaymentControllerTest {

    static final String USER = "0b7d2c1e-3f4a-4b5c-8d6e-7f8a9b0c1d2e";

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;

    private String signedIn() {
        when(jwtDecoder.decode("good")).thenReturn(
                Jwt.withTokenValue("good").header("alg", "ES256").subject(USER).claim("aud", "authenticated").build());
        return "Bearer good";
    }

    // ---- webhook: no bearer token, the HMAC is the auth ----------------------

    @Test
    void webhookUnknownGatewayIs404() throws Exception {
        mvc.perform(post("/payments/webhook/paypal").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound())
                .andExpect(content().json("{\"error\":\"unknown gateway\"}"));
        verifyNoInteractions(supabase);
    }

    @Test
    void webhookUnconfiguredGatewayIs503() throws Exception {
        mvc.perform(get("/payments/webhook/vnpay").queryParam("vnp_SecureHash", "abc"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().json("{\"error\":\"gateway not configured\"}"));
        verifyNoInteractions(supabase);
    }

    @Test
    void webhookBadSignatureIs400WithoutSayingWhy() throws Exception {
        Map<String, Object> body = GatewayVerifierTest.momoCallback(Map.of());
        body.put("amount", 1);
        mvc.perform(post("/payments/webhook/momo").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"invalid callback\"}"));
        verifyNoInteractions(supabase);
    }

    @Test
    void webhookDeclinedPaymentIs200AndSettlesNothing() throws Exception {
        Map<String, Object> body = GatewayVerifierTest.momoCallback(Map.of("resultCode", 1006, "message", "User denied"));
        mvc.perform(post("/payments/webhook/momo").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"ok\":true}"));
        verifyNoInteractions(supabase);
    }

    // ---- user endpoints: token required, body validated before any query ----

    @Test
    void createPaymentNeedsAToken() throws Exception {
        mvc.perform(post("/payments").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(supabase);
    }

    @Test
    void createPaymentRejectsANonUuidSession() throws Exception {
        mvc.perform(post("/payments").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"session_id\":\"123\",\"payment_method\":\"MOMO\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"session_id must be a uuid\"}"));
        verifyNoInteractions(supabase);
    }

    @Test
    void createPaymentRejectsAnUnknownMethod() throws Exception {
        mvc.perform(post("/payments").header("Authorization", signedIn())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"session_id\":\"" + USER + "\",\"payment_method\":\"CASH\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"payment_method must be MOMO or VNPAY\"}"));
        verifyNoInteractions(supabase);
    }

    @Test
    void withdrawalRejectsEachMissingField() throws Exception {
        String auth = signedIn();
        for (var c : List.of(
                Map.entry("{\"amount\":0}", "amount must be a positive number"),
                Map.entry("{\"amount\":100}", "bank_name is required"),
                Map.entry("{\"amount\":100,\"bank_name\":\"VCB\"}", "bank_account_number is required"),
                Map.entry("{\"amount\":100,\"bank_name\":\"VCB\",\"bank_account_number\":\"1\"}", "bank_account_name is required"))) {
            mvc.perform(post("/withdrawals").header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON).content(c.getKey()))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().json("{\"error\":\"" + c.getValue() + "\"}"));
        }
        verifyNoInteractions(supabase);
    }
}
