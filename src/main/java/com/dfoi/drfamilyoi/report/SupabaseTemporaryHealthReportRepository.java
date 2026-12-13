package com.dfoi.drfamilyoi.report;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
class SupabaseTemporaryHealthReportRepository implements TemporaryHealthReportRepository {

    private final SupabaseClients supabase;
    private final ObjectMapper json;

    SupabaseTemporaryHealthReportRepository(SupabaseClients supabase, ObjectMapper json) {
        this.supabase = supabase;
        this.json = json;
    }

    @Override
    public String replace(String ownerId, String tokenHash, String objectPath, Instant expiresAt) {
        String raw = supabase.asAdmin().post()
                .uri("/rest/v1/rpc/replace_temporary_health_report")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "p_owner_id", ownerId,
                        "p_token_hash", tokenHash,
                        "p_object_path", objectPath,
                        "p_expires_at", expiresAt.toString()))
                .retrieve()
                .body(String.class);
        if (raw == null || raw.isBlank() || raw.equals("null")) return null;
        JsonNode node = json.readTree(raw);
        return node.isString() ? node.asString() : null;
    }

    @Override
    public Optional<ReportMetadata> findByTokenHash(String tokenHash) {
        String raw = supabase.asAdmin().get()
                .uri(builder -> builder.path("/rest/v1/temporary_health_reports")
                        .queryParam("select", "object_path,expires_at")
                        .queryParam("token_hash", "eq." + tokenHash)
                        .queryParam("limit", 1)
                        .build())
                .retrieve()
                .body(String.class);
        List<ReportMetadata> rows = parseRows(raw);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    @Override
    public List<ReportMetadata> findExpired(Instant now, int limit) {
        String raw = supabase.asAdmin().get()
                .uri(builder -> builder.path("/rest/v1/temporary_health_reports")
                        .queryParam("select", "object_path,expires_at")
                        .queryParam("expires_at", "lte." + now)
                        .queryParam("order", "expires_at.asc")
                        .queryParam("limit", limit)
                        .build())
                .retrieve()
                .body(String.class);
        return parseRows(raw);
    }

    @Override
    public void deleteIfExpired(String objectPath, Instant now) {
        supabase.asAdmin().delete()
                .uri(builder -> builder.path("/rest/v1/temporary_health_reports")
                        .queryParam("object_path", "eq." + objectPath)
                        .queryParam("expires_at", "lte." + now)
                        .build())
                .retrieve()
                .toBodilessEntity();
    }

    private List<ReportMetadata> parseRows(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        JsonNode root = json.readTree(raw);
        if (!root.isArray()) throw new IllegalStateException("invalid temporary report metadata response");
        List<ReportMetadata> rows = new ArrayList<>();
        for (JsonNode node : root) {
            JsonNode objectPath = node.get("object_path");
            JsonNode expiresAt = node.get("expires_at");
            if (objectPath == null || !objectPath.isString() || expiresAt == null || !expiresAt.isString()) {
                throw new IllegalStateException("invalid temporary report metadata row");
            }
            rows.add(new ReportMetadata(objectPath.asString(), Instant.parse(expiresAt.asString())));
        }
        return rows;
    }
}
