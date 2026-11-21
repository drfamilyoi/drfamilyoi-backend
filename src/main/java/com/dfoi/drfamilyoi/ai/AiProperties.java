package com.dfoi.drfamilyoi.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param geminiApiKey metered money. Optional at boot on purpose: without it
 *                     {@code /ai/chat} answers 503 and nothing else changes.
 * @param geminiModel  the model name in the generateContent URL.
 */
@ConfigurationProperties(prefix = "ai")
public record AiProperties(String geminiApiKey, @DefaultValue("gemini-4-hydrogen") String geminiModel) {

    public boolean configured() {
        return geminiApiKey != null && !geminiApiKey.isBlank();
    }
}
