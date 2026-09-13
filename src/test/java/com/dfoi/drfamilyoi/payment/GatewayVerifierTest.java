package com.dfoi.drfamilyoi.payment;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The HMAC is the only thing standing between a real payment and a forged
 * one, so it gets a real test — signatures computed here with the same
 * primitive, then tampered with. No mocks, no fixtures; every gateway callback
 * in this file is built by hand from the documented signing string.
 */
public class GatewayVerifierTest {

    public static final String VNPAY_SECRET = "vnpay-test-secret";
    public static final String MOMO_SECRET = "momo-test-secret";
    public static final String MOMO_ACCESS_KEY = "F8BBA842ECF85";
    public static final String PAYMENT_ID = "6c8f1d4e-6b2a-4a1e-9f3c-2b7d5e8a1c04";

    final VnpayVerifier vnpay = new VnpayVerifier();
    final MomoVerifier momo = new MomoVerifier(MOMO_ACCESS_KEY);

    // ---- VNPay -------------------------------------------------------------

    public static Map<String, String> vnpayCallback(Map<String, String> overrides) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("vnp_Amount", "5000000"); // 50,000 VND in VNPay's hundredths
        query.put("vnp_BankCode", "NCB");
        query.put("vnp_OrderInfo", "Thanh toan tu van");
        query.put("vnp_ResponseCode", "00");
        query.put("vnp_TransactionNo", "14229999");
        query.put("vnp_TransactionStatus", "00");
        query.put("vnp_TxnRef", PAYMENT_ID);
        query.putAll(overrides);
        String signed = new TreeMap<>(query).entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        query.put("vnp_SecureHash", Hmac.hex("HmacSHA512", VNPAY_SECRET, signed));
        return query;
    }

    @Test
    void vnpayCorrectlySignedSuccessIsAcceptedInVnd() {
        Callback out = vnpay.verify(vnpayCallback(Map.of()), Map.of(), VNPAY_SECRET);
        assertEquals(new Callback(PAYMENT_ID, 50000, "14229999", true), out);
    }

    @Test
    void vnpayTamperingWithTheAmountInvalidatesTheSignature() {
        Map<String, String> query = vnpayCallback(Map.of());
        query.put("vnp_Amount", "100"); // pay 1 VND for a 50,000 VND consultation
        var e = assertThrows(InvalidCallbackException.class, () -> vnpay.verify(query, Map.of(), VNPAY_SECRET));
        assertEquals("vnpay: bad signature", e.getMessage());
    }

    @Test
    void vnpaySignatureFromTheWrongSecretIsRejected() {
        var e = assertThrows(InvalidCallbackException.class,
                () -> vnpay.verify(vnpayCallback(Map.of()), Map.of(), "not-the-secret"));
        assertEquals("vnpay: bad signature", e.getMessage());
    }

    @Test
    void vnpayMissingHashIsRejectedRatherThanTreatedAsUnsigned() {
        Map<String, String> query = vnpayCallback(Map.of());
        query.remove("vnp_SecureHash");
        var e = assertThrows(InvalidCallbackException.class, () -> vnpay.verify(query, Map.of(), VNPAY_SECRET));
        assertEquals("vnpay: no vnp_SecureHash", e.getMessage());
    }

    @Test
    void vnpayDeclinedTransactionVerifiesButIsNotPaid() {
        Map<String, String> query = vnpayCallback(Map.of("vnp_ResponseCode", "24", "vnp_TransactionStatus", "02"));
        assertFalse(vnpay.verify(query, Map.of(), VNPAY_SECRET).paid());
    }

    // ---- MoMo --------------------------------------------------------------

    public static Map<String, Object> momoCallback(Map<String, Object> overrides) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("partnerCode", "MOMOTEST");
        body.put("orderId", PAYMENT_ID);
        body.put("requestId", PAYMENT_ID);
        body.put("amount", 50000);
        body.put("orderInfo", "Thanh toan tu van");
        body.put("orderType", "momo_wallet");
        body.put("transId", 2147483647);
        body.put("resultCode", 0);
        body.put("message", "Successful.");
        body.put("payType", "qr");
        body.put("responseTime", 1757548800000L);
        body.put("extraData", "");
        body.putAll(overrides);
        String[] fields = {"accessKey", "amount", "extraData", "message", "orderId", "orderInfo", "orderType",
                "partnerCode", "payType", "requestId", "responseTime", "resultCode", "transId"};
        StringBuilder signed = new StringBuilder();
        for (String f : fields) {
            if (!signed.isEmpty()) signed.append('&');
            Object v = f.equals("accessKey") ? MOMO_ACCESS_KEY : body.get(f);
            signed.append(f).append('=').append(v == null ? "" : v);
        }
        body.put("signature", Hmac.hex("HmacSHA256", MOMO_SECRET, signed.toString()));
        return body;
    }

    @Test
    void momoCorrectlySignedSuccessIsAccepted() {
        Callback out = momo.verify(Map.of(), momoCallback(Map.of()), MOMO_SECRET);
        assertEquals(new Callback(PAYMENT_ID, 50000, "2147483647", true), out);
    }

    @Test
    void momoTamperingWithTheAmountInvalidatesTheSignature() {
        Map<String, Object> body = momoCallback(Map.of());
        body.put("amount", 1);
        var e = assertThrows(InvalidCallbackException.class, () -> momo.verify(Map.of(), body, MOMO_SECRET));
        assertEquals("momo: bad signature", e.getMessage());
    }

    @Test
    void momoWrongAccessKeyInvalidatesTheSignature() {
        // The access key is part of the signed string even though it is not in the body.
        MomoVerifier other = new MomoVerifier("some-other-key");
        assertThrows(InvalidCallbackException.class, () -> other.verify(Map.of(), momoCallback(Map.of()), MOMO_SECRET));
    }

    @Test
    void momoResultCodeOtherThanZeroVerifiesButIsNotPaid() {
        Map<String, Object> body = momoCallback(Map.of("resultCode", 1006, "message", "User denied"));
        assertFalse(momo.verify(Map.of(), body, MOMO_SECRET).paid());
    }

    @Test
    void momoUnsignedCallbackIsRejected() {
        Map<String, Object> body = momoCallback(Map.of());
        body.remove("signature");
        var e = assertThrows(InvalidCallbackException.class, () -> momo.verify(Map.of(), body, MOMO_SECRET));
        assertEquals("momo: no signature", e.getMessage());
    }

    // ---- SQL refusals ------------------------------------------------------

    @Test
    void withdrawalErrorsMapToTheRightStatus() {
        assertEquals(HttpStatus.CONFLICT, PaymentService.classifyWithdrawalError("insufficient balance"));
        assertEquals(HttpStatus.FORBIDDEN, PaymentService.classifyWithdrawalError("not a pharmacist"));
        assertEquals(HttpStatus.BAD_REQUEST, PaymentService.classifyWithdrawalError("amount must be positive"));
        assertEquals(HttpStatus.BAD_GATEWAY, PaymentService.classifyWithdrawalError("connection reset"));
    }
}
