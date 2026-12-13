package com.dfoi.drfamilyoi.payment;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Gateway credentials, all from Render env (see .env.example). Prices are not here: they live
 * in {@code subscription_packages} (Flutter repo, migration 060), so the client never sends an
 * amount. A gateway with a blank key is simply not offered (checkout and webhook answer 503).
 *
 * @param payosTestDivisor when set, PayOS charges the package price divided by this (whole đồng, remainder dropped):
 *                         PayOS has no sandbox, so the demo pays a small real amount. Unset for launch.
 * @param sandboxRefundFail env PAYMENTS_SANDBOX_REFUND_FAIL: every sandbox refund throws, to demo the retry ladder (D5).
 * @param sandboxPayoutFail env PAYOUTS_SANDBOX_FAIL: every sandbox payout transfer throws, to demo the retry ladder (D16).
 */
@ConfigurationProperties(prefix = "payments")
public record PaymentProperties(
        @DefaultValue("https://drfamilyoi-backend.onrender.com") String publicBaseUrl,
        String vnpayTmnCode,
        String vnpayHashSecret,
        @DefaultValue("https://sandbox.vnpayment.vn/paymentv2/vpcpay.html") String vnpayPayUrl,
        @DefaultValue("https://sandbox.vnpayment.vn/merchant_webapi/api/transaction") String vnpayApiUrl,
        String momoPartnerCode,
        String momoAccessKey,
        String momoSecretKey,
        @DefaultValue("https://test-payment.momo.vn") String momoApiUrl,
        String payosClientId,
        String payosApiKey,
        String payosChecksumKey,
        @DefaultValue("https://api-merchant.payos.vn") String payosApiUrl,
        Long payosTestDivisor,
        @DefaultValue("false") boolean sandboxRefundFail,
        @DefaultValue("false") boolean sandboxPayoutFail) {

    static boolean set(String... values) {
        for (String v : values) if (v == null || v.isBlank()) return false;
        return true;
    }
}
