package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.service.PlanCallService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * DFOI-376 quick match on plan quota (migration 103). Refusals are {@code {error}} with 400/403/404/409 like the
 * call endpoints: 409 "no plan calls left", "already taken", "request no longer available", "on duty required to accept".
 */
@RestController
@RequestMapping("/api/v1/consultations/plan-calls")
public class PlanCallController {

    private final PlanCallService plan;

    public PlanCallController(PlanCallService plan) {
        this.plan = plan;
    }

    /** Patient: ask for a pharmacist — any on-duty one, or (106) only {@code pharmacistId}. */
    @PostMapping
    public JsonNode create(@AuthenticationPrincipal Jwt jwt,
                           @RequestBody(required = false) java.util.Map<String, Object> body) {
        Object pharmacist = body == null ? null : body.get("pharmacistId");
        return plan.create(jwt.getSubject(), pharmacist instanceof String s ? s : null);
    }

    /** Pharmacist: open requests, oldest first, without the ones they rejected. */
    @GetMapping("/pending")
    public JsonNode pending(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "50") int limit) {
        return plan.pending(jwt.getSubject(), limit);
    }

    /** Patient: the waiting screen polls this. */
    @GetMapping("/{id}")
    public JsonNode detail(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return plan.detail(jwt.getSubject(), id);
    }

    @PostMapping("/{id}/cancel")
    public JsonNode cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return plan.cancel(jwt.getSubject(), id);
    }

    @PostMapping("/{id}/accept")
    public JsonNode accept(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return plan.accept(jwt.getSubject(), id);
    }

    @PostMapping("/{id}/reject")
    public JsonNode reject(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return plan.reject(jwt.getSubject(), id);
    }
}
