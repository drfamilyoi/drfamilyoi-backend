package com.dfoi.drfamilyoi.supabase;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * The two ways this service talks to PostgREST. This class is the whole reason
 * the architecture holds together, so the rules are spelled out here:
 *
 * <ol>
 *   <li>Anything acting on behalf of a user goes through {@link #asUser(Jwt)},
 *       which forwards that user's own token. Every query it runs is subject to
 *       the same RLS policies the Flutter app gets — the server has no extra
 *       reach, which is exactly what we want for user-facing endpoints.</li>
 *   <li>{@link #asAdmin()} is {@code service_role} and bypasses RLS completely.
 *       It is only for operations that act as the system: payment webhooks, the
 *       reminder cron, the pharmacist-role flip, and private temporary-report
 *       storage/cleanup, plus the narrow consultation eligibility metadata reads
 *       derived from a verified actor and trusted family links (DFOI-301). Those
 *       reads reconcile with consultation_covered and never return Host rows.
 *       If you are reaching for it
 *       because a user query came back empty, stop — an empty result is usually
 *       RLS telling the truth (or one of the tables that still has RLS on with
 *       zero policies; check {@code pg_policies} first).</li>
 * </ol>
 *
 * A client per request rather than a shared singleton: the RestClient is a thin
 * wrapper and a singleton would have to carry per-request auth anyway, which is
 * how one user's token leaks into another user's query.
 */
@Component
public class SupabaseClients {

    /** PostgREST's "exactly one row" mode — the equivalent of supabase-js {@code .single()}. */
    public static final MediaType SINGLE_OBJECT = MediaType.parseMediaType("application/vnd.pgrst.object+json");

    private final SupabaseProperties props;
    private final RestClient.Builder builder;
    private final ObjectMapper json;

    public SupabaseClients(SupabaseProperties props, RestClient.Builder builder, ObjectMapper json) {
        this.props = props;
        this.builder = builder;
        this.json = json;
    }

    /** The project URL, for public storage links ({@code /storage/v1/object/public/...}). */
    public String url() {
        return props.url();
    }

    /** A PostgREST client scoped to the calling user. RLS decides what it can see. */
    public RestClient asUser(Jwt jwt) {
        return client(props.publishableKey(), jwt.getTokenValue());
    }

    /**
     * The secret-key client, authorized as database {@code service_role}. New
     * opaque keys belong only in {@code apikey}; the compatibility fallback for
     * a legacy JWT also supplies its required bearer header.
     */
    public RestClient asAdmin() {
        String key = props.secretKey();
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("SUPABASE_SECRET_KEY is not set");
        }
        return key.startsWith("sb_secret_") ? client(key, null) : client(key, key);
    }

    private RestClient client(String apiKey, String bearer) {
        RestClient.Builder configured = builder.clone()
                .baseUrl(props.url())
                .defaultHeader("apikey", apiKey)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
                    throw error(response.getStatusCode(), response.getBody());
                });
        if (bearer != null) {
            configured.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
        }
        return configured.build();
    }

    /** PostgREST errors are {@code {"code","message","details","hint"}}; keep the code and the message. */
    private PostgrestException error(HttpStatusCode status, java.io.InputStream body) {
        String raw;
        try {
            raw = new String(body.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return new PostgrestException(status, null, "postgrest error");
        }
        try {
            JsonNode node = json.readTree(raw);
            JsonNode message = node.get("message");
            JsonNode code = node.get("code");
            return new PostgrestException(status,
                    code != null && code.isString() ? code.asString() : null,
                    message != null && message.isString() ? message.asString() : raw);
        } catch (RuntimeException e) {
            return new PostgrestException(status, null, raw);
        }
    }
}
