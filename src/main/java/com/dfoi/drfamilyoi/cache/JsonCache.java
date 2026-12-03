package com.dfoi.drfamilyoi.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.function.Supplier;

/**
 * Redis in front of a few Supabase reads (Render Key Value {@code drfamilyoi-cache}, docs/redis.md).
 *
 * <p>Fail-open on purpose: no {@code REDIS_URL}, or Redis down, and every call goes straight to the
 * loader as if this class did not exist. The cache only ever saves time; nothing depends on a hit.
 * Keys are {@code prefix:sha256(parts)} so user ids and free text never appear in Redis key names.
 */
@Component
public class JsonCache {

    private static final Logger log = LoggerFactory.getLogger(JsonCache.class);

    /** For tests and slices without Redis: every call goes to the loader. */
    public static final JsonCache OFF = new JsonCache(null, null, "");

    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    public JsonCache(StringRedisTemplate redis, ObjectMapper json, @Value("${spring.data.redis.url:}") String url) {
        boolean on = redis != null && url != null && !url.isBlank();
        this.redis = on ? redis : null;
        this.json = json;
    }

    public boolean on() {
        return redis != null;
    }

    /** The cached JSON for {@code key}, or {@code load}'s result (stored for {@code ttl} when not null). */
    public JsonNode get(String key, Duration ttl, Supplier<JsonNode> load) {
        if (redis == null) return load.get();
        try {
            String hit = redis.opsForValue().get(key);
            if (hit != null) return json.readTree(hit);
        } catch (RuntimeException e) {
            log.warn("[cache] read {} failed: {}", key, e.toString());
        }
        JsonNode value = load.get();
        if (value != null) {
            try {
                redis.opsForValue().set(key, json.writeValueAsString(value), ttl);
            } catch (RuntimeException e) {
                log.warn("[cache] write {} failed: {}", key, e.toString());
            }
        }
        return value;
    }

    /** {@code load}'s result, written over whatever is cached at {@code key} (a caller that knows the entry is stale). */
    public JsonNode refresh(String key, Duration ttl, Supplier<JsonNode> load) {
        JsonNode value = load.get();
        if (redis == null || value == null) return value;
        try {
            redis.opsForValue().set(key, json.writeValueAsString(value), ttl);
        } catch (RuntimeException e) {
            log.warn("[cache] write {} failed: {}", key, e.toString());
        }
        return value;
    }

    /** INCR with the TTL set on the first hit (a fixed window); null when Redis is off or failing. */
    public Long increment(String key, Duration window) {
        if (redis == null) return null;
        try {
            Long n = redis.opsForValue().increment(key);
            if (n != null && n == 1) redis.expire(key, window);
            return n;
        } catch (RuntimeException e) {
            log.warn("[cache] incr {} failed: {}", key, e.toString());
            return null;
        }
    }

    /** Current generation of a group of keys; put it in their key so {@link #bump} drops them all. */
    public String generation(String key) {
        if (redis == null) return "0";
        try {
            String v = redis.opsForValue().get(key);
            return v == null ? "0" : v;
        } catch (RuntimeException e) {
            return "0";
        }
    }

    public void bump(String key) {
        increment(key, Duration.ofDays(1));
    }

    public static String key(String prefix, Object... parts) {
        StringBuilder joined = new StringBuilder();
        for (Object p : parts) joined.append(p).append('\u001f');
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(joined.toString().getBytes(StandardCharsets.UTF_8));
            return prefix + ":" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
