package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.jobs.JobRun;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.payment.OrderCheckoutService;
import com.dfoi.drfamilyoi.service.OrderService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.Map;

/** DFOI-455/458/459/463: medicine orders. User: create, list, detail, cancel, transfer, received, checkout. Pharmacist: accept, refuse, price, cancel. */
@RestController
public class OrderController {

    private final OrderService orders;
    private final OrderCheckoutService checkout;
    private final ReminderJob jobs;

    public OrderController(OrderService orders, OrderCheckoutService checkout, ReminderJob jobs) {
        this.orders = orders;
        this.checkout = checkout;
        this.jobs = jobs;
    }

    /** {@code {forMemberId?, deliveryMethod: DELIVERY|PICKUP, deliveryAddress?, note?, items: [{drugId, quantity}]}} */
    @PostMapping("/api/v1/orders")
    public JsonNode create(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) Map<String, Object> body) {
        return orders.create(jwt.getSubject(), body);
    }

    /**
     * DFOI-472 (migration 155): {@code status} = comma-separated statuses (+ {@code GONE} for a pharmacist),
     * {@code limit} 1–100, {@code before} = {@code next} of the previous page. Returns {@code {items, next}}.
     */
    @GetMapping("/api/v1/orders")
    public JsonNode list(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "USER") String role,
                         @RequestParam(required = false) String status,
                         @RequestParam(required = false) Integer limit,
                         @RequestParam(required = false) String before) {
        return orders.list(jwt.getSubject(), role, status, limit, before);
    }

    @GetMapping("/api/v1/orders/{id}")
    public JsonNode detail(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return orders.detail(jwt.getSubject(), id);
    }

    @PostMapping("/api/v1/orders/{id}/cancel")
    public JsonNode cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                           @RequestBody(required = false) Map<String, Object> body) {
        return orders.cancel(jwt.getSubject(), id, reason(body));
    }

    @PostMapping("/api/v1/orders/{id}/transfer")
    public JsonNode transfer(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return orders.transfer(jwt.getSubject(), id);
    }

    @PostMapping("/api/v1/orders/{id}/received")
    public JsonNode received(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return orders.received(jwt.getSubject(), id);
    }

    @PostMapping("/api/v1/orders/{id}/delivery-issue")
    public JsonNode reportDeliveryIssue(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                                        @RequestBody(required = false) Map<String, Object> body) {
        return orders.deliveryIssue(jwt.getSubject(), id, "REPORT", reason(body));
    }

    @PostMapping("/api/v1/orders/{id}/accept")
    public JsonNode accept(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return orders.accept(jwt.getSubject(), id);
    }

    @PostMapping("/api/v1/orders/{id}/refuse")
    public JsonNode refuse(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                           @RequestBody(required = false) Map<String, Object> body) {
        return orders.refuse(jwt.getSubject(), id, reason(body));
    }

    /** {@code {items: [{id, unitPriceVnd?, available?}], deliveryFeeVnd?}} */
    @PostMapping("/api/v1/orders/{id}/price")
    public JsonNode price(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                          @RequestBody(required = false) Map<String, Object> body) {
        return orders.price(jwt.getSubject(), id, body);
    }

    /** DFOI-464 {@code {drugId, quantity?, note?}}: the pharmacist offers a substitute for one line. */
    @PostMapping("/api/v1/orders/{id}/items/{itemId}/substitute")
    public JsonNode proposeSubstitute(@AuthenticationPrincipal Jwt jwt, @PathVariable String id, @PathVariable String itemId,
                                      @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> args = new HashMap<>(body == null ? Map.of() : body);
        args.put("itemId", itemId);
        return orders.proposeSubstitute(jwt.getSubject(), id, args);
    }

    /** DFOI-464 {@code {accept: true|false}}: the customer answers it. */
    @PostMapping("/api/v1/orders/{id}/items/{itemId}/substitute/answer")
    public JsonNode answerSubstitute(@AuthenticationPrincipal Jwt jwt, @PathVariable String id, @PathVariable String itemId,
                                     @RequestBody(required = false) Map<String, Object> body) {
        Object accept = body == null ? null : body.get("accept");
        return orders.answerSubstitute(jwt.getSubject(), id, itemId, accept instanceof Boolean b ? b : null);
    }

    /** {@code {gateway: VNPAY|MOMO|PAYOS}} → {paymentId, amount, checkoutUrl, qrCode}. The app never sends an amount. */
    @PostMapping("/api/v1/orders/{id}/checkout")
    public Map<String, Object> checkout(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                                        @RequestBody(required = false) Map<String, Object> body,
                                        HttpServletRequest request) {
        Object gateway = body == null ? null : body.get("gateway");
        return checkout.checkout(jwt.getSubject(), id, gateway instanceof String g ? g : null,
                PaymentController.clientIp(request));
    }

    /** pg_cron every minute (migration 133). Unauthenticated in SecurityConfig like the other /jobs/*. */
    @PostMapping("/jobs/orders/routing")
    public ResponseEntity<?> routing(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!jobs.cronAuthorised(secret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorised"));
        }
        return ResponseEntity.ok(JobRun.run("orders-routing", orders::timeouts));
    }

    private static String reason(Map<String, Object> body) {
        Object v = body == null ? null : body.get("reason");
        return v instanceof String s ? s : null;
    }
}
