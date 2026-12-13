package com.dfoi.drfamilyoi.jobs;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Date;

/**
 * Firebase Cloud Messaging, HTTP v1.
 *
 * The legacy server key is gone, so sending requires a Google OAuth token
 * minted from a service account: a signed JWT exchanged for an access token.
 * Nimbus is already on the classpath for verifying Supabase tokens, so this is
 * a few dozen lines rather than the firebase-admin SDK, which pulls a large
 * tree to do this same exchange plus features this service does not use.
 */
@Component
public class FcmClient {

    private static final Logger log = LoggerFactory.getLogger(FcmClient.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final String SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
    private static final String TOKEN_URI = "https://oauth2.googleapis.com/token";

    record ServiceAccount(String projectId, String clientEmail, PrivateKey privateKey) {
    }

    /** Google's tokens last an hour. Re-minting one per notification would turn a batch of twenty into twenty extra round trips. */
    private record Cached(String token, long expiresAt) {
    }

    private final JobsProperties props;
    private final ObjectMapper json;
    private final RestClient http;
    private volatile Cached cached;
    private Inbox inbox;

    public FcmClient(JobsProperties props, ObjectMapper json, RestClient.Builder builder) {
        this.props = props;
        this.json = json;
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(TIMEOUT);
        this.http = builder.clone().requestFactory(factory).build();
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setInbox(Inbox inbox) { this.inbox = inbox; }

    /**
     * Sends one notification. Returns true on success, false on a token FCM
     * rejected as dead — the caller decides whether to clear it. Anything else
     * throws, because it means the sender is broken rather than the recipient.
     */
    public boolean send(Notification n) {
        return send(n, true);
    }

    /** {@code recordInbox} false: the caller already wrote the one inbox row for this person (several devices). */
    public boolean send(Notification n, boolean recordInbox) {
        boolean timed = n.expiresAt() != null;
        if (timed && !Instant.now().isBefore(n.expiresAt())) return true;
        boolean writeInbox = recordInbox && inbox != null;
        if (writeInbox && !timed) inbox.recordPush(n);
        try {
            return sendMessage(n);
        } finally {
            if (writeInbox && timed) inbox.recordPush(n);
        }
    }

    private boolean sendMessage(Notification n) {
        ServiceAccount account = serviceAccount();
        String token = accessToken(account);
        Instant now = Instant.now();
        if (n.expiresAt() != null && !now.isBefore(n.expiresAt())) return true;

        var response = http.post()
                .uri("https://fcm.googleapis.com/v1/projects/{project}/messages:send", account.projectId())
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .body(n.toMessage(now))
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> { /* handled below by status */ })
                .toEntity(String.class);

        if (response.getStatusCode().is2xxSuccessful()) return true;
        int status = response.getStatusCode().value();
        // HTTP400/404 also describe payload/project failures, not just dead devices.
        // Only the explicit Firebase UNREGISTERED detail ends recipient retries.
        if (isUnregistered(response.getBody())) {
            log.warn("[fcm] dead token, dropping: {}", status);
            return false;
        }
        throw new RetryableFailure(status, retryAfterSeconds(response.getHeaders().getFirst("Retry-After")));
    }

    /** Sanitized failure, retaining only provider retry timing (never the provider body). */
    public static final class RetryableFailure extends IllegalStateException {
        private final int retryAfterSeconds;
        public RetryableFailure(int status, int retryAfterSeconds) {
            super("fcm send failed (HTTP " + status + ")");
            this.retryAfterSeconds = Math.max(0,retryAfterSeconds);
        }
        public int retryAfterSeconds() { return retryAfterSeconds; }
    }
    static int retryAfterSeconds(String value) {
        if (value == null) return 0;
        try { return Math.max(0,Integer.parseInt(value)); }
        catch (NumberFormatException ignored) {
            try {
                long seconds = Duration.between(java.time.Instant.now(),
                        ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).getSeconds()+1;
                return (int)Math.min(Integer.MAX_VALUE,Math.max(0,seconds));
            } catch (RuntimeException e) { return 0; }
        }
    }

    boolean isUnregistered(String body) {
        try {
            if (body == null) return false;
            for (JsonNode detail : json.readTree(body).path("error").path("details"))
                if (detail.path("@type").asString().equals("type.googleapis.com/google.firebase.fcm.v1.FcmError")
                        && detail.path("errorCode").asString().equals("UNREGISTERED")) return true;
        } catch (RuntimeException ignored) { /* Unknown provider failures remain retryable. */ }
        return false;
    }

    /** Parsed on each use rather than at boot: the service must come up without the key. */
    ServiceAccount serviceAccount() {
        String raw = props.fcmServiceAccountJson();
        if (raw == null || raw.isBlank()) throw new IllegalStateException("FCM_SERVICE_ACCOUNT_JSON is not set");
        JsonNode node = json.readTree(raw);
        String projectId = node.path("project_id").asString(null);
        String clientEmail = node.path("client_email").asString(null);
        String privateKey = node.path("private_key").asString(null);
        if (projectId == null || clientEmail == null || privateKey == null) {
            throw new IllegalStateException("FCM_SERVICE_ACCOUNT_JSON is missing required fields");
        }
        return new ServiceAccount(projectId, clientEmail, parsePkcs8(privateKey));
    }

    /**
     * Env vars flatten newlines in a pasted JSON key; put them back or the PEM
     * will not parse. This is the single most common FCM setup failure.
     */
    static PrivateKey parsePkcs8(String pem) {
        String body = pem.replace("\\n", "\n")
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        try {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("FCM_SERVICE_ACCOUNT_JSON private_key is not a PKCS#8 RSA key", e);
        }
    }

    private String accessToken(ServiceAccount account) {
        Cached c = cached;
        long now = System.currentTimeMillis();
        if (c != null && now < c.expiresAt()) return c.token();

        String assertion = signAssertion(account, now);
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer");
        form.add("assertion", assertion);

        JsonNode body = http.post()
                .uri(TOKEN_URI)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    throw new IllegalStateException("google oauth failed (HTTP " + res.getStatusCode().value() + ")");
                })
                .body(JsonNode.class);

        String token = body.path("access_token").asString(null);
        long expiresIn = body.path("expires_in").asLong(3600);
        if (token == null) throw new IllegalStateException("google oauth returned no access_token");
        // A minute of slack so a token cannot expire mid-batch.
        cached = new Cached(token, now + (expiresIn - 60) * 1000);
        return token;
    }

    private static String signAssertion(ServiceAccount account, long now) {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(account.clientEmail())
                .audience(TOKEN_URI)
                .issueTime(new Date(now))
                .expirationTime(new Date(now + 3600_000))
                .claim("scope", SCOPE)
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        try {
            jwt.sign(new RSASSASigner(account.privateKey()));
        } catch (JOSEException e) {
            throw new IllegalStateException("could not sign service-account assertion", e);
        }
        return jwt.serialize();
    }
}
