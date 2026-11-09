package com.dfoi.drfamilyoi.exception;

import com.dfoi.drfamilyoi.ai.AiQuota;
import lombok.Getter;

/**
 * DFOI-318: the plan's AI chat messages are used up. Answered as 429 with
 * {@code {"error", "code": "AI_QUOTA_EXHAUSTED", pool, period, limit, resetsAt, plan, upgradeTo}} —
 * the {@code code} tells the app this apart from the per-hour cap's plain {@code "too many requests"}.
 */
@Getter
public class AiQuotaExhausted extends RuntimeException {

    public static final String CODE = "AI_QUOTA_EXHAUSTED";

    private final AiQuota.Reservation reservation;

    public AiQuotaExhausted(AiQuota.Reservation reservation) {
        super("ai quota exhausted");
        this.reservation = reservation;
    }
}
