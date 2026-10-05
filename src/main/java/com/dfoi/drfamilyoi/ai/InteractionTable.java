package com.dfoi.drfamilyoi.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * Migration 044's {@code drug_interactions}, read through the caller's own token (RLS: read-only
 * for {@code authenticated}) and kept for an hour like the monograph names.
 */
@Component
public class InteractionTable {

    private static final Logger log = LoggerFactory.getLogger(InteractionTable.class);
    static final long TTL_MS = 60L * 60 * 1000;

    // ponytail: per-instance cache, refreshed hourly — a pharmacist's review reaches the warnings
    // within the hour. Two requests racing a refresh both fetch; harmless.
    private volatile List<CuratedPair> pairs;
    private volatile long at;

    public List<CuratedPair> pairs(RestClient db) {
        long now = System.currentTimeMillis();
        if (pairs != null && now - at < TTL_MS) return pairs;
        try {
            List<CuratedPair> fresh = CuratedPair.parse(db.get()
                    .uri(u -> u.path("/rest/v1/drug_interactions").queryParam("select", CuratedPair.SELECT).build())
                    .retrieve().body(JsonNode.class));
            // Empty means 044 has not run or the rows are not readable — ask again next time.
            if (fresh.isEmpty()) return List.of();
            pairs = List.copyOf(fresh);
            at = now;
            return pairs;
        } catch (RuntimeException e) {
            // ponytail: before 044 runs the table does not exist. The check falls back to the
            // monograph text alone — what it did before 044 — rather than refusing every check.
            log.warn("[ai/interactions] {}", e.getMessage());
            return pairs == null ? List.of() : pairs;
        }
    }
}
