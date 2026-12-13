package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.service.BookingService;
import com.dfoi.drfamilyoi.service.ConsultationNotificationService;
import com.dfoi.drfamilyoi.service.PlanCallService;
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
    // DFOI-373: GOLD is sold again; prices and periods are migration 096's.
    private static final Set<String> PACKAGES = Set.of("FAMILY", "GOLD");
    private static final Set<String> PERIODS = Set.of("MONTHLY", "YEARLY");
    /** DFOI-385: plan rank, same order as subscription_packages.sort (FREE < FAMILY < GOLD). */
    private static final Map<String, Integer> RANK = Map.of("FREE", 1, "FAMILY", 2, "GOLD", 3);
    private static final Map<String, String> NAMES = Map.of("FAMILY", "Gia đình là số 1", "GOLD", "Sức khỏe là Vàng");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(VnpayGateway.VN);
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm dd/MM").withZone(VnpayGateway.VN);
    static final Duration QUERY_AFTER = Duration.ofSeconds(10);
    static final Duration QUERY_EVERY = Duration.ofSeconds(15);
    // ponytail: a payment left PENDING past a day is no longer asked about; VNPay's own page expires after 15 min.
    static final Duration RECONCILE_WINDOW = Duration.ofHours(24);
    static final Duration ABANDONED_AFTER = Duration.ofHours(2);
    // A consultation checkout holds a slot / a pharmacist's attention; unpaid after 15 min it is closed.
    static final Duration CONSULTATION_ABANDONED_AFTER = Duration.ofMinutes(15);
    // Written by reconcile when it closes an unpaid payment; also how it finds the ones to ask about again.
    static final String NEVER_PAID = "expired: never paid at the gateway";
    // DFOI-331: written when the patient leaves a consultation's payment screen; reconcile asks again about these too.
    static final String LEFT_UNPAID = "cancelled: patient left the payment screen";
    public static final String CHECKOUT_IN_PROGRESS = "checkout in progress";
    public static final String CHANNEL = "payments";
    public static final String TYPE = "SUBSCRIPTION_ACTIVATED";
    public static final String CONSULTATION_PAID = "CONSULTATION_PAID";
    public static final String CONSULTATION_EXPIRED = "CONSULTATION_PAYMENT_EXPIRED";

    private final SupabaseClients supabase;
    private final Gateways gateways;
    private final PaymentProperties props;
    private final FcmClient fcm;
    private final ConsultationNotificationService consultations;
    private final BookingService bookings;
    private final PaymentNotices notices;
    private PlanCallService planCalls;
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

    @org.springframework.beans.factory.annotation.Autowired
    void setPlanCalls(PlanCallService planCalls) {
        this.planCalls = planCalls;
    }

    /** {@code POST /subscriptions/checkout}: a PENDING payment and where to pay it. No period = MONTHLY. */
    public Map<String, Object> checkout(String userId, String pkg, String gatewayCode, String period, String clientIp) {
        if (pkg == null || !PACKAGES.contains(pkg)) throw HttpError.badRequest("package must be FAMILY or GOLD");
        String term = period == null ? "MONTHLY" : period;
        if (!PERIODS.contains(term)) throw HttpError.badRequest("period must be MONTHLY or YEARLY");
        PaymentGateway gateway = gateways.get(gatewayCode)
                .orElseThrow(() -> HttpError.badRequest("gateway must be VNPAY, MOMO or PAYOS"));
        if (!gateway.configured()) throw new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "gateway not available");
        // DFOI-385: only renew the same plan or upgrade; a lower plan waits until the current one ends.
        // Migration 116 refuses the same thing inside create_subscription_payment.
        if (RANK.get(pkg) < RANK.getOrDefault(activePackage(userId), 1)) {
            throw new HttpError(HttpStatus.CONFLICT, LOWER_PLAN);
        }

        Map<String, Object> args = new LinkedHashMap<>();
        args.put("p_user", userId);
        args.put("p_package", pkg);
        args.put("p_gateway", gateway.code());
        args.put("p_charge_vnd", gateway.code().equals("PAYOS") && props.payosTestDivisor() != null
                ? price(pkg, term) / props.payosTestDivisor() : null);
        args.put("p_period", term);
        JsonNode row;
        try {
            row = rpc("create_subscription_payment", args).get(0);
        } catch (PostgrestException e) {
            String reason = String.valueOf(e.getMessage());
            // DFOI-385 (migration 116, kept by 114): race with a payment that just activated a higher plan.
            // Checked first: it is also a "conflict:" and must not be reported as a checkout in progress.
            if (reason.contains(LOWER_PLAN)) throw new HttpError(HttpStatus.CONFLICT, LOWER_PLAN);
            // DFOI-398 (migration 114): one open subscription checkout per account. The app reads its own PENDING row
            // and offers to wait or to cancel it through POST /payments/{id}/cancel.
            if (reason.startsWith("conflict:"))
                throw new HttpError(HttpStatus.CONFLICT, CHECKOUT_IN_PROGRESS);
            throw e;
        }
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
        out.put("period", term);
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
        out.put("planRequestId", str(pay, "plan_request_id"));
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
     * {@code POST /payments/{id}/cancel} (DFOI-331): the patient left a consultation's payment screen before it
     * was paid. Closing it now releases a booking's slot hold instead of waiting for reconcile's 15 minutes.
     * DFOI-398: also a subscription checkout left open on another device, so a new one can start (114). The
     * gateway is asked first, so a payment made a moment ago is confirmed rather than cancelled; one that still
     * succeeds later is refunded as LATE_PAYMENT, and reconcile asks again about it like a {@link #NEVER_PAID}.
     * Answers like {@link #status}; a payment no longer PENDING is left as it is.
     */
    public Map<String, Object> cancel(String userId, String paymentId) {
        if (!UUID_TEXT.matcher(paymentId).matches()) throw HttpError.badRequest("invalid payment id");
        JsonNode pay = payment("id", paymentId, userId);
        if (pay == null) throw new HttpError(HttpStatus.NOT_FOUND, "payment not found");
        if ("PENDING".equals(pay.path("status").asString(""))) {
            PaymentGateway gateway = gateways.get(str(pay, "gateway")).orElse(null);
            Callback reported = null;
            if (gateway != null && gateway.configured()) {
                try {
                    reported = gateway.query(order(pay, "127.0.0.1"));
                } catch (RuntimeException e) {
                    // Unknown is treated as unpaid: a success that lands anyway is refunded as LATE_PAYMENT.
                    log.warn("[payments/cancel] {} query failed: {}", gateway.code(), e.getMessage());
                }
            }
            if (reported != null && reported.outcome() != Callback.Outcome.PENDING) settle(reported);
            else rpc("fail_payment", Map.of("p_reference", str(pay, "reference"), "p_status", "CANCELLED",
                    "p_reason", LEFT_UNPAID));
        }
        return status(userId, paymentId);
    }

    /**
     * {@code /jobs/payments/reconcile} (pg_cron): ask the gateway about every open payment of the last day.
     * The status poll above only runs while the app's waiting screen is open, and the IPN can be missing
     * (sandbox registration, Render asleep) — without this a payment completed after the user left that
     * screen stays PENDING for good. A payment still unpaid after {@link #ABANDONED_AFTER} (a consultation:
     * {@link #CONSULTATION_ABANDONED_AFTER}) is closed as CANCELLED; confirm_payment still accepts a late
     * success for it (a consultation is then refunded as LATE_PAYMENT). The patient of a consultation closed
     * that way is told the request was never sent (DFOI-331): they left the app without paying.
     *
     * A payment closed that way, or by the user leaving it unpaid ({@link #cancel}), can still be paid on the
     * gateway's page, and without the IPN nothing would notice: so each run also asks again about those of the
     * last day ({@code latePaid}). A late consultation is refunded; a late subscription still activates its
     * period (DFOI-398: cancelling a checkout on one device never loses a payment made on the other).
     */
    public Map<String, Object> reconcile() {
        Instant now = Instant.now();
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/payments")
                        .queryParam("select", "id,patient_id,reference,order_code,amount,status,purpose,package,gateway,created_at")
                        .queryParam("status", "eq.PENDING")
                        // DFOI-494: no lower bound — a PENDING row older than the window used to be skipped for good.
                        .queryParam("order", "created_at")
                        .queryParam("limit", "200")
                        .build())
                .retrieve().body(JsonNode.class);
        int checked = 0, paid = 0, failed = 0, expired = 0, pending = 0, errors = 0;
        String lastError = null;
        for (JsonNode pay : rows == null ? List.<JsonNode>of() : rows) {
            PaymentGateway gateway = gateways.get(str(pay, "gateway")).orElse(null);
            Instant created = OffsetDateTime.parse(pay.path("created_at").asString()).toInstant();
            if (gateway == null || !gateway.configured() || created.plus(QUERY_AFTER).isAfter(now)) continue;
            String ref = pay.path("reference").asString("");
            Duration abandonedAfter = "CONSULTATION".equals(str(pay, "purpose"))
                    ? CONSULTATION_ABANDONED_AFTER : ABANDONED_AFTER;
            // DFOI-494: past the window the gateway page expired long ago — close without asking (and without a
            // push about a checkout from days ago). A late success still settles through confirm_payment.
            if (created.plus(RECONCILE_WINDOW).isBefore(now)) {
                try {
                    if (closeAbandoned(pay, ref, false)) expired++;
                } catch (RuntimeException e) {
                    log.warn("[payments/reconcile] {} close failed: {}", ref, e.getMessage());
                    errors++;
                }
                continue;
            }
            checked++;
            try {
                Callback c = gateway.query(order(pay, "127.0.0.1"));
                log.info("[payments/reconcile] {} {} -> {}", gateway.code(), ref, c.outcome());
                if (c.outcome() == Callback.Outcome.PENDING) {
                    if (created.plus(abandonedAfter).isAfter(now)) {
                        pending++;
                        continue;
                    }
                    closeAbandoned(pay, ref, true);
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
                lastError = gateway.code() + " " + ref + ": " + e.getMessage();
                // DFOI-494: the VNPay query has failed on every run, which left every unpaid VNPay checkout
                // PENDING forever. Past the abandon time the gateway page has expired, so close it anyway.
                if (created.plus(abandonedAfter).isBefore(now)) {
                    try {
                        closeAbandoned(pay, ref, true);
                        expired++;
                    } catch (RuntimeException closeError) {
                        log.warn("[payments/reconcile] {} close failed: {}", ref, closeError.getMessage());
                    }
                }
            }
        }
        int latePaid = 0;
        JsonNode closed = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/payments")
                        .queryParam("select", "id,patient_id,reference,order_code,amount,status,purpose,package,gateway,created_at")
                        .queryParam("status", "eq.CANCELLED")
                        .queryParam("failure_reason", "in.(\"" + NEVER_PAID + "\",\"" + LEFT_UNPAID + "\")")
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
        // Shows up in net._http_response of the cron, so a failing gateway is visible without Render's logs.
        out.put("lastError", lastError);
        return out;
    }

    /**
     * Closes an unpaid checkout as CANCELLED {@link #NEVER_PAID}. Only the patient of a consultation that this call
     * really closed (fail_payment answers CANCELLED, not a status a callback set first) is told, when {@code notify}.
     */
    private boolean closeAbandoned(JsonNode pay, String ref, boolean notify) {
        JsonNode closedAs = rpc("fail_payment", Map.of("p_reference", ref, "p_status", "CANCELLED", "p_reason", NEVER_PAID));
        boolean closed = closedAs != null && "CANCELLED".equals(closedAs.asString(""));
        if (notify && closed && "CONSULTATION".equals(str(pay, "purpose")))
            notifyExpired(str(pay, "patient_id"), str(pay, "id"));
        return closed;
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
        } else if ("ORDER".equals(str(result, "purpose"))) {
            // 133 (DFOI-458): the pharmacy may now deliver. A late second payment is refunded silently (outbox tells the user).
            if (!result.hasNonNull("refundReason")) notifyOrderPaid(result);
        } else {
            try {
                String session = str(result, "sessionId");
                String booking = str(result, "bookingId");
                String request = str(result, "planRequestId");
                // Instant request: the pharmacist's new-request push, as the old direct create sent it.
                if (session != null) consultations.trySession(UUID.fromString(session));
                else if (booking != null && result.hasNonNull("notify")) bookings.notifyRequested(result.get("notify"), booking);
                else if (request != null) {
                    if (result.path("quickOffer").asBoolean(false) && planCalls != null) {
                        planCalls.claimAndPushQuickOffer(request);
                    } else {
                        notifyQuickMatch(result.path("pharmacistTokens"), request);
                    }
                }
            } catch (RuntimeException e) {
                log.warn("[payments/notify] consultation: {}", e.toString());
            }
            // A confirm that ended in a refund is told by the outbox's PAYMENT_REFUNDED instead.
            if (!result.hasNonNull("refundReason")) notifyPaid(result);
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
            String token = tokenOf(user);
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

    private void notifyOrderPaid(JsonNode result) {
        String order = result.path("orderId").asString("");
        // ponytail: one inbox row per pharmacist device here; route through OrderService.send if a pharmacist complains about duplicates.
        for (JsonNode t : result.path("pharmacistTokens")) {
            String token = t.asString("");
            if (token.isBlank()) continue;
            try {
                fcm.send(new Notification(token, "Đơn thuốc đã thanh toán",
                        "Đơn " + result.path("orderCode").asString("") + " đã được thanh toán. Hãy giao hàng cho khách.",
                        Map.of("type", "ORDER_PAID", "orderId", order, "role", "PHARMACIST", "recipientId", result.path("pharmacistId").asString("")), com.dfoi.drfamilyoi.service.OrderService.CHANNEL));
            } catch (RuntimeException e) {
                log.warn("[payments/notify] order: {}", e.getMessage());
            }
        }
    }

    /**
     * DFOI-331: the patient learns the request went out even when they closed the app after paying. Instant:
     * the request is with the pharmacist now; booking: it waits for the pharmacist to confirm.
     */
    /**
     * Migration 130: a paid quick match is open. Every on-duty pharmacist's device gets the plan-call request push
     * (same type, so tapping it opens p15); the first to accept takes the payment.
     */
    private void notifyQuickMatch(JsonNode tokens, String requestId) {
        for (JsonNode t : tokens) {
            String token = t.asString("");
            if (token.isBlank()) continue;
            try {
                fcm.send(new Notification(token, "Yêu cầu tư vấn ngay",
                        "Có người đã thanh toán và cần tư vấn ngay. Ai nhận trước sẽ tư vấn.",
                        Map.of("type", PlanCallService.REQUEST, "requestId", requestId),
                        ConsultationNotificationService.CHANNEL));
            } catch (RuntimeException e) {
                // The request is open either way; p15 polls.
                log.warn("[payments/notify] quick match: {}", e.toString());
            }
        }
    }

    private void notifyPaid(JsonNode result) {
        String paymentId = result.path("paymentId").asString("");
        String session = str(result, "sessionId");
        String booking = str(result, "bookingId");
        String request = str(result, "planRequestId");
        if (session == null && booking == null && request == null) return;
        try {
            String token = tokenOf(result.path("patientId").asString(""));
            if (token.isBlank()) return;
            JsonNode pays = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/payments").queryParam("select", "amount")
                            .queryParam("id", "eq." + paymentId).build())
                    .retrieve().body(JsonNode.class);
            long amount = pays != null && pays.size() == 1 ? pays.get(0).path("amount").asLong() : 0;
            String body;
            if (session != null) {
                JsonNode users = supabase.asAdmin().get()
                        .uri(u -> u.path("/rest/v1/users").queryParam("select", "full_name")
                                .queryParam("id", "eq." + result.path("pharmacistId").asString("")).build())
                        .retrieve().body(JsonNode.class);
                String name = users != null && users.size() == 1 ? users.get(0).path("full_name").asString("") : "";
                body = "Yêu cầu tư vấn đã gửi tới dược sĩ" + (name.isBlank() ? "" : " " + name) + ".";
            } else if (request != null) {
                body = "Đang tìm dược sĩ đang trực cho bạn. Không ai nhận thì tiền được hoàn tự động.";
            } else {
                String startsAt = result.path("notify").path("startsAt").asString("");
                body = "Lịch hẹn" + (startsAt.isBlank() ? "" : " " + HOUR.format(OffsetDateTime.parse(startsAt)))
                        + " đã gửi, chờ dược sĩ xác nhận.";
            }
            Map<String, String> data = new LinkedHashMap<>();
            data.put("type", CONSULTATION_PAID);
            data.put("paymentId", paymentId);
            if (session != null) data.put("sessionId", session);
            else if (request != null) data.put("planRequestId", request);
            else data.put("bookingId", booking);
            fcm.send(new Notification(token, amount > 0 ? "Đã thanh toán " + PayoutService.vnd(amount) : "Đã thanh toán",
                    body, data, CHANNEL));
        } catch (RuntimeException e) {
            // The request exists either way; the app's waiting screen and S31/S51 show it.
            log.warn("[payments/notify] paid: {}", e.toString());
        }
    }

    /** DFOI-331: reconcile closed a consultation the patient never paid (they left before paying). */
    private void notifyExpired(String user, String paymentId) {
        try {
            String token = tokenOf(user);
            if (token.isBlank()) return;
            fcm.send(new Notification(token, "Thanh toán chưa hoàn tất",
                    "Yêu cầu tư vấn chưa được gửi tới dược sĩ. Nếu tiền đã bị trừ, hệ thống sẽ hoàn tự động.",
                    Map.of("type", CONSULTATION_EXPIRED, "paymentId", paymentId), CHANNEL));
        } catch (RuntimeException e) {
            log.warn("[payments/notify] expired: {}", e.toString());
        }
    }

    private String tokenOf(String user) {
        JsonNode users = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/users").queryParam("select", "fcm_token")
                        .queryParam("id", "eq." + user).build())
                .retrieve().body(JsonNode.class);
        return users != null && users.size() == 1 ? users.get(0).path("fcm_token").asString("") : "";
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
                                    + "purpose,session_id,booking_id,refund_reason,refunded_at,plan_request_id")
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
    private long price(String pkg, String period) {
        JsonNode rows = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/subscription_packages").queryParam("select", "price_vnd,yearly_price_vnd")
                        .queryParam("code", "eq." + pkg).build())
                .retrieve().body(JsonNode.class);
        if (rows == null || rows.size() != 1) throw new IllegalStateException("no price for " + pkg);
        JsonNode price = rows.get(0).path("YEARLY".equals(period) ? "yearly_price_vnd" : "price_vnd");
        if (!price.isNumber()) throw HttpError.badRequest("package not sold yearly");
        return price.asLong();
    }

    static final String LOWER_PLAN = "lower plan than active";

    /** The user's own active plan ({@code active_package}, 060/073): FREE when none. */
    private String activePackage(String userId) {
        JsonNode r = rpc("active_package", Map.of("p_user", userId));
        return r == null || r.isNull() ? "FREE" : r.asString("FREE");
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
