package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.ai.AiProperties;
import com.dfoi.drfamilyoi.ai.AiService;
import com.dfoi.drfamilyoi.ai.GeminiClient;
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

/** Everything /ai/chat refuses before it costs money or touches Supabase. */
@WebMvcTest(AiController.class)
@Import({SecurityConfig.class, AiService.class, SpendCap.class})
@EnableConfigurationProperties(AiProperties.class)
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "ai.gemini-api-key=test-key",
})
class AiControllerTest {

    static final String USER = "0b7d2c1e-3f4a-4b5c-8d6e-7f8a9b0c1d2e";
    static final String OK_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    GeminiClient gemini;

    private String signedIn(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(
                Jwt.withTokenValue("t").header("alg", "ES256").subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    @Test
    void needsAToken() throws Exception {
        mvc.perform(post("/ai/chat").contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(supabase, gemini);
    }

    @Test
    void refusesJunkBeforeSpendingAnything() throws Exception {
        mvc.perform(post("/ai/chat").header("Authorization", signedIn(USER))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"messages\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"messages must not be empty\"}"));
        verifyNoInteractions(supabase, gemini);
    }

    @Test
    void capsAt30PerUserPerHour() throws Exception {
        String auth = signedIn("caps-" + System.nanoTime());
        // The mocked SupabaseClients returns null RestClients, so a request that
        // passes the cap blows up inside the service as a 500 — which is fine
        // here: the point is the 31st call must be a 429 and never get that far.
        for (int i = 0; i < 30; i++) {
            mvc.perform(post("/ai/chat").header("Authorization", auth)
                    .contentType(MediaType.APPLICATION_JSON).content(OK_BODY));
        }
        mvc.perform(post("/ai/chat").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON).content(OK_BODY))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().json("{\"error\":\"too many requests\"}"));
        verifyNoInteractions(gemini);
    }
}
