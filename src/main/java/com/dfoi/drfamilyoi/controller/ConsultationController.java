package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.common.ApiResponse;
import com.dfoi.drfamilyoi.dto.request.ConsultationRequest;
import com.dfoi.drfamilyoi.service.ConsultationRequestService;
import com.dfoi.drfamilyoi.service.ConsultationCoverageService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/consultations")
public class ConsultationController {
    private final ConsultationRequestService service;
    private final ConsultationCoverageService coverage;
    public ConsultationController(ConsultationRequestService service, ConsultationCoverageService coverage) {
        this.service = service; this.coverage = coverage;
    }
    @GetMapping("/eligibility")
    public ApiResponse eligibility(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.of(0, "OK", coverage.eligibility(jwt));
    }
    @GetMapping("/pharmacists")
    public ApiResponse directory(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue="20") int limit,
            @RequestParam(required=false) String afterId) {
        return ApiResponse.of(0, "OK", service.directory(jwt, limit, afterId));
    }
    @GetMapping("/pharmacists/{id}")
    public ApiResponse pharmacistProfile(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
            @RequestParam(defaultValue="0") int offset) {
        return ApiResponse.of(0, "OK", service.pharmacistProfile(jwt, id, offset));
    }
    @GetMapping
    public ApiResponse list(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue="20") int limit,
            @RequestParam(required=false) String afterId, @RequestParam(required=false) String status) {
        return ApiResponse.of(0, "OK", service.list(jwt, limit, afterId, status));
    }
    @GetMapping("/{id}")
    public ApiResponse detail(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return ApiResponse.of(0, "OK", service.detail(jwt, id));
    }
    @GetMapping("/pending")
    public ApiResponse pending(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue="20") int limit,
            @RequestParam(required=false) String afterCreatedAt, @RequestParam(required=false) String afterId) {
        return ApiResponse.of(0, "OK", service.pending(jwt, limit, afterCreatedAt, afterId));
    }
    @PostMapping("/{id}/accept")
    public ApiResponse accept(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return ApiResponse.of(0, "OK", service.accept(jwt, id));
    }
    @PostMapping("/{id}/reject")
    public ApiResponse reject(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return ApiResponse.of(0, "OK", service.reject(jwt, id));
    }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse create(@AuthenticationPrincipal Jwt jwt, @RequestBody ConsultationRequest body) {
        return ApiResponse.of(0, "CONS_003", service.create(jwt, body));
    }
    @PostMapping("/{id}/cancel")
    public ApiResponse cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return ApiResponse.of(0, "OK", service.cancel(jwt, id));
    }
}
