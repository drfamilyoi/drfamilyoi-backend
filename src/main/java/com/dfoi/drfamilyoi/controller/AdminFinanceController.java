package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.JobRun;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.payment.AdminPaymentService;
import com.dfoi.drfamilyoi.payment.FeeChangeService;
import com.dfoi.drfamilyoi.payment.PayoutService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import tools.jackson.databind.JsonNode;

import java.util.Map;

/**
 * Money, admin side: DFOI-16 (subscription payments, read-only) and DFOI-309 (automatic pharmacist
 * payouts), plus the payout job the Supabase {@code pg_cron} calls with {@code X-Cron-Secret}.
 */
@RestController
public class AdminFinanceController {

    private final AdminPaymentService payments;
    private final PayoutService payouts;
    private final PharmacistService pharmacists;
    private final ReminderJob jobs;
    private final FeeChangeService fees;

    public AdminFinanceController(AdminPaymentService payments, PayoutService payouts,
                                  PharmacistService pharmacists, ReminderJob jobs, FeeChangeService fees) {
        this.payments = payments;
        this.payouts = payouts;
        this.pharmacists = pharmacists;
        this.jobs = jobs;
        this.fees = fees;
    }

    @GetMapping("/admin/payments")
    public Map<String, Object> listPayments(@AuthenticationPrincipal Jwt jwt,
                                            @RequestParam(required = false) String from,
                                            @RequestParam(required = false) String to,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(name = "package", required = false) String pkg,
                                            @RequestParam(required = false) String gateway,
                                            @RequestParam(required = false) String q,
                                            @RequestParam(required = false) String purpose,
                                            @RequestParam(defaultValue = "false") boolean escalated,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "20") int size) {
        admin(jwt);
        if (purpose != null && !"CONSULTATION".equals(purpose)) throw HttpError.badRequest("purpose must be CONSULTATION");
        if ("CONSULTATION".equals(purpose)) return payments.consultations(status, escalated, page, size);
        return payments.list(from, to, status, pkg, gateway, q, page, size);
    }

    @PostMapping("/admin/payments/{id}/refund-retry")
    public JsonNode retryRefund(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        admin(jwt);
        return payments.retryRefund(jwt.getSubject(), id);
    }

    @GetMapping("/admin/consultation-pricing")
    public Map<String, Object> pricing(@AuthenticationPrincipal Jwt jwt) {
        admin(jwt);
        return payments.pricing();
    }

    @PutMapping("/admin/consultation-pricing")
    public JsonNode updatePricing(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) Map<String, Object> body) {
        admin(jwt);
        return payments.updatePricing(jwt.getSubject(), body);
    }

    @PutMapping("/admin/pharmacists/{id}/years-experience")
    public JsonNode years(@AuthenticationPrincipal Jwt jwt, @PathVariable String id, @RequestBody Map<String, Object> body) {
        admin(jwt);
        return payments.setYearsExperience(jwt.getSubject(), id, body.get("years"));
    }

    @GetMapping("/admin/invoices")
    public Map<String, Object> invoices(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "20") int size) {
        admin(jwt);
        return payments.invoices(page, size);
    }

    @GetMapping("/admin/payments/{id}")
    public Map<String, Object> payment(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        admin(jwt);
        return payments.detail(id);
    }

    /** {@code period=YYYY-MM}, {@code status=PROCESSING|PAID|FAILED}. */
    @GetMapping("/admin/payouts")
    public Map<String, Object> listPayouts(@AuthenticationPrincipal Jwt jwt,
                                           @RequestParam(required = false) String period,
                                           @RequestParam(required = false) String status,
                                           @RequestParam(defaultValue = "0") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        admin(jwt);
        return payouts.list(period, status, page, size);
    }

    @GetMapping("/admin/payouts/{id}")
    public Map<String, Object> payout(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        admin(jwt);
        return payouts.detail(id);
    }

    /** DFOI-309, pg_cron daily 02:00 UTC = 09:00 VN: pay what is due, retry yesterday's failures. */
    @PostMapping("/jobs/payouts/run")
    public ResponseEntity<?> runPayouts(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!jobs.cronAuthorised(secret)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorised"));
        return ResponseEntity.ok(JobRun.run("payouts-run", payouts::run));
    }

    @PostMapping("/admin/payouts/{id}/retry")
    public Map<String, Object> retryPayout(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        admin(jwt);
        return payouts.retry(jwt.getSubject(), id);
    }

    @PostMapping("/admin/payouts/{id}/approve")
    public Map<String, Object> approvePayout(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        admin(jwt);
        return payouts.approve(jwt.getSubject(), id);
    }

    /** {@code {pharmacistId, amountVnd, reason}}: a signed ADJUSTMENT row in this month's earnings. */
    @PostMapping("/admin/earnings/adjustments")
    public JsonNode adjust(@AuthenticationPrincipal Jwt jwt, @RequestBody Map<String, Object> body) {
        admin(jwt);
        return payouts.adjust(jwt.getSubject(), String.valueOf(body.get("pharmacistId")), body.get("amountVnd"), body.get("reason"));
    }

    @GetMapping("/admin/finance/summary")
    public JsonNode summary(@AuthenticationPrincipal Jwt jwt, @RequestParam String month) {
        admin(jwt);
        return payouts.summary(jwt.getSubject(), month);
    }

    @GetMapping("/admin/call-quota/{ownerId}")
    public JsonNode callQuota(@AuthenticationPrincipal Jwt jwt, @PathVariable String ownerId) {
        admin(jwt);
        return payouts.callQuota(jwt.getSubject(), ownerId);
    }

    @GetMapping("/admin/fee-change-requests")
    public JsonNode feeChanges(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) String status,
                               @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        admin(jwt);
        return fees.list(jwt.getSubject(), status, page, size);
    }

    @PostMapping("/admin/fee-change-requests/{id}/approve")
    public JsonNode approveFee(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        admin(jwt);
        return fees.review(jwt.getSubject(), id, true, null);
    }

    @PostMapping("/admin/fee-change-requests/{id}/reject")
    public JsonNode rejectFee(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                              @RequestBody(required = false) Map<String, Object> body) {
        admin(jwt);
        Object reason = body == null ? null : body.get("reason");
        return fees.review(jwt.getSubject(), id, false, reason instanceof String s ? s : null);
    }

    private void admin(Jwt jwt) {
        if (!pharmacists.isAdmin(jwt.getSubject())) throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
    }
}
