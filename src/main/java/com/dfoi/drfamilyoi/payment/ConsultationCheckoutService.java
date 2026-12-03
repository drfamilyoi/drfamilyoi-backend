package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.service.BookingService;
import com.dfoi.drfamilyoi.consultation.ConsultationFailure;
import com.dfoi.drfamilyoi.consultation.ConsultationFees;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * DFOI-308: {@code POST /api/v1/consultations/checkout}. {@code create_consultation_payment} (082) prices the
 * consultation, checks the pharmacist, the slot and the open-bookings limit, and holds a booking's slot for
 * 5 minutes; this class only validates the input, opens the gateway's checkout and maps the RPC's
 * {@code {code, httpStatus, message}} envelope to a {@link ConsultationFailure}. Settlement is
 * {@link SubscriptionService#settle} like every payment.
 */
@Service
public class ConsultationCheckoutService {

    private static final Logger log = LoggerFactory.getLogger(ConsultationCheckoutService.class);
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final SupabaseClients supabase;
    private final Gateways gateways;
    private final PaymentProperties props;
    private final ConsultationFees fees;
    private BookingService bookings;

    public ConsultationCheckoutService(SupabaseClients supabase, Gateways gateways, PaymentProperties props,
                                       ConsultationFees fees) {
        this.supabase = supabase;
        this.gateways = gateways;
        this.props = props;
        this.fees = fees;
    }

    /** DFOI-491: a booking checkout holds (or fails to hold) a slot, so cached {@code /slots} answers are dropped. */
    @Autowired(required = false)
    void setBookings(BookingService bookings) {
        this.bookings = bookings;
    }

    /** The {@code data} of the 201: the PENDING payment and where to pay it. */
    public Map<String, Object> checkout(Jwt jwt, Map<String, Object> body, String clientIp) {
        if (jwt == null || jwt.getSubject() == null || !UUID_TEXT.matcher(jwt.getSubject()).matches())
            throw new ConsultationFailure(401, 1101, "unauthenticated");
        String pharmacistId = text(body, "pharmacistId");
        Long version = ConsultationRpc.optionalPriceVersion(body == null ? null : body.get("priceVersion"));
        String attempt = text(body, "attemptId");
        if (attempt != null && !UUID_TEXT.matcher(attempt).matches()) throw invalid("invalid attemptId");
        // Forwarded exactly as /slots returned it; parsed only to refuse garbage before the database.
        String startsAt = text(body, "startsAt");
        boolean quick = startsAt == null && body != null && Boolean.TRUE.equals(body.get("quick"));
        String previousQuickSearchId = text(body, "previousQuickSearchId");
        if (previousQuickSearchId != null &&
                (!quick || version == null || !UUID_TEXT.matcher(previousQuickSearchId).matches())) {
            throw invalid("previousQuickSearchId requires a quoted instant quick search");
        }
        // Migration 130: no pharmacistId = paid quick match (instant only) — every on-duty pharmacist sees the
        // request once it is paid, the first to accept takes the payment. A booking still needs its pharmacist.
        if (pharmacistId == null ? startsAt != null : !UUID_TEXT.matcher(pharmacistId).matches())
            throw invalid("canonical UUID required");
        if (version != null && pharmacistId == null) throw invalid("pharmacistId required for a quote");
        String topic = text(body, "topic");
        if (topic == null || topic.isEmpty() || length(topic) > 200) throw invalid("topic required, at most 200 characters");
        String note = text(body, "requestNote");
        if (note != null && length(note) > 2000) throw invalid("request note at most 2000 characters");
        if (startsAt != null) {
            try { OffsetDateTime.parse(startsAt); }
            catch (DateTimeParseException e) { throw invalid("invalid startsAt"); }
        }
        PaymentGateway gateway = gateways.get(text(body, "gateway"))
                .orElseThrow(() -> invalid("gateway must be VNPAY, MOMO or PAYOS"));
        if (!gateway.configured()) throw new ConsultationFailure(503, 4201, "gateway not available");

        Map<String, Object> args = new LinkedHashMap<>();
        args.put(version == null ? "p_user" : "p_actor", jwt.getSubject());
        args.put("p_pharmacist", pharmacistId);
        args.put("p_topic", topic);
        args.put("p_note", note == null || note.isEmpty() ? null : note);
        args.put("p_starts_at", startsAt);
        args.put("p_gateway", gateway.code());
        if (version == null) {
            args.put("p_charge_vnd", testCharge(jwt, gateway, pharmacistId));
        } else {
            args.put("p_version", version);
            args.put("p_test_divisor", props.payosTestDivisor());
            args.put("p_auto_voice", Boolean.TRUE.equals(body.get("autoVoice")));
            args.put("p_attempt", attempt);
            // (168, DFOI-492) "Tư vấn ngay" paid for: the request moves on to pharmacists at or below this price.
            if (previousQuickSearchId != null) {
                args.remove("p_starts_at");
                args.put("p_previous", previousQuickSearchId);
            } else if (quick) {
                args.put("p_quick", true);
            }
        }
        JsonNode data;
        try {
            String function = previousQuickSearchId != null ? "continue_quoted_consultation_payment"
                    : version == null ? "create_consultation_payment" : "create_quoted_consultation_payment";
            data = consultRpc(function, args);
        } finally {
            if (startsAt != null && bookings != null) bookings.slotsChanged();
        }

        // ponytail: the RPC answers camelCase; order() reads a payments row, so hand it one.
        // Built inside the try: the row is already committed, so a malformed one must fail it too.
        String reference = data.path("reference").asString("");
        PaymentGateway.Order order;
        PaymentGateway.Checkout checkout;
        try {
            ObjectNode row = JsonNodeFactory.instance.objectNode();
            row.put("reference", reference);
            row.put("order_code", data.path("orderCode").asLong());
            row.put("amount", data.path("amount").asLong());
            row.put("created_at", data.path("createdAt").asString(""));
            order = SubscriptionService.order(row, clientIp);
            JsonNode cached = data.path("checkout");
            checkout = cached.isObject()
                    ? new PaymentGateway.Checkout(cached.path("url").asString(""), cached.path("qrCode").asString(null))
                    : gateway.checkout(order);
        } catch (RuntimeException e) {
            log.error("[consultations/checkout] {} {}: {}", gateway.code(), reference, e.getMessage());
            SubscriptionService.failQuietly(supabase, reference, "checkout: " + e.getMessage());
            throw new ConsultationFailure(502, 4202, "gateway unavailable");
        }
        if (attempt != null && version != null && !data.path("checkout").isObject()) {
            try {
                supabase.asAdmin().post().uri("/rest/v1/rpc/remember_quoted_checkout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(ConsultationRpc.args("p_payment", data.path("paymentId").asString(""),
                                "p_url", checkout.url(), "p_qr", checkout.qr())).retrieve().toBodilessEntity();
            } catch (RuntimeException e) {
                log.warn("[consultations/checkout] could not store checkout response for {}", reference);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("paymentId", data.path("paymentId").asString(""));
        out.put("reference", order.reference());
        out.put("amount", order.amount());
        out.put("fee", data.get("fee"));
        JsonNode hold = data.get("holdExpiresAt");
        out.put("holdExpiresAt", hold == null || hold.isNull() ? null : hold.asString());
        out.put("gateway", gateway.code());
        out.put("checkoutUrl", checkout.url());
        out.put("qrCode", checkout.qr());
        return out;
    }

    /**
     * PayOS has no sandbox, so in test mode it charges the fee over {@code payosTestDivisor} (as
     * subscriptions do). ponytail: this extra consultation_fees call exists only for that test mode; a
     * pharmacist without a price gets null here and the RPC answers 4009 itself.
     */
    private Long testCharge(Jwt jwt, PaymentGateway gateway, String pharmacistId) {
        if (!gateway.code().equals("PAYOS") || props.payosTestDivisor() == null) return null;
        if (pharmacistId == null) {
            long price = quote(jwt, null).path("feeVnd").asLong();
            return price == 0 ? null : Math.max(1, price / props.payosTestDivisor());
        }
        JsonNode fee = fees.of(List.of(pharmacistId)).get(pharmacistId.toLowerCase());
        return fee == null ? null : fee.path("feeVnd").asLong() / props.payosTestDivisor();
    }

    public JsonNode quote(Jwt jwt, String pharmacistId) {
        String actor = quoteActor(jwt);
        if (pharmacistId != null && !UUID_TEXT.matcher(pharmacistId).matches()) {
            throw invalid("canonical UUID required");
        }
        return consultRpc("consultation_price_quote",
                ConsultationRpc.args("p_actor", actor, "p_pharmacist", pharmacistId));
    }

    public JsonNode paidFallbackQuote(Jwt jwt, String previousQuickSearchId) {
        String actor = quoteActor(jwt);
        if (previousQuickSearchId == null) {
            return consultRpc("consultation_paid_fallback_quote", Map.of("p_actor", actor));
        }
        if (!UUID_TEXT.matcher(previousQuickSearchId).matches()) throw invalid("invalid previousQuickSearchId");
        return consultRpc("consultation_paid_fallback_quote",
                Map.of("p_actor", actor, "p_previous", previousQuickSearchId));
    }

    private static String quoteActor(Jwt jwt) {
        if (jwt == null || jwt.getSubject() == null || !UUID_TEXT.matcher(jwt.getSubject()).matches()) {
            throw new ConsultationFailure(401, 1101, "unauthenticated");
        }
        return jwt.getSubject();
    }

    private JsonNode consultRpc(String function, Map<String, Object> args) {
        JsonNode result;
        try {
            result = supabase.asAdmin().post().uri("/rest/v1/rpc/" + function)
                    .contentType(MediaType.APPLICATION_JSON).body(args)
                    .retrieve().body(JsonNode.class);
        } catch (RuntimeException e) {
            log.error("[consultations/checkout] {}: {}", function, e.getMessage());
            throw new ConsultationFailure(502, 4008, "consultation service unavailable");
        }
        if (result == null || !result.has("code")) throw new ConsultationFailure(502, 4008, "consultation service unavailable");
        int code = result.path("code").asInt();
        if (code != 0) throw new ConsultationFailure(result.path("httpStatus").asInt(502), code,
                result.path("message").asString("checkout failed"), result.get("data"));
        return result.path("data");
    }

    /** A string field, stripped; absent → null; any other JSON type is refused. */
    private static String text(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        if (v == null) return null;
        if (!(v instanceof String s)) throw invalid("invalid " + key);
        return s.strip();
    }

    private static int length(String s) { return s.codePointCount(0, s.length()); }

    private static ConsultationFailure invalid(String message) { return new ConsultationFailure(400, 4001, message); }
}
