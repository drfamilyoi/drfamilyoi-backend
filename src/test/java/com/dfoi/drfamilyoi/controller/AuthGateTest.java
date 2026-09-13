package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.CorsConfig;
import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The gate in front of every user endpoint, exercised without a network: the
 * JWKS decoder is mocked to reject, so these prove what the filter chain does
 * around it — and that a rejected request never reaches Supabase.
 */
@WebMvcTest({HealthController.class, MeController.class})
@Import({SecurityConfig.class, CorsConfig.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class AuthGateTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @MockitoBean
    SupabaseClients supabase;

    @Test
    void healthNeedsNoTokenAndTouchesNothing() throws Exception {
        mvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"ok\":true}"));
        verifyNoInteractions(supabase);
    }

    @Test
    void unauthorizedWhenTheHeaderIsAbsent() throws Exception {
        mvc.perform(get("/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().json("{\"error\":\"missing bearer token\"}"));
        verifyNoInteractions(supabase);
    }

    @Test
    void unauthorizedWhenTheSchemeIsNotBearer() throws Exception {
        mvc.perform(get("/me").header("Authorization", "Basic abc"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().json("{\"error\":\"missing bearer token\"}"));
        verifyNoInteractions(supabase);
    }

    @Test
    void unauthorizedOnAMalformedTokenWithoutReachingTheHandler() throws Exception {
        when(jwtDecoder.decode(anyString())).thenThrow(new BadJwtException("Jwt expired at 2026-01-01"));

        mvc.perform(get("/me").header("Authorization", "Bearer not.a.jwt"))
                .andExpect(status().isUnauthorized())
                // Does not leak why: expired vs malformed vs bad signature is
                // free reconnaissance.
                .andExpect(content().json("{\"error\":\"invalid token\"}"));
        verifyNoInteractions(supabase);
    }
}
