package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.service.BookingService;
import com.dfoi.drfamilyoi.service.ConsultationNotificationService;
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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * DFOI-51: subscription checkout. DFOI-308: gateway callbacks, the app's status poll and the
 * reconcile job for every payment, subscription or prepaid consultation.
 *
 * Every money decision is a migration function, called as {@code service_role}:
 * {@code create_subscription_payment} (060) prices the package, {@code confirm_payment} (082)
 * checks the amount, is idempotent and does what the payment was for (activate the plan, or
 * create the consultation request/booking, or refund it when that is no longer possible),
 * {@code fail_payment} only moves a PENDING row. This class only decides which gateway to ask
 * and when, and sends the pushes. A payment confirms from a verified callback or from our own
 * status query, never from the URL the user returns on.
 *
 * ponytail: still named SubscriptionService though it settles consultations too; renaming would churn
 * every caller and test for no behaviour.
 */
@Service
public class SubscriptionService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionService.class);
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    // DFOI-308: GOLD is no longer sold; its name stays for the push of a late GOLD callback.
    private static final Set<String> PACKAGES = Set.of("FAMILY");
    private static final Map<String, String> NAMES = Map.of("FAMILY", "Gia đình", "GOLD", "Gold Health");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(VnpayGateway.VN);
    static final Duration QUERY_AFTER = Duration.ofSeconds(10);
    static final Duration QUERY_EVERY = Duration.ofSeconds(15);
    // ponytail: a payment left PENDING past a day is no longer asked about; VNPay's own page expires after 15 min.
    static final Duration RECONCILE_WINDOW = Duration.ofHours(24);
    static final Duration ABANDONED_AFTER = Duration.ofHours(2);
    // A consultation checkout holds a slot / a pharmacist's attention; unpaid after 15 min it is closed.
    static final Duration CONSULTATION_ABANDONED_AFTER = Duration.ofMinutes(15);
    // Written by reconcile when it closes an unpaid payment; also how it finds the ones to ask about again.
    static final String NEVER_PAID = "expired: never paid at the gateway";
    public static final String CHANNEL = "payments";
    public static final String TYPE = "SUBSCRIPTION_ACTIVATED";

    private final SupabaseClients supabase;
    private final Gateways gateways;
    private final PaymentProperties props;
    private final FcmClient fcm;
    private final ConsultationNotificationService consultations;
    private final BookingService bookings;
    private final PaymentNotices notices;
    // ponytail: per-instance memory of the last status query per payment; a restart only means one early query.
    private final Map<String, Instant> lastQuery = new ConcurrentHashMap<>();

    public SubscriptionService(SupabaseClients supabase, Gateways gateways, PaymentProperties props, FcmClient fcm,
                               ConsultationNotificationService consultations, BookingService bookings,
                               PaymentNotices notices) {
        this.supabase = supabase;
        this.gateways = gateways;
        this.props = props;
        this.fcm = fcm;
        this.consultations = consultations;
        this.bookings = bookings;
        this.notices = notices;
    }

    /** {@code POST /subscriptions/checkout}: a PENDING payment and where to pay it. */
    public Map<String, Object> checkout(String userId, String pkg, String gatewayCode, String clientIp) {
        if (pkg == null || !PACKAGES.contains(pkg)) throw HttpError.badRequest("package must be FAMILY");
        PaymentGateway gateway = gateways.get(gatewayCode)
                .orElseThrow(() -> HttpError.badRequest("gateway must be VNPAY, MOMO or PAYOS"));
        if (!gateway.configured()) throw new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "gateway not available");

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("p_user", userId);
        args.put("p_package", pkg);
        args.put("p_gateway", gateway.code());
        args.put("p_charge_vnd", gateway.code().equals("PAYOS") && props.payosTestDivisor() != null
                ? price(pkg) / props.payosTestDivisor() : null);
        JsonNode row = rpc("create_subscription_payment", args).get(0);
        PaymentGateway.Order order = order(row, clientIp);

        PaymentGateway.Checkout checkout;
        try {
            checkout = gateway.checkout(order);
        } catch (RuntimeException e) {
            log.error("[payments/checkout] {} {}: {}", gateway.code(), order.reference(), e.getMessage());
            failQuietly(supabase, order.reference(), "checkout: " + e.getMessage());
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
        out.put("purpose", str(pay, "purpose"));
        out.put("sessionId", str(pay, "session_id"));
        out.put("bookingId", str(pay, "booking_id"));
        out.put("refundReason", str(pay, "refund_reason"));
        out.put("refundedAt", str(pay, "refunded_at"));
        if ("SUBSCRIPTION".equals(str(pay, "purpose")) && "PAID".equals(pay.path("status").asString(""))) {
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
     * screen stays PENDING for good. A payment still unpaid after {@link #ABANDONED_AFTER} (a consultation:
     * {@link #CONSULTATION_ABANDONED_AFTER}) is closed as CANCELLED; confirm_payment still accepts a late
     * success for it (a consultation is then refunded as LATE_PAYMENT).
     *
     * A consultation closed that way after only 15 minutes can still be paid on the gateway's page, and
     * without the IPN nothing would notice: so each run also asks again about those of the last day
     * ({@code latePaid}). A subscription is closed after 2 hours and is not asked about again.
     */
    public Map<String, Object> reconcile() {
        Instant now = Instant.now();
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/payments")
                        .queryParam("select", "id,patient_id,reference,order_code,amount,status,purpose,package,gateway,created_at")
                        .queryParam("status", "eq.PENDING")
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
                    Duration abandoned = "CONSULTATION".equals(str(pay, "purpose"))
                            ? CONSULTATION_ABANDONED_AFTER : ABANDONED_AFTER;
                    if (created.plus(abandoned).isAfter(now)) {
                        pending++;
                        continue;
                    }
                    rpc("fail_payment", Map.of("p_reference", ref, "p_status", "CANCELLED", "p_reason", NEVER_PAID));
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
        int latePaid = 0;
        JsonNode closed = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/payments")
                        .queryParam("select", "id,patient_id,reference,order_code,amount,status,purpose,package,gateway,created_at")
                        .queryParam("status", "eq.CANCELLED")
                        .queryParam("purpose", "eq.CONSULTATION")
                        .queryParam("failure_reason", "eq." + NEVER_PAID)
                        .queryParam("created_at", "gte." + now.minus(RECONCILE_WINDOW))
                        .queryParam("order", "created_at")
                        .build())
                .retrieve().body(JsonNode.class);
        for (JsonNode pay : closed == null ? List.<JsonNode>of() : closed) {
            PaymentGateway gateway = gateways.get(str(pay, "gateway")).orElse(null);
            if (gateway == null || !gateway.configured()) continue;
            String ref = pay.path("reference").asString("");
            try {
                Callback c = gateway.query(order(pay, "127.0.0.1"));
                if (c.outcome() != Callback.Outcome.PAID) continue;
                log.info("[payments/reconcile] {} {} paid after it was closed", gateway.code(), ref);
                // confirm_payment records it PAID and refunds it as LATE_PAYMENT.
                PaymentGateway.Ack ack = settle(c);
                if (ack == PaymentGateway.Ack.OK || ack == PaymentGateway.Ack.ALREADY_CONFIRMED) latePaid++;
                else errors++;
            } catch (RuntimeException e) {
                log.warn("[payments/reconcile] {} {} late query failed: {}", gateway.code(), ref, e.getMessage());
                errors++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checked", checked);
        out.put("paid", paid);
        out.put("failed", failed);
        out.put("expired", expired);
        out.put("pending", pending);
        out.put("latePaid", latePaid);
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
        JsonNode result;
        try {
            // Reports ALREADY_CONFIRMED itself, and raises 'payment not found' / 'amount mismatch'.
            result = rpc("confirm_payment", Map.of("p_reference", c.ref(), "p_amount", c.amount(), "p_gateway_txn", c.txnId()));
        } catch (PostgrestException e) {
            return refused(c, e);
        }
        String outcome = result == null ? "" : result.path("outcome").asString("");
        if (outcome.equals("ALREADY_CONFIRMED")) return PaymentGateway.Ack.ALREADY_CONFIRMED;
        if (!outcome.equals("CONFIRMED")) {
            log.error("[payments] {} confirm_payment answered outcome '{}'", c.ref(), outcome);
            return PaymentGateway.Ack.ERROR;
        }
        notifyConfirmed(result);
        return PaymentGateway.Ack.OK;
    }

    /** The pushes a confirmed payment owes; the payment is already confirmed whatever happens here. */
    private void notifyConfirmed(JsonNode result) {
        if ("SUBSCRIPTION".equals(str(result, "purpose"))) {
            notifyActivated(result.path("patientId").asString(""), result.path("paymentId").asString(""));
        } else {
            try {
                String session = str(result, "sessionId");
                String booking = str(result, "bookingId");
                // Instant request: the pharmacist's new-request push, as the old direct create sent it.
                if (session != null) consultations.trySession(UUID.fromString(session));
                else if (booking != null && result.hasNonNull("notify")) bookings.notifyRequested(result.get("notify"), booking);
            } catch (RuntimeException e) {
                log.warn("[payments/notify] consultation: {}", e.toString());
            }
        }
        // ponytail: drains inside this request until a short or failed batch; a big backlog would stall it, the refunds cron is the backstop.
        notices.drainQuietly(); // a confirm that ended in a refund or a settle wrote outbox rows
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

    private void notifyActivated(String user, String paymentId) {
        try {
            JsonNode users = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users").queryParam("select", "fcm_token")
                            .queryParam("id", "eq." + user).build())
                    .retrieve().body(JsonNode.class);
            String token = users != null && users.size() == 1 ? users.get(0).path("fcm_token").asString("") : "";
            if (token.isBlank()) return;
            JsonNode sub = subscriptionOf(paymentId);
            String until = sub == null ? "" : " Hiệu lực đến " + DAY.format(OffsetDateTime.parse(sub.path("ends_at").asString()).toInstant()) + ".";
            String name = NAMES.getOrDefault(sub == null ? "" : sub.path("package").asString(""), "dịch vụ");
            fcm.send(new Notification(token, "Gói " + name + " đã kích hoạt", "Thanh toán thành công." + until,
                    Map.of("type", TYPE, "paymentId", paymentId), CHANNEL));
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

    /** Closes a checkout the gateway never opened. Shared with ConsultationCheckoutService. */
    static void failQuietly(SupabaseClients supabase, String reference, String reason) {
        try {
            rpc(supabase, "fail_payment", Map.of("p_reference", reference, "p_status", "FAILED", "p_reason", reason));
        } catch (RuntimeException e) {
            log.warn("[payments] could not mark {} failed: {}", reference, e.getMessage());
        }
    }

    /** A {@code payments} row as a gateway order. Shared with ConsultationCheckoutService. */
    static PaymentGateway.Order order(JsonNode row, String clientIp) {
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
                            .queryParam("select", "id,patient_id,reference,order_code,amount,status,package,gateway,created_at,"
                                    + "purpose,session_id,booking_id,refund_reason,refunded_at")
                            .queryParam(column, "eq." + value);
                    if (userId != null) u.queryParam("patient_id", "eq." + userId);
                    return u.build();
                })
                .retrieve().body(JsonNode.class);
        return rows != null && rows.size() == 1 ? rows.get(0) : null;
    }

    private JsonNode subscriptionOf(String paymentId) {
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/subscriptions").queryParam("select", "starts_at,ends_at,package")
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
        return rpc(supabase, function, args);
    }

    private static JsonNode rpc(SupabaseClients supabase, String function, Map<String, Object> args) {
        return supabase.asAdmin().post()
                .uri("/rest/v1/rpc/" + function)
                .contentType(MediaType.APPLICATION_JSON)
                .body(args)
                .retrieve().body(JsonNode.class);
    }
}
