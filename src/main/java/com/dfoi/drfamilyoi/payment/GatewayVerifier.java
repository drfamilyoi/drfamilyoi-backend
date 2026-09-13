package com.dfoi.drfamilyoi.payment;

import java.util.Map;

/**
 * Verifies one gateway's callback. This is the trust boundary for money: the
 * only thing separating a real "payment succeeded" from someone POSTing that
 * same JSON by hand is the HMAC checked here. Pure — no network, no database —
 * so it can be tested against known-good signatures, which is exactly what
 * {@code GatewayVerifierTest} does.
 *
 * Two gateways because the payment screen (S38) offers both MoMo and VNPay QR.
 * Adding a third means adding one class and one map entry in {@link Gateways};
 * it does not mean inventing a plugin system.
 */
public interface GatewayVerifier {

    /**
     * @param query the request's query string, as VNPay's IPN uses it
     * @param body  the request's JSON body, as MoMo's IPN uses it (never null)
     * @throws InvalidCallbackException when the signature is missing or wrong
     */
    Callback verify(Map<String, String> query, Map<String, Object> body, String secret);
}
