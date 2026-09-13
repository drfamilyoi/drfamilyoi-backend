package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.dto.request.CreatePaymentRequest;
import com.dfoi.drfamilyoi.dto.request.WithdrawalRequest;
import com.dfoi.drfamilyoi.payment.PaymentService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Money. These are the endpoints that use {@code service_role}, and the only
 * ones. The webhook is unauthenticated (see {@code SecurityConfig}) because the
 * caller is MoMo or VNPay; its HMAC is checked before anything else runs.
 */
@RestController
public class PaymentController {

    private final PaymentService payments;

    public PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @PostMapping("/payments")
    public ResponseEntity<Map<String, Object>> create(@AuthenticationPrincipal Jwt jwt,
                                                      @RequestBody(required = false) CreatePaymentRequest body) {
        PaymentService.OpenPayment open = payments.createPayment(jwt.getSubject(), body);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("payment_id", open.paymentId());
        out.put("amount", open.amount());
        if (!open.created()) out.put("reused", true);
        return ResponseEntity.status(open.created() ? HttpStatus.CREATED : HttpStatus.OK).body(out);
    }

    /** VNPay's IPN is a GET with a query string; MoMo's is a JSON POST. Same handler. */
    @RequestMapping(value = "/payments/webhook/{gateway}", method = {RequestMethod.GET, RequestMethod.POST})
    public Map<String, Object> webhook(@PathVariable String gateway,
                                       @RequestParam Map<String, String> query,
                                       @RequestBody(required = false) Map<String, Object> body) {
        return payments.webhook(gateway, query, body);
    }

    @PostMapping("/withdrawals")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, String> withdraw(@AuthenticationPrincipal Jwt jwt,
                                        @RequestBody(required = false) WithdrawalRequest body) {
        return Map.of("withdraw_request_id", payments.createWithdrawal(jwt.getSubject(), body));
    }
}
