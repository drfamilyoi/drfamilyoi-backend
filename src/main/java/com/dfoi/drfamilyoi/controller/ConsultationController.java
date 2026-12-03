package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.common.ApiResponse;
import com.dfoi.drfamilyoi.consultation.ConsultationFailure;
import com.dfoi.drfamilyoi.service.ConsultationRequestService;
import com.dfoi.drfamilyoi.service.ConsultationCoverageService;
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
    // ponytail: unused by the DFOI-308 app (every consultation is paid, 082 makes coverage always true);
    // remove with the next API cleanup.
    @GetMapping("/eligibility")
    public ApiResponse eligibility(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.of(0, "OK", coverage.eligibility(jwt));
    }
    @GetMapping("/pharmacists")
    public ApiResponse directory(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue="20") int limit,
            @RequestParam(required=false) String afterId, @RequestParam(required=false) String ranking,
            @RequestParam(required=false) String cursor, @RequestParam(defaultValue="false") boolean fresh) {
        if (ranking == null && cursor == null) return ApiResponse.of(0, "OK", service.directory(jwt, limit, afterId));
        return ApiResponse.of(0, "OK", service.rankedDirectory(jwt, limit, ranking, cursor, afterId, fresh));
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
    /**
     * DFOI-308 (D4): closed. A request is created by {@code confirm_payment} once its checkout
     * ({@code POST /api/v1/consultations/checkout}) is paid; 4002 is what an old APK already shows.
     */
    @PostMapping
    public ApiResponse create() {
        throw new ConsultationFailure(403, 4002, "payment required");
    }
    @PostMapping("/{id}/cancel")
    public ApiResponse cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return ApiResponse.of(0, "OK", service.cancel(jwt, id));
    }
}
