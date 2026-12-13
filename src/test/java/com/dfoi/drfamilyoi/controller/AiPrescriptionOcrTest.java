package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.ai.AiProperties;
import com.dfoi.drfamilyoi.ai.AiQuota;
import com.dfoi.drfamilyoi.ai.GeminiClient;
import com.dfoi.drfamilyoi.ai.InteractionTable;
import com.dfoi.drfamilyoi.ai.SpendCap;
import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.service.AiService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Arrays;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code POST /ai/prescription-ocr} (DFOI-41): what it refuses before calling Gemini, and what it keeps of the answer. */
@WebMvcTest(AiController.class)
@Import({SecurityConfig.class, AiService.class, SpendCap.class})
@EnableConfigurationProperties(AiProperties.class)
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "ai.gemini-api-key=test-key",
})
class AiPrescriptionOcrTest {

    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10};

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

    private String signedIn() {
        when(jwtDecoder.decode(anyString())).thenReturn(
                Jwt.withTokenValue("t").header("alg", "ES256").subject("u-ocr").claim("aud", "authenticated").build());
        return "Bearer t";
    }

    private static MockMultipartFile image(byte[] bytes) {
        return new MockMultipartFile("image", "rx.jpg", "image/jpeg", bytes);
    }

    @Test
    void returnsTheDrugsKeepingOnlyWhatS19Accepts() throws Exception {
        when(gemini.readImage(anyString(), anyString(), eq("image/jpeg"), eq(JPEG), any())).thenReturn("""
                {"drugs": [
                  {"name": " Eperison (Savi Eperisone 50) ", "strength": "50 mg", "perTime": "1 viên",
                   "instructions": "Ngày 2 lần: sáng 1 viên, chiều 1 viên", "durationDays": 10,
                   "quantity": 20, "quantityUnit": "viên", "unclear": false},
                  {"name": "", "strength": "", "perTime": "", "instructions": "Lời dặn"},
                  {"name": "Cồn xoa bóp", "strength": "", "perTime": "", "instructions": "xoa lưng đau", "durationDays": 900,
                   "quantity": 2024, "quantityUnit": "chai", "unclear": true}
                ]}""");
        mvc.perform(multipart("/ai/prescription-ocr").file(image(JPEG)).header("Authorization", signedIn()))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"drugs": [
                          {"name": "Eperison (Savi Eperisone 50)", "strength": "50 mg", "perTime": "1 viên",
                           "instructions": "Ngày 2 lần: sáng 1 viên, chiều 1 viên", "durationDays": 10,
                           "quantity": 20.0, "quantityUnit": "viên", "unclear": false},
                          {"name": "Cồn xoa bóp", "strength": "", "perTime": "", "instructions": "xoa lưng đau",
                           "durationDays": null, "quantity": null, "quantityUnit": "", "unclear": true}
                        ]}""", true));
    }

    @Test
    void refusesAFileThatIsNotAnImage() throws Exception {
        mvc.perform(multipart("/ai/prescription-ocr").file(image("%PDF-1.7".getBytes())).header("Authorization", signedIn()))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"error\":\"image must be a JPG, PNG or WEBP\"}"));
        verifyNoInteractions(gemini);
    }

    @Test
    void refusesAMissingImage() throws Exception {
        mvc.perform(multipart("/ai/prescription-ocr").header("Authorization", signedIn()))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(gemini);
    }

    @Test
    void refusesAnImageOver8Mb() throws Exception {
        byte[] big = Arrays.copyOf(JPEG, 8 * 1024 * 1024 + 1);
        mvc.perform(multipart("/ai/prescription-ocr").file(image(big)).header("Authorization", signedIn()))
                .andExpect(status().isPayloadTooLarge());
        verifyNoInteractions(gemini);
    }

    @Test
    void needsAUserToken() throws Exception {
        mvc.perform(multipart("/ai/prescription-ocr").file(image(JPEG)))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(gemini);
    }

    @Test
    void aProviderFailureIsAGeneric502() throws Exception {
        when(gemini.readImage(anyString(), anyString(), anyString(), any(), any()))
                .thenThrow(new IllegalStateException("gemini 429: quota for key AIza-secret"));
        mvc.perform(multipart("/ai/prescription-ocr").file(image(JPEG)).header("Authorization", signedIn()))
                .andExpect(status().isBadGateway())
                .andExpect(content().string(not(containsString("AIza"))))
                .andExpect(content().json("{\"error\":\"ocr unavailable\"}"));
    }

    @Test
    void notJsonFromTheModelIsA502() throws Exception {
        when(gemini.readImage(anyString(), anyString(), anyString(), any(), any())).thenReturn("Sorry, I can't");
        mvc.perform(multipart("/ai/prescription-ocr").file(image(JPEG)).header("Authorization", signedIn()))
                .andExpect(status().isBadGateway());
    }
}
