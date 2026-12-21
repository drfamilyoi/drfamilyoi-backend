package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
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

import java.util.Map;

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

    /** Patient: ask for a pharmacist — any on-duty one, or (106) only {@code pharmacistId}, or (132) {@code free: true}; (110) with topic, note, files. */
    @PostMapping
    public JsonNode create(@AuthenticationPrincipal Jwt jwt,
                           @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> b = body == null ? Map.of() : body;
        Long version = ConsultationRpc.optionalPriceVersion(b.get("priceVersion"));
        // (132) {free: true} = tư vấn miễn phí (DFOI-445); any other value of "free" is a normal plan request.
        boolean free = Boolean.TRUE.equals(b.get("free"));
        // (168, DFOI-492) {quick: true} = "Tư vấn ngay": the quoted pharmacist gets 60 s, then the request moves on.
        return plan.create(jwt.getSubject(), text(b, "pharmacistId"), text(b, "topic"), text(b, "note"),
                ids(b), version, Boolean.TRUE.equals(b.get("autoVoice")), free, Boolean.TRUE.equals(b.get("quick")),
                text(b, "previousQuickSearchId"));
    }

    /** (110) The request sheet: {@code {pharmacistId?, topic?, note?, attachmentIds?: [uuid]}}. */
    private static String text(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (v != null && !(v instanceof String))
            throw com.dfoi.drfamilyoi.exception.HttpError.badRequest("invalid " + key);
        return (String) v;
    }

    private static java.util.List<String> ids(Map<String, Object> body) {
        Object v = body.get("attachmentIds");
        if (v == null) return java.util.List.of();
        if (!(v instanceof java.util.List<?> list) || !list.stream().allMatch(String.class::isInstance))
            throw com.dfoi.drfamilyoi.exception.HttpError.badRequest("invalid attachmentIds");
        return list.stream().map(String.class::cast).toList();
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
