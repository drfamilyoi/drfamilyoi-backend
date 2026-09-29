package com.dfoi.drfamilyoi.report;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.filter.ForwardedHeaderFilter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(HealthReportController.class)
@Import({SecurityConfig.class, TemporaryHealthReportService.class, HealthReportControllerTest.FixedClock.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "server.forward-headers-strategy=framework",
})
class HealthReportControllerTest {

    private static final byte[] PDF = "%PDF-1.7\nexact bytes\n%%EOF\n".getBytes();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean JwtDecoder jwtDecoder;

    @Test
    void authenticatedUploadReturnsPublicUrlAndExactLifetime() throws Exception {
        mvc.perform(multipart("/health-reports/temporary")
                        .file(pdf(PDF))
                        .header(HttpHeaders.AUTHORIZATION, signedIn("user-a"))
                        .header("X-Forwarded-Proto", "https")
                        .header("X-Forwarded-Host", "reports.example"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.downloadUrl").value(
                        org.hamcrest.Matchers.startsWith("https://reports.example/health-reports/download/")))
                .andExpect(jsonPath("$.expiresAt").value("2026-09-29T10:10:00Z"))
                .andExpect(jsonPath("$.expiresInSeconds").value(600));
    }

    @Test
    void uploadNeedsAValidBearerToken() throws Exception {
        mvc.perform(multipart("/health-reports/temporary").file(pdf(PDF)))
                .andExpect(status().isUnauthorized());

        when(jwtDecoder.decode(anyString())).thenThrow(new BadJwtException("details stay private"));
        mvc.perform(multipart("/health-reports/temporary").file(pdf(PDF))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer bad"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().json("{\"error\":\"invalid token\"}"));
    }

    @Test
    void uploadRejectsEmptyAndMalformedFiles() throws Exception {
        String auth = signedIn("user-a");
        mvc.perform(multipart("/health-reports/temporary")
                        .file(pdf(new byte[0])).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart("/health-reports/temporary")
                        .file(pdf("%PDF-malformed".getBytes())).header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart("/health-reports/temporary")
                        .file(pdf(new byte[TemporaryHealthReportService.MAX_PDF_BYTES + 1]))
                        .header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test
    void downloadIsPublicRepeatableAndReturnsExactPdfWithPrivateHeaders() throws Exception {
        String response = mvc.perform(multipart("/health-reports/temporary")
                        .file(pdf(PDF)).header(HttpHeaders.AUTHORIZATION, signedIn("user-a")))
                .andReturn().getResponse().getContentAsString();
        JsonNode body = json.readTree(response);
        String url = body.get("downloadUrl").asText();
        String path = url.substring(url.indexOf("/health-reports"));

        for (int i = 0; i < 2; i++) {
            mvc.perform(get(path))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                    .andExpect(content().bytes(PDF))
                    .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"health-report.pdf\""))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
                    .andExpect(header().string(HttpHeaders.EXPIRES, "0"));
        }
    }

    @Test
    void unknownDownloadIsAnIndistinguishableNoStore404() throws Exception {
        mvc.perform(get("/health-reports/download/not-a-token"))
                .andExpect(status().isNotFound())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
    }

    private MockMultipartFile pdf(byte[] bytes) {
        return new MockMultipartFile("file", "ignored-client-name.pdf", MediaType.APPLICATION_PDF_VALUE, bytes);
    }

    private String signedIn(String subject) {
        when(jwtDecoder.decode("good-" + subject)).thenReturn(Jwt.withTokenValue("good-" + subject)
                .header("alg", "ES256").subject(subject).claim("aud", "authenticated").build());
        return "Bearer good-" + subject;
    }

    @TestConfiguration
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-09-29T10:00:00Z"), ZoneOffset.UTC);
        }

        @Bean
        ForwardedHeaderFilter forwardedHeaderFilter() {
            return new ForwardedHeaderFilter();
        }
    }
}
