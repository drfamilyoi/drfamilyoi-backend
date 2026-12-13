package com.dfoi.drfamilyoi.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param geminiApiKey      metered money. Optional at boot on purpose: without it
 *                          {@code /ai/chat} answers 503 and nothing else changes.
 * @param geminiModel       the model name in the generateContent URL.
 * @param geminiBaseUrl     where generateContent goes. Blank = Google directly. Set to the
 *                          Tokyo proxy ({@code proxy/gemini/}) when Google geo-blocks Render
 *                          Singapore's egress IP ("User location is not supported", 02/12/2026).
 * @param geminiProxySecret sent as {@code x-proxy-secret} to a proxy (never to Google); the proxy refuses calls without it.
 * @param geminiFallbackUrl the second route, used when the app retries {@code /ai/chat} with
 *                          {@code X-AI-Route: fallback} after a 502. Blank = Google directly.
 */
@ConfigurationProperties(prefix = "ai")
public record AiProperties(String geminiApiKey, @DefaultValue("gemini-4-hydrogen") String geminiModel,
                           String geminiBaseUrl, String geminiProxySecret, String geminiFallbackUrl) {

    public static final String GOOGLE = "https://generativelanguage.googleapis.com";

    public AiProperties {
        if (geminiBaseUrl == null || geminiBaseUrl.isBlank()) geminiBaseUrl = GOOGLE;
        if (geminiFallbackUrl == null || geminiFallbackUrl.isBlank()) geminiFallbackUrl = GOOGLE;
    }

    public boolean configured() {
        return geminiApiKey != null && !geminiApiKey.isBlank();
    }
}
