package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.common.ApiResponse;
import com.dfoi.drfamilyoi.payment.ConsultationCheckoutService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * DFOI-308: every consultation is paid first. {@code {pharmacistId?, topic, requestNote?, startsAt?, gateway}}
 * — no pharmacistId (and no startsAt) is a paid quick match (migration 130), confirmed into a plan-call request.
 * opens a PENDING payment (and, with {@code startsAt}, a 5-minute slot hold); the request or booking itself is
 * created by {@code confirm_payment} when the gateway confirms. The amount is never the client's.
 */
@RestController
public class ConsultationCheckoutController {
    private final ConsultationCheckoutService checkout;

    public ConsultationCheckoutController(ConsultationCheckoutService checkout) { this.checkout = checkout; }

    @GetMapping("/api/v1/consultations/quote")
    public ApiResponse quote(@AuthenticationPrincipal Jwt jwt,
                             @RequestParam(required = false) String pharmacistId,
                             @RequestParam(defaultValue = "false") boolean paidOnly,
                             @RequestParam(required = false) String previousQuickSearchId) {
        return ApiResponse.of(0, "OK", paidOnly
                ? checkout.paidFallbackQuote(jwt, previousQuickSearchId) : checkout.quote(jwt, pharmacistId));
    }

    @PostMapping("/api/v1/consultations/checkout")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse checkout(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) Map<String, Object> body,
                                HttpServletRequest request) {
        return ApiResponse.of(0, "OK", checkout.checkout(jwt, body, PaymentController.clientIp(request)));
    }
}
