package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.jobs.JobRun;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.service.CallService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Calls in a consultation (DFOI-255, migration 072). {@code /zego/callback} is unauthenticated in
 * {@code SecurityConfig}: its caller is ZegoCloud and its signature is checked before anything else.
 */
@RestController
public class CallController {

    public record StartBody(String type) { }

    /** DFOI-362: the app's per-install id; absent from apps older than migration 091. */
    public record DeviceBody(String deviceId, String reason) { }

    private final CallService calls;
    private final ObjectMapper json;
    private final ReminderJob jobs;

    public CallController(CallService calls, ObjectMapper json, ReminderJob jobs) {
        this.calls = calls;
        this.json = json;
        this.jobs = jobs;
    }

    @PostMapping("/api/v1/consultations/{id}/calls")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> start(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                                     @RequestBody(required = false) StartBody body) {
        return calls.start(jwt.getSubject(), id, body == null ? null : body.type());
    }

    @GetMapping("/api/v1/consultations/{id}/calls")
    public JsonNode log(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return calls.log(jwt.getSubject(), id);
    }

    @PostMapping("/api/v1/consultations/{id}/extend")
    public JsonNode extend(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return calls.extend(jwt.getSubject(), id);
    }

    /** DFOI-377: pg_cron every minute. Unauthenticated in SecurityConfig like the other /jobs/*. */
    @PostMapping("/jobs/plan-calls")
    public ResponseEntity<?> planCalls(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!jobs.cronAuthorised(secret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorised"));
        }
        return ResponseEntity.ok(JobRun.run("plan-calls", calls::timeouts));
    }

    @PostMapping("/api/v1/calls/{callId}/join")
    public Map<String, Object> join(@AuthenticationPrincipal Jwt jwt, @PathVariable String callId,
                                    @RequestBody(required = false) DeviceBody body) {
        return calls.join(jwt.getSubject(), callId, body == null ? null : body.deviceId());
    }

    @PostMapping("/api/v1/calls/{callId}/end")
    public Map<String, Object> end(@AuthenticationPrincipal Jwt jwt, @PathVariable String callId,
                                   @RequestBody(required = false) DeviceBody body) {
        return calls.end(jwt.getSubject(), callId, body == null ? null : body.deviceId(),
                body == null ? null : body.reason());
    }

    /** JSON or form-encoded: ZegoCloud's docs say the first, their sample code reads the second. */
    @PostMapping("/zego/callback")
    public ResponseEntity<Map<String, Object>> callback(HttpServletRequest request) throws IOException {
        Map<String, String> fields = new HashMap<>();
        String type = String.valueOf(request.getContentType()).toLowerCase(Locale.ROOT);
        if (type.contains("json")) {
            JsonNode body;
            try {
                body = json.readTree(request.getInputStream());
            } catch (JacksonException e) {
                return ResponseEntity.badRequest().body(Map.of("error", "malformed request body"));
            }
            if (body != null && body.isObject()) {
                body.properties().forEach(e -> {
                    if (e.getValue().isValueNode() && !e.getValue().isNull()) fields.put(e.getKey(), urlDecoded(e.getValue().asString()));
                });
            }
        } else {
            // Form parameters arrive already decoded by the servlet container.
            request.getParameterMap().forEach((k, v) -> { if (v.length > 0) fields.put(k, v[0]); });
        }
        HttpStatus status = calls.callback(fields);
        return ResponseEntity.status(status)
                .body(status.is2xxSuccessful() ? Map.of("code", 0) : Map.of("error", "invalid signature"));
    }

    /** The JSON values are URL-encoded ("UrlDecode it", ZegoCloud's callback docs). */
    private static String urlDecoded(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return value;
        }
    }
}
