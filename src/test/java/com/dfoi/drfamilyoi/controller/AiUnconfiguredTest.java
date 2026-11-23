package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.ai.AiProperties;
import com.dfoi.drfamilyoi.ai.AiQuota;
import com.dfoi.drfamilyoi.service.AiService;
import com.dfoi.drfamilyoi.ai.GeminiClient;
import com.dfoi.drfamilyoi.ai.InteractionTable;
import com.dfoi.drfamilyoi.ai.SpendCap;
import com.dfoi.drfamilyoi.config.SecurityConfig;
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

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** No GEMINI_API_KEY: the route answers 503 and nothing else is touched. */
@WebMvcTest(AiController.class)
@Import({SecurityConfig.class, AiService.class, SpendCap.class})
@EnableConfigurationProperties(AiProperties.class)
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "ai.gemini-api-key=",
})
class AiUnconfiguredTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    AiQuota quota;
    @MockitoBean
    com.dfoi.drfamilyoi.ai.AiFlags flags;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    GeminiClient gemini;
    @MockitoBean
    InteractionTable interactions;

    @Test
    void answers503WithoutAKey() throws Exception {
        when(jwtDecoder.decode(anyString())).thenReturn(
                Jwt.withTokenValue("t").header("alg", "ES256").subject("u").claim("aud", "authenticated").build());
        mvc.perform(post("/ai/chat").header("Authorization", "Bearer t")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().json("{\"error\":\"ai is not configured\"}"));
        verifyNoInteractions(supabase, gemini);
    }

    @Test
    void theMedicationCheckDoesNotNeedTheKey() throws Exception {
        when(jwtDecoder.decode(anyString())).thenReturn(
                Jwt.withTokenValue("t").header("alg", "ES256").subject("u").claim("aud", "authenticated").build());
        // Past the key gate: the mocked SupabaseClients hands back no RestClient, so it
        // fails inside as a 502 — anything but the 503 above.
        mvc.perform(post("/ai/medication-check").header("Authorization", "Bearer t")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Augmentin\"}"))
                .andExpect(status().isBadGateway());
        verifyNoInteractions(gemini);
    }
}
