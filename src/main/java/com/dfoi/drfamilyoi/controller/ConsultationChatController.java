package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.common.ApiResponse;
import com.dfoi.drfamilyoi.dto.request.ConsultationMessageRequest;
import com.dfoi.drfamilyoi.service.ConsultationChatService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/consultations/{id}/messages")
public class ConsultationChatController {
    private final ConsultationChatService service;
    public ConsultationChatController(ConsultationChatService service) { this.service = service; }
    @PostMapping
    public ApiResponse send(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                            @RequestBody ConsultationMessageRequest body) {
        return ApiResponse.of(0, "OK", service.send(jwt, id, body));
    }
    @GetMapping
    public ApiResponse history(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                              @RequestParam(required=false) String after,
                              @RequestParam(defaultValue="50") int limit) {
        return ApiResponse.of(0, "OK", service.history(jwt, id, after, limit));
    }
}
