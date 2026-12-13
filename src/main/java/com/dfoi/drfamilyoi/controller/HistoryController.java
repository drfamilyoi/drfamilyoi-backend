package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.cache.JsonCache;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Cached pass-through for the three history RPCs of 084 (S54/S58, P28/P52). The RPC still runs with
 * the caller's own token, so {@code auth.uid()} and the RPC's own checks decide what comes back;
 * the cache key carries the caller's id. The app calls this first and falls back to calling the RPC
 * directly when it fails, so a sleeping Render instance never blocks the history screens.
 *
 * <p>30 s per user, dropped early when that user ends or rates a consultation ({@link #touch}).
 */
@RestController
public class HistoryController {

    static final Set<String> RPCS = Set.of("consultation_history", "consultation_history_item",
            "consultation_history_totals");
    static final Duration TTL = Duration.ofSeconds(30);

    private final SupabaseClients supabase;
    private JsonCache cache = JsonCache.OFF;

    public HistoryController(SupabaseClients supabase) {
        this.supabase = supabase;
    }

    @Autowired(required = false)
    void setCache(JsonCache cache) {
        this.cache = cache;
    }

    @PostMapping("/api/v1/history/{rpc}")
    public JsonNode call(@AuthenticationPrincipal Jwt jwt, @PathVariable String rpc,
                         @RequestBody(required = false) Map<String, Object> params) {
        if (!RPCS.contains(rpc)) throw new HttpError(HttpStatus.NOT_FOUND, "not found");
        Map<String, Object> args = params == null ? Map.of() : new TreeMap<>(params);
        String user = jwt.getSubject();
        String key = JsonCache.key("hist", user, cache.generation(generationKey(user)), rpc, args);
        return cache.get(key, TTL, () -> {
            try {
                return supabase.asUser(jwt).post()
                        .uri("/rest/v1/rpc/" + rpc)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(args)
                        .retrieve().body(JsonNode.class);
            } catch (RestClientResponseException e) {
                HttpStatus status = HttpStatus.resolve(e.getStatusCode().value());
                throw new HttpError(status == null ? HttpStatus.BAD_GATEWAY : status, "history unavailable");
            }
        });
    }

    /** Drops the cached history of everyone in a consultation that just changed. */
    public static void touch(JsonCache cache, String... users) {
        for (String u : users) if (u != null && !u.isBlank()) cache.bump(generationKey(u));
    }

    private static String generationKey(String user) {
        return JsonCache.key("histgen", user);
    }
}
