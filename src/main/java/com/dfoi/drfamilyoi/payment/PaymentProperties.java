package com.dfoi.drfamilyoi.payment;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param consultationPriceVnd what one consultation costs. 30,000 VND, set 2026-09-11.
 *                             The pharmacist receives 70%; the commission is applied
 *                             in {@code settle_payment} (migrations/009), not here, so
 *                             the payment row always records what the patient paid.
 *                             An env var because the schema has no price column yet.
 *                             What must never happen is taking it from the client.
 * @param vnpayHashSecret      VNPay's HMAC secret; that gateway's webhook is 503 without it.
 * @param momoSecretKey        MoMo's HMAC secret; likewise.
 * @param momoAccessKey        not a secret, but part of MoMo's signed string.
 */
@ConfigurationProperties(prefix = "payments")
public record PaymentProperties(
        @DefaultValue("30000") long consultationPriceVnd,
        String vnpayHashSecret,
        String momoSecretKey,
        String momoAccessKey) {
}
