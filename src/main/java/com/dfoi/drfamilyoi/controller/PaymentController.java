package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.JobRun;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.payment.RefundJob;
import com.dfoi.drfamilyoi.payment.SubscriptionLifecycle;
import com.dfoi.drfamilyoi.payment.SubscriptionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * DFOI-51 subscription payments. The webhook and the return page are unauthenticated (see
 * {@code SecurityConfig}): the webhook's caller is the gateway and its signature is checked
 * before anything else; the return page only tells the user to go back to the app.
 */
@RestController
public class PaymentController {

    private static final Pattern IP = Pattern.compile("[0-9a-fA-F:.]{3,45}");

    private final SubscriptionService subscriptions;
    private final SubscriptionLifecycle lifecycle;
    private final ReminderJob jobs;
    private final RefundJob refunds;

    public PaymentController(SubscriptionService subscriptions, SubscriptionLifecycle lifecycle, ReminderJob jobs,
                             RefundJob refunds) {
        this.subscriptions = subscriptions;
        this.lifecycle = lifecycle;
        this.jobs = jobs;
        this.refunds = refunds;
    }

    /** {@code {"package": "FAMILY", "gateway": "VNPAY"}}. The amount is never the client's. */
    @PostMapping("/subscriptions/checkout")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> checkout(@AuthenticationPrincipal Jwt jwt,
                                        @RequestBody(required = false) Map<String, Object> body,
                                        HttpServletRequest request) {
        return subscriptions.checkout(jwt.getSubject(), text(body, "package"), text(body, "gateway"),
                text(body, "period"), clientIp(request));
    }

    @GetMapping("/payments/{id}")
    public Map<String, Object> status(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return subscriptions.status(jwt.getSubject(), id);
    }

    /** DFOI-331: the patient left a consultation's payment screen unpaid; DFOI-398: or a subscription checkout. Answers like {@code GET /payments/{id}}. */
    @PostMapping("/payments/{id}/cancel")
    public Map<String, Object> cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return subscriptions.cancel(jwt.getSubject(), id);
    }

    /** VNPay's IPN is a GET with a query string; MoMo's and PayOS's are JSON POSTs. Same handler. */
    @RequestMapping(value = "/payments/webhook/{gateway}", method = {RequestMethod.GET, RequestMethod.POST})
    public ResponseEntity<?> webhook(@PathVariable String gateway,
                                     @RequestParam Map<String, String> query,
                                     @RequestBody(required = false) Map<String, Object> body) {
        return subscriptions.webhook(gateway, query, body);
    }

    /** pg_cron every 5 minutes (DFOI-234 pattern): settle open payments the app is no longer asking about. */
    @PostMapping("/jobs/payments/reconcile")
    public ResponseEntity<?> reconcile(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!jobs.cronAuthorised(secret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorised"));
        }
        return ResponseEntity.ok(JobRun.run("payments-reconcile", subscriptions::reconcile));
    }

    /** DFOI-308, pg_cron every 5 minutes: refund what the status triggers queued, then send payment pushes. */
    @PostMapping("/jobs/payments/refunds")
    public ResponseEntity<?> refunds(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!jobs.cronAuthorised(secret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorised"));
        }
        return ResponseEntity.ok(JobRun.run("payments-refunds", refunds::run));
    }

    /** DFOI-295: what cancelling would do (groups frozen, members locked, bookings cancelled). Changes nothing. */
    @GetMapping("/subscriptions/cancel-preview")
    public Map<String, Object> cancelPreview(@AuthenticationPrincipal Jwt jwt) {
        return lifecycle.preview(jwt.getSubject());
    }

    /** DFOI-295: {@code {"reason": "…"}} (optional). Immediate, no refund; 409 when nothing is active. */
    @PostMapping("/subscriptions/cancel")
    public Map<String, Object> cancel(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) Map<String, Object> body) {
        Object reason = body == null ? null : body.get("reason");
        if (reason != null && !(reason instanceof String)) throw HttpError.badRequest("reason must be a string");
        return lifecycle.cancel(jwt.getSubject(), reason == null ? null : reason.toString());
    }

    /** DFOI-233, pg_cron every 5 minutes: tell downgraded users once, cancel bookings no longer covered. */
    @PostMapping("/jobs/subscriptions/expiry")
    public ResponseEntity<?> expiry(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!jobs.cronAuthorised(secret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorised"));
        }
        return ResponseEntity.ok(JobRun.run("subscriptions-expiry", lifecycle::expire));
    }

    /** Where every gateway sends the user back. Never proof of payment: the app asks {@code /payments/{id}}. */
    @GetMapping(value = "/payments/return", produces = "text/html;charset=UTF-8")
    public String returned() {
        return """
                <!doctype html><html lang="vi"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1"><title>DrFamilyOi</title></head>
                <body style="font-family:sans-serif;text-align:center;padding:48px 24px">
                <h2>Đã ghi nhận thanh toán</h2>
                <p>Hãy quay lại ứng dụng DrFamilyOi. Gói sẽ được kích hoạt ngay khi cổng thanh toán xác nhận.</p>
                </body></html>""";
    }

    /** Render is behind a proxy: the first X-Forwarded-For hop is the user. VNPay requires some IP. Shared with ConsultationCheckoutController. */
    static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        String ip = forwarded == null || forwarded.isBlank() ? request.getRemoteAddr() : forwarded.split(",")[0].trim();
        return ip != null && IP.matcher(ip).matches() ? ip : "127.0.0.1";
    }

    private static String text(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        return v == null ? null : v.toString().trim().toUpperCase();
    }
}
