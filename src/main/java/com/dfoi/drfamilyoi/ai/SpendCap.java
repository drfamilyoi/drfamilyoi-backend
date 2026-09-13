package com.dfoi.drfamilyoi.ai;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-user spend cap for the assistant. That endpoint spends real money on
 * behalf of anyone with a valid token, so this is not optional — without it one
 * account in a loop is the whole month's quota.
 *
 * In-memory and per-instance, so the real ceiling is {@code MAX_PER_WINDOW ×
 * instances}. Fine on one Render instance. Move the counter into Postgres (or
 * Upstash) the day you scale past one.
 */
@Component
public class SpendCap {

    static final long WINDOW_MS = 60L * 60 * 1000;
    static final int MAX_PER_WINDOW = 30;

    private record Window(int count, long resetAt) {
    }

    private final Map<String, Window> hits = new ConcurrentHashMap<>();

    /** Counts this call and says whether it is over the cap. */
    public boolean overQuota(String userId, long now) {
        Window w = hits.compute(userId, (id, prev) ->
                prev == null || now >= prev.resetAt()
                        ? new Window(1, now + WINDOW_MS)
                        : new Window(prev.count() + 1, prev.resetAt()));
        return w.count() > MAX_PER_WINDOW;
    }

    public boolean overQuota(String userId) {
        return overQuota(userId, System.currentTimeMillis());
    }
}
