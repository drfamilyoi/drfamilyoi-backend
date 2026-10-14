package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * DFOI-51: subscription checkout, gateway callbacks and the app's status poll.
 *
 * Every money decision is a migration-060 function, called as {@code service_role}:
 * {@code create_subscription_payment} prices the package, {@code activate_subscription}
 * checks the amount and is idempotent, {@code fail_payment} only moves a PENDING row. This
 * class only decides which gateway to ask and when. A subscription activates from a verified
 * callback or from our own status query, never from the URL the user returns on.
 */
@Service
public class SubscriptionService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionService.class);
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Set<String> PACKAGES = Set.of("FAMILY", "GOLD");
    private static final Map<String, String> NAMES = Map.of("FAMILY", "Gia đình", "GOLD", "Gold Health");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(VnpayGateway.VN);
    static final Duration QUERY_AFTER = Duration.ofSeconds(10);
    static final Duration QUERY_EVERY = Duration.ofSeconds(15);
    // ponytail: a payment left PENDING past a day is no longer asked about; VNPay's own page expires after 15 min.
    static final Duration RECONCILE_WINDOW = Duration.ofHours(24);
    static final Duration ABANDONED_AFTER = Duration.ofHours(2);
    public static final String CHANNEL = "payments";
    public static final String TYPE = "SUBSCRIPTION_ACTIVATED";

    private final SupabaseClients supabase;
    private final Gateways gateways;
    private final PaymentProperties props;
    private final FcmClient fcm;
    // ponytail: per-instance memory of the last status query per payment; a restart only means one early query.
    private final Map<String, Instant> lastQuery = new ConcurrentHashMap<>();

    public SubscriptionService(SupabaseClients supabase, Gateways gateways, PaymentProperties props, FcmClient fcm) {
        this.supabase = supabase;
        this.gateways = gateways;
        this.props = props;
        this.fcm = fcm;
    }

    /** {@code POST /subscriptions/checkout}: a PENDING payment and where to pay it. */
    public Map<String, Object> checkout(String userId, String pkg, String gatewayCode, String clientIp) {
        if (pkg == null || !PACKAGES.contains(pkg)) throw HttpError.badRequest("package must be FAMILY or GOLD");
        PaymentGateway gateway = gateways.get(gatewayCode)
                .orElseThrow(() -> HttpError.badRequest("gateway must be VNPAY, MOMO or PAYOS"));
        if (!gateway.configured()) throw new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "gateway not available");

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("p_user", userId);
        args.put("p_package", pkg);
        args.put("p_gateway", gateway.code());
        args.put("p_charge_vnd", gateway.code().equals("PAYOS") && props.payosTestDivisor() != null
                ? Math.ceilDiv(price(pkg), props.payosTestDivisor()) : null);
        JsonNode row = rpc("create_subscription_payment", args).get(0);
        PaymentGateway.Order order = order(row, clientIp);

        PaymentGateway.Checkout checkout;
        try {
            checkout = gateway.checkout(order);
        } catch (RuntimeException e) {
            log.error("[payments/checkout] {} {}: {}", gateway.code(), order.reference(), e.getMessage());
            failQuietly(order.reference(), "checkout: " + e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "gateway unavailable");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("paymentId", row.path("id").asString(""));
        out.put("reference", order.reference());
        out.put("package", pkg);
        out.put("gateway", gateway.code());
        out.put("amount", order.amount());
        out.put("checkoutUrl", checkout.url());
        out.put("qrCode", checkout.qr());
        return out;
    }

    /** {@code /payments/webhook/{gateway}}: verify, settle, answer in the gateway's own format. */
    public ResponseEntity<?> webhook(String gatewayCode, Map<String, String> query, Map<String, Object> body) {
        PaymentGateway gateway = gateways.get(gatewayCode)
                .orElseThrow(() -> new HttpError(HttpStatus.NOT_FOUND, "unknown gateway"));
        if (!gateway.configured()) throw new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "gateway not available");
        Callback callback;
        try {
            callback = gateway.verify(query, body == null ? Map.of() : body);
        } catch (InvalidCallbackException e) {
            log.warn("[payments/webhook] {} rejected: {}", gateway.code(), e.getMessage());
            return gateway.acknowledge(PaymentGateway.Ack.BAD_SIGNATURE);
        }
        return gateway.acknowledge(settle(callback));
    }

    /** {@code GET /payments/{id}}: the app's pending screen. Asks the gateway itself when the callback is late. */
    public Map<String, Object> status(String userId, String paymentId) {
        if (!UUID_TEXT.matcher(paymentId).matches()) throw HttpError.badRequest("invalid payment id");
        JsonNode pay = payment("id", paymentId, userId);
        if (pay == null) throw new HttpError(HttpStatus.NOT_FOUND, "payment not found");

        if ("PENDING".equals(pay.path("status").asString(""))) {
            PaymentGateway gateway = gateways.get(str(pay, "gateway")).orElse(null);
            Instant created = OffsetDateTime.parse(pay.path("created_at").asString()).toInstant();
            Instant now = Instant.now();
            if (gateway != null && gateway.configured() && created.plus(QUERY_AFTER).isBefore(now) && dueForQuery(paymentId, now)) {
                try {
                    settle(gateway.query(order(pay, "127.0.0.1")));
                    pay = payment("id", paymentId, userId);
                } catch (RuntimeException e) {
                    log.warn("[payments/status] {} query failed: {}", gateway.code(), e.getMessage());
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("paymentId", paymentId);
        out.put("status", pay.path("status").asString(""));
        out.put("package", str(pay, "package"));
        out.put("gateway", str(pay, "gateway"));
        out.put("amount", pay.path("amount").asLong());
        out.put("reference", str(pay, "reference"));
        if ("PAID".equals(pay.path("status").asString(""))) {
            JsonNode sub = subscriptionOf(paymentId);
            out.put("startsAt", sub == null ? null : str(sub, "starts_at"));
            out.put("endsAt", sub == null ? null : str(sub, "ends_at"));
        }
        return out;
    }

    /**
     * {@code /jobs/payments/reconcile} (pg_cron): ask the gateway about every open payment of the last day.
     * The status poll above only runs while the app's waiting screen is open, and the IPN can be missing
     * (sandbox registration, Render asleep) — without this a payment completed after the user left that
     * screen stays PENDING for good. A payment still unpaid after {@link #ABANDONED_AFTER} is closed as
     * CANCELLED; activate_subscription still accepts a late success for it.
     */
    public Map<String, Object> reconcile() {
        Instant now = Instant.now();
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/payments")
                        .queryParam("select", "id,patient_id,reference,order_code,amount,status,package,gateway,created_at")
                        .queryParam("status", "eq.PENDING")
                        .queryParam("package", "not.is.null")
                        .queryParam("created_at", "gte." + now.minus(RECONCILE_WINDOW))
                        .queryParam("order", "created_at")
                        .build())
                .retrieve().body(JsonNode.class);
        int checked = 0, paid = 0, failed = 0, expired = 0, pending = 0, errors = 0;
        for (JsonNode pay : rows == null ? List.<JsonNode>of() : rows) {
            PaymentGateway gateway = gateways.get(str(pay, "gateway")).orElse(null);
            Instant created = OffsetDateTime.parse(pay.path("created_at").asString()).toInstant();
            if (gateway == null || !gateway.configured() || created.plus(QUERY_AFTER).isAfter(now)) continue;
            String ref = pay.path("reference").asString("");
            checked++;
            try {
                Callback c = gateway.query(order(pay, "127.0.0.1"));
                log.info("[payments/reconcile] {} {} -> {}", gateway.code(), ref, c.outcome());
                if (c.outcome() == Callback.Outcome.PENDING) {
                    if (created.plus(ABANDONED_AFTER).isAfter(now)) {
                        pending++;
                        continue;
                    }
                    rpc("fail_payment", Map.of("p_reference", ref, "p_status", "CANCELLED",
                            "p_reason", "expired: never paid at the gateway"));
                    expired++;
                    continue;
                }
                PaymentGateway.Ack ack = settle(c);
                if (ack != PaymentGateway.Ack.OK && ack != PaymentGateway.Ack.ALREADY_CONFIRMED) errors++;
                else if (c.outcome() == Callback.Outcome.PAID) paid++;
                else failed++;
            } catch (RuntimeException e) {
                log.warn("[payments/reconcile] {} {} query failed: {}", gateway.code(), ref, e.getMessage());
                errors++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checked", checked);
        out.put("paid", paid);
        out.put("failed", failed);
        out.put("expired", expired);
        out.put("pending", pending);
        out.put("errors", errors);
        return out;
    }

    /** One verified gateway report, whichever way it arrived. */
    PaymentGateway.Ack settle(Callback c) {
        switch (c.outcome()) {
            case PENDING:
                return PaymentGateway.Ack.OK;
            case FAILED:
            case CANCELLED:
                try {
                    rpc("fail_payment", Map.of("p_reference", c.ref(), "p_status", c.outcome().name(),
                            "p_reason", "gateway reported " + c.outcome()));
                    return PaymentGateway.Ack.OK;
                } catch (PostgrestException e) {
                    return refused(c, e);
                }
            default:
                break;
        }
        JsonNode pay = payment("reference", c.ref(), null);
        if (pay == null) return PaymentGateway.Ack.UNKNOWN_ORDER;
        if ("PAID".equals(pay.path("status").asString(""))) return PaymentGateway.Ack.ALREADY_CONFIRMED;
        try {
            rpc("activate_subscription", Map.of("p_reference", c.ref(), "p_amount", c.amount(), "p_gateway_txn", c.txnId()));
        } catch (PostgrestException e) {
            return refused(c, e);
        }
        notifyActivated(pay);
        return PaymentGateway.Ack.OK;
    }

    private PaymentGateway.Ack refused(Callback c, PostgrestException e) {
        String message = e.getMessage() == null ? "" : e.getMessage();
        if (message.contains("payment not found")) return PaymentGateway.Ack.UNKNOWN_ORDER;
        if (message.contains("amount mismatch")) {
            log.error("[payments] {} amount mismatch: {}", c.ref(), message);
            return PaymentGateway.Ack.BAD_AMOUNT;
        }
        log.error("[payments] {} settle failed: {} {}", c.ref(), e.getCode(), message);
        return PaymentGateway.Ack.ERROR;
    }

    private void notifyActivated(JsonNode pay) {
        try {
            String user = pay.path("patient_id").asString("");
            JsonNode users = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users").queryParam("select", "fcm_token")
                            .queryParam("id", "eq." + user).build())
                    .retrieve().body(JsonNode.class);
            String token = users != null && users.size() == 1 ? users.get(0).path("fcm_token").asString("") : "";
            if (token.isBlank()) return;
            JsonNode sub = subscriptionOf(pay.path("id").asString(""));
            String until = sub == null ? "" : " Hiệu lực đến " + DAY.format(OffsetDateTime.parse(sub.path("ends_at").asString()).toInstant()) + ".";
            String name = NAMES.getOrDefault(pay.path("package").asString(""), "dịch vụ");
            fcm.send(new Notification(token, "Gói " + name + " đã kích hoạt", "Thanh toán thành công." + until,
                    Map.of("type", TYPE, "paymentId", pay.path("id").asString("")), CHANNEL));
        } catch (RuntimeException e) {
            // The subscription is active either way; the app sees it on its next status poll.
            log.warn("[payments/notify] {}", e.getMessage());
        }
    }

    private boolean dueForQuery(String paymentId, Instant now) {
        boolean[] won = {false};
        lastQuery.compute(paymentId, (k, previous) -> {
            if (previous != null && previous.plus(QUERY_EVERY).isAfter(now)) return previous;
            won[0] = true;
            return now;
        });
        // ponytail: O(n) sweep per query; a handful of open payments at a time.
        lastQuery.values().removeIf(t -> t.plus(Duration.ofHours(1)).isBefore(now));
        return won[0];
    }

    private void failQuietly(String reference, String reason) {
        try {
            rpc("fail_payment", Map.of("p_reference", reference, "p_status", "FAILED", "p_reason", reason));
        } catch (RuntimeException e) {
            log.warn("[payments] could not mark {} failed: {}", reference, e.getMessage());
        }
    }

    private static PaymentGateway.Order order(JsonNode row, String clientIp) {
        return new PaymentGateway.Order(
                row.path("reference").asString(""),
                row.path("order_code").asLong(),
                row.path("amount").asLong(),
                OffsetDateTime.parse(row.path("created_at").asString()).toInstant(),
                clientIp);
    }

    /** A payment by one column, optionally only the user's own. {@code service_role}: the payer is checked here. */
    private JsonNode payment(String column, String value, String userId) {
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> {
                    u.path("/rest/v1/payments")
                            .queryParam("select", "id,patient_id,reference,order_code,amount,status,package,gateway,created_at")
                            .queryParam(column, "eq." + value);
                    if (userId != null) u.queryParam("patient_id", "eq." + userId);
                    return u.build();
                })
                .retrieve().body(JsonNode.class);
        return rows != null && rows.size() == 1 ? rows.get(0) : null;
    }

    private JsonNode subscriptionOf(String paymentId) {
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/subscriptions").queryParam("select", "starts_at,ends_at")
                        .queryParam("payment_id", "eq." + paymentId).build())
                .retrieve().body(JsonNode.class);
        return rows != null && rows.size() == 1 ? rows.get(0) : null;
    }

    private static String str(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString();
    }

    /** The package's list price (060); only the PayOS test divisor needs it before checkout. */
    private long price(String pkg) {
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/subscription_packages").queryParam("select", "price_vnd")
                        .queryParam("code", "eq." + pkg).build())
                .retrieve().body(JsonNode.class);
        if (rows == null || rows.size() != 1) throw new IllegalStateException("no price for " + pkg);
        return rows.get(0).path("price_vnd").asLong();
    }

    private JsonNode rpc(String function, Map<String, Object> args) {
        return supabase.asAdmin().post()
                .uri("/rest/v1/rpc/" + function)
                .contentType(MediaType.APPLICATION_JSON)
                .body(args)
                .retrieve().body(JsonNode.class);
    }
}
