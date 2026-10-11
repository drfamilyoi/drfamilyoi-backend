package com.dfoi.drfamilyoi.payment;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Gateway secrets. Prices are not here: they live in the {@code subscription_packages}
 * table (Flutter repo, migration 060), so the client never sends an amount.
 *
 * @param vnpayHashSecret VNPay's HMAC secret; that gateway's webhook is 503 without it.
 * @param momoSecretKey   MoMo's HMAC secret; likewise.
 * @param momoAccessKey   not a secret, but part of MoMo's signed string.
 */
@ConfigurationProperties(prefix = "payments")
public record PaymentProperties(
        String vnpayHashSecret,
        String momoSecretKey,
        String momoAccessKey) {
}
