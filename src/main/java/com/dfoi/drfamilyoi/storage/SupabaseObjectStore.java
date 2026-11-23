package com.dfoi.drfamilyoi.storage;

import com.dfoi.drfamilyoi.supabase.PostgrestException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link ObjectStore} over Supabase Storage's REST API, for one bucket. The
 * client must be authorized as {@code service_role}
 * ({@code SupabaseClients.asAdmin()} sends binary bodies as-is).
 */
public class SupabaseObjectStore implements ObjectStore {

    private final RestClient admin;
    private final String bucket;
    private final ObjectMapper json = JsonMapper.builder().build();

    public SupabaseObjectStore(RestClient adminClient, String bucket) {
        this.admin = adminClient;
        this.bucket = bucket;
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        try {
            admin.post()
                    .uri(u -> u.pathSegment(objectPath(key)).build())
                    .contentType(MediaType.parseMediaType(contentType))
                    .header("x-upsert", "false")
                    .body(bytes)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RuntimeException error) {
            throw failure("put", key, error);
        }
    }

    @Override
    public Optional<byte[]> get(String key) {
        try {
            byte[] bytes = admin.get()
                    .uri(u -> u.pathSegment(objectPath(key)).build())
                    .retrieve()
                    .body(byte[].class);
            return Optional.ofNullable(bytes);
        } catch (RuntimeException error) {
            int status = statusOf(error);
            if (status == 400 || status == 404) return Optional.empty();
            throw failure("get", key, error);
        }
    }

    @Override
    public void delete(Collection<String> keys) {
        if (keys.isEmpty()) return;
        try {
            admin.method(HttpMethod.DELETE)
                    .uri(u -> u.pathSegment("storage", "v1", "object", bucket).build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("prefixes", List.copyOf(keys)))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RuntimeException error) {
            throw failure("delete", keys.size() + " key(s)", error);
        }
    }

    @Override
    public List<StoredObject> listCreatedBefore(Instant cutoff, int limit) {
        try {
            String raw = admin.post()
                    .uri(u -> u.pathSegment("storage", "v1", "object", "list", bucket).build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "prefix", "",
                            "limit", limit,
                            "offset", 0,
                            "sortBy", Map.of("column", "created_at", "order", "asc")))
                    .retrieve()
                    .body(String.class);
            JsonNode rows = json.readTree(raw == null ? "[]" : raw);
            List<StoredObject> expired = new ArrayList<>();
            if (!rows.isArray()) return expired;
            for (JsonNode row : rows) {
                if (expired.size() >= limit) break;
                JsonNode name = row.get("name");
                JsonNode createdAt = row.get("created_at");
                if (name == null || createdAt == null || !name.isString() || !createdAt.isString()) continue;
                Instant created = Instant.parse(createdAt.asString());
                if (created.isBefore(cutoff)) {
                    expired.add(new StoredObject(name.asString(), created));
                }
            }
            return expired;
        } catch (RuntimeException error) {
            throw failure("list", bucket, error);
        }
    }

    /** Path segments of {@code storage/v1/object/<bucket>/<key>}; a key's own slashes stay separators. */
    private String[] objectPath(String key) {
        List<String> segments = new ArrayList<>(List.of("storage", "v1", "object", bucket));
        for (String part : key.split("/")) {
            if (!part.isEmpty()) segments.add(part);
        }
        return segments.toArray(String[]::new);
    }

    private static int statusOf(RuntimeException error) {
        if (error instanceof RestClientResponseException response) return response.getStatusCode().value();
        if (error instanceof PostgrestException postgrest) return postgrest.getStatus().value();
        return -1;
    }

    private ObjectStoreException failure(String operation, String key, RuntimeException cause) {
        return new ObjectStoreException(
                "Supabase Storage " + operation + " failed for " + bucket + "/" + key, cause);
    }
}
