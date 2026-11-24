package com.dfoi.drfamilyoi.cache;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class JsonCacheTest {

    private final ObjectMapper json = JsonMapper.builder().build();

    @SuppressWarnings("unchecked")
    private JsonCache cache(StringRedisTemplate redis, String url) {
        return new JsonCache(redis, json, url);
    }

    @Test
    void offWithoutUrlAlwaysLoads() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        JsonCache c = cache(redis, "");
        AtomicInteger loads = new AtomicInteger();
        c.get("k", Duration.ofSeconds(1), () -> { loads.incrementAndGet(); return json.readTree("1"); });
        c.get("k", Duration.ofSeconds(1), () -> { loads.incrementAndGet(); return json.readTree("1"); });
        assertEquals(2, loads.get());
        assertNull(c.increment("n", Duration.ofSeconds(1)));
        verifyNoInteractions(redis);
    }

    @Test
    @SuppressWarnings("unchecked")
    void hitSkipsTheLoaderMissStoresWithTtl() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        JsonCache c = cache(redis, "redis://x:6379");

        when(ops.get("hit")).thenReturn("{\"a\":1}");
        JsonNode v = c.get("hit", Duration.ofSeconds(30), () -> fail("loader must not run on a hit"));
        assertEquals(1, v.path("a").asInt());

        when(ops.get("miss")).thenReturn(null);
        c.get("miss", Duration.ofSeconds(30), () -> json.readTree("{\"b\":2}"));
        verify(ops).set("miss", "{\"b\":2}", Duration.ofSeconds(30));
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisDownFallsThroughToTheLoader() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        RedisConnectionFailureException down = new RedisConnectionFailureException("down");
        when(ops.get(anyString())).thenThrow(down);
        doThrow(down).when(ops).set(anyString(), anyString(), any(Duration.class));
        when(ops.increment(anyString())).thenThrow(down);
        JsonCache c = cache(redis, "redis://x:6379");

        assertEquals(7, c.get("k", Duration.ofSeconds(1), () -> json.readTree("7")).asInt());
        assertNull(c.increment("n", Duration.ofSeconds(1)));
        assertEquals("0", c.generation("g"));
    }

    @Test
    void keysHideTheirParts() {
        String k = JsonCache.key("hist", "6f1c-user", "secret topic");
        assertTrue(k.startsWith("hist:"));
        assertFalse(k.contains("6f1c-user"));
        assertEquals(k, JsonCache.key("hist", "6f1c-user", "secret topic"));
        assertNotEquals(k, JsonCache.key("hist", "6f1c-user", "other"));
    }
}
