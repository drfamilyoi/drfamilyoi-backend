package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.service.CallService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Calls in a consultation (DFOI-255, migration 072). {@code /zego/callback} is unauthenticated in
 * {@code SecurityConfig}: its caller is ZegoCloud and its signature is checked before anything else.
 */
@RestController
public class CallController {

    public record StartBody(String type) { }

    private final CallService calls;
    private final ObjectMapper json;

    public CallController(CallService calls, ObjectMapper json) {
        this.calls = calls;
        this.json = json;
    }

    @PostMapping("/api/v1/consultations/{id}/calls")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> start(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                                     @RequestBody(required = false) StartBody body) {
        return calls.start(jwt.getSubject(), id, body == null ? null : body.type());
    }

    @PostMapping("/api/v1/calls/{callId}/join")
    public Map<String, Object> join(@AuthenticationPrincipal Jwt jwt, @PathVariable String callId) {
        return calls.join(jwt.getSubject(), callId);
    }

    @PostMapping("/api/v1/calls/{callId}/end")
    public Map<String, Object> end(@AuthenticationPrincipal Jwt jwt, @PathVariable String callId) {
        return calls.end(jwt.getSubject(), callId);
    }

    /** JSON or form-encoded: ZegoCloud's docs say the first, their sample code reads the second. */
    @PostMapping("/zego/callback")
    public ResponseEntity<Map<String, Object>> callback(HttpServletRequest request) throws IOException {
        Map<String, String> fields = new HashMap<>();
        String type = String.valueOf(request.getContentType()).toLowerCase();
        if (type.contains("json")) {
            JsonNode body;
            try {
                body = json.readTree(request.getInputStream());
            } catch (JacksonException e) {
                return ResponseEntity.badRequest().body(Map.of("error", "malformed request body"));
            }
            if (body != null && body.isObject()) {
                body.properties().forEach(e -> {
                    if (e.getValue().isValueNode()) fields.put(e.getKey(), e.getValue().asString());
                });
            }
        } else {
            request.getParameterMap().forEach((k, v) -> { if (v.length > 0) fields.put(k, v[0]); });
        }
        HttpStatus status = calls.callback(fields);
        return ResponseEntity.status(status)
                .body(status.is2xxSuccessful() ? Map.of("code", 0) : Map.of("error", "invalid signature"));
    }
}
