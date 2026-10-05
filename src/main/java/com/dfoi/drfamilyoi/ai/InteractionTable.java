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
    /** Empty or failed reads (044 not run yet) are retried this soon, not on every request. */
    static final long RETRY_MS = 5L * 60 * 1000;

    // ponytail: per-instance cache, refreshed hourly — a pharmacist's review reaches the warnings
    // within the hour. Two requests racing a refresh both fetch; harmless.
    private volatile List<CuratedPair> pairs = List.of();
    private volatile long until;

    public List<CuratedPair> pairs(RestClient db) {
        long now = System.currentTimeMillis();
        if (now < until) return pairs;
        try {
            List<CuratedPair> fresh = CuratedPair.parse(db.get()
                    .uri(u -> u.path("/rest/v1/drug_interactions").queryParam("select", CuratedPair.SELECT).build())
                    .retrieve().body(JsonNode.class));
            pairs = List.copyOf(fresh);
            // Empty means 044 has not run or the rows are not readable — ask again soon.
            until = now + (fresh.isEmpty() ? RETRY_MS : TTL_MS);
        } catch (RuntimeException e) {
            // ponytail: before 044 runs the table does not exist. The check falls back to the
            // monograph text alone — what it did before 044 — rather than refusing every check.
            // A refresh that fails keeps the last good pairs.
            log.warn("[ai/interactions] {}", e.getMessage());
            until = now + RETRY_MS;
        }
        return pairs;
    }
}
