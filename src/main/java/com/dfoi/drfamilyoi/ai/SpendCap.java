package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.cache.JsonCache;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-user spend cap for the assistant. That endpoint spends real money on
 * behalf of anyone with a valid token, so this is not optional — without it one
 * account in a loop is the whole month's quota.
 *
 * Counted in Redis when it is up (survives Render's sleep/redeploy and is shared
 * across instances); in memory, per instance, when it is not.
 */
@Component
public class SpendCap {

    static final long WINDOW_MS = 60L * 60 * 1000;
    static final int MAX_PER_WINDOW = 30;

    private record Window(int count, long resetAt) {
    }

    private final Map<String, Window> hits = new ConcurrentHashMap<>();
    private JsonCache cache = JsonCache.OFF;

    @Autowired(required = false)
    void setCache(JsonCache cache) {
        this.cache = cache;
    }

    /** Counts this call and says whether it is over the cap. */
    public boolean overQuota(String userId, long now) {
        Window w = hits.compute(userId, (id, prev) ->
                prev == null || now >= prev.resetAt()
                        ? new Window(1, now + WINDOW_MS)
                        : new Window(prev.count() + 1, prev.resetAt()));
        return w.count() > MAX_PER_WINDOW;
    }

    public boolean overQuota(String userId) {
        Long n = cache.increment(JsonCache.key("aicap", userId), Duration.ofMillis(WINDOW_MS));
        if (n != null) return n > MAX_PER_WINDOW;
        return overQuota(userId, System.currentTimeMillis());
    }
}
