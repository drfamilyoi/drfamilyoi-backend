package com.dfoi.drfamilyoi.report;

import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class SupabaseHealthReportObjectStorage implements HealthReportObjectStorage {

    static final String BUCKET = "temporary-health-reports";

    private final SupabaseProperties properties;
    private final RestClient.Builder builder;
    private final ObjectMapper json;

    SupabaseHealthReportObjectStorage(
            SupabaseProperties properties,
            RestClient.Builder builder,
            ObjectMapper json) {
        this.properties = properties;
        this.builder = builder;
        this.json = json;
    }

    @Override
    public void upload(String objectPath, byte[] pdf) {
        admin().post()
                .uri(builder -> builder.pathSegment(
                        "storage", "v1", "object", BUCKET, objectPath).build())
                .contentType(MediaType.APPLICATION_PDF)
                .header("x-upsert", "false")
                .body(pdf)
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public Optional<byte[]> download(String objectPath) {
        try {
            byte[] bytes = admin().get()
                    .uri(builder -> builder.pathSegment(
                            "storage", "v1", "object", BUCKET, objectPath).build())
                    .retrieve()
                    .body(byte[].class);
            return Optional.ofNullable(bytes);
        } catch (RestClientResponseException error) {
            if (error.getStatusCode().value() == 404) return Optional.empty();
            throw error;
        }
    }

    @Override
    public void delete(String objectPath) {
        try {
            admin().delete()
                    .uri(builder -> builder.pathSegment(
                            "storage", "v1", "object", BUCKET, objectPath).build())
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException error) {
            if (error.getStatusCode().value() != 404) throw error;
        }
    }

    @Override
    public List<StoredObject> findCreatedBefore(Instant cutoff, int limit) {
        String raw = admin().post()
                .uri(builder -> builder.pathSegment("storage", "v1", "object", "list", BUCKET).build())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "prefix", "",
                        "limit", limit,
                        "offset", 0,
                        "sortBy", Map.of("column", "created_at", "order", "asc")))
                .retrieve()
                .body(String.class);
        try {
            JsonNode rows = json.readTree(raw == null ? "[]" : raw);
            List<StoredObject> expired = new ArrayList<>();
            if (!rows.isArray()) return expired;
            for (JsonNode row : rows) {
                JsonNode name = row.get("name");
                JsonNode createdAt = row.get("created_at");
                if (name == null || createdAt == null || !name.isString() || !createdAt.isString()) continue;
                Instant created = Instant.parse(createdAt.asString());
                if (!created.isAfter(cutoff)) {
                    expired.add(new StoredObject(name.asString(), created));
                }
            }
            return expired;
        } catch (RuntimeException error) {
            throw new IllegalStateException("Invalid Supabase Storage list response", error);
        }
    }

    private RestClient admin() {
        String key = properties.secretKey();
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("SUPABASE_SECRET_KEY is not set");
        }
        RestClient.Builder configured = builder.clone()
                .baseUrl(properties.url())
                .defaultHeader("apikey", key);
        if (!key.startsWith("sb_secret_")) {
            configured.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + key);
        }
        return configured.build();
    }
}
