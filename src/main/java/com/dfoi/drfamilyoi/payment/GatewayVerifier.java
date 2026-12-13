package com.dfoi.drfamilyoi.payment;

import java.util.Map;

/**
 * Verifies one gateway's callback. This is the trust boundary for money: the
 * only thing separating a real "payment succeeded" from someone POSTing that
 * same JSON by hand is the HMAC checked here. Pure — no network, no database —
 * so it can be tested against known-good signatures, which is exactly what
 * {@code GatewayVerifierTest} does.
 *
 * One per gateway (VNPay, MoMo, PayOS), wrapped by that gateway's
 * {@link PaymentGateway} adapter.
 */
public interface GatewayVerifier {

    /**
     * @param query the request's query string, as VNPay's IPN uses it
     * @param body  the request's JSON body, as MoMo's IPN uses it (never null)
     * @throws InvalidCallbackException when the signature is missing or wrong
     */
    Callback verify(Map<String, String> query, Map<String, Object> body, String secret);
}
