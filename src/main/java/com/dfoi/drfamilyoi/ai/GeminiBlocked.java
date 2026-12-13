package com.dfoi.drfamilyoi.ai;

/**
 * Gemini refused the request on safety grounds: {@code promptFeedback.blockReason} (the question
 * itself was blocked), or a candidate with no parts and a safety {@code finishReason}. Chat answers
 * it with {@link SafetyRules#blocked} and flags it for Admin instead of a 502.
 */
public class GeminiBlocked extends IllegalStateException {

    private final String reason;

    public GeminiBlocked(String reason) {
        super("gemini blocked: " + reason);
        this.reason = reason;
    }

    /** Google's code, e.g. {@code OTHER}, {@code SAFETY}, {@code PROHIBITED_CONTENT}. */
    public String reason() {
        return reason;
    }
}
