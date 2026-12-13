package com.dfoi.drfamilyoi.payment;

import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.Map;

/**
 * One payment gateway (DFOI-51): open a checkout, verify its callback, ask it for a payment's
 * status, and answer its callback in the shape it expects. {@link SubscriptionService} never
 * knows which gateway it is talking to.
 */
public interface PaymentGateway {

    /** {@code payments.gateway}; lower-cased, the webhook path. */
    String code();

    boolean configured();

    Checkout checkout(Order order);

    /** @throws InvalidCallbackException when the signature is missing or wrong */
    Callback verify(Map<String, String> query, Map<String, Object> body);

    /** Server-side status query: what settles a payment whose callback never arrived. */
    Callback query(Order order);

    ResponseEntity<?> acknowledge(Ack ack);

    /** A row of {@code payments} in the gateway's terms. {@code amount} is what to charge, in VND. */
    record Order(String reference, long orderCode, long amount, Instant createdAt, String clientIp) {
    }

    /** Where to send the user: a checkout URL, and for PayOS also the VietQR payload. */
    record Checkout(String url, String qr) {
    }

    /** How a callback was handled; each gateway spells the answer its own way. */
    enum Ack { OK, ALREADY_CONFIRMED, UNKNOWN_ORDER, BAD_AMOUNT, BAD_SIGNATURE, ERROR }
}
