package com.dfoi.drfamilyoi.payment;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * VNPay's IPN is a GET with everything in the query string. The signature
 * covers every {@code vnp_*} parameter except the two hash fields, sorted by
 * key, joined as {@code k=v} with values encoded by {@link URLEncoder} — which
 * is what VNPay's own reference implementation uses, so spaces become '+'.
 */
public final class VnpayVerifier implements GatewayVerifier {

    @Override
    public Callback verify(Map<String, String> query, Map<String, Object> body, String secret) {
        String received = query.getOrDefault("vnp_SecureHash", "");
        if (received.isEmpty()) throw new InvalidCallbackException("vnpay: no vnp_SecureHash");

        String signed = new TreeMap<>(query).entrySet().stream()
                .filter(e -> e.getKey().startsWith("vnp_")
                        && !e.getKey().equals("vnp_SecureHash")
                        && !e.getKey().equals("vnp_SecureHashType"))
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));

        if (!Hmac.sameSignature(Hmac.hex("HmacSHA512", secret, signed), received)) {
            throw new InvalidCallbackException("vnpay: bad signature");
        }

        String ref = query.getOrDefault("vnp_TxnRef", "");
        // VNPay talks in VND x 100. Getting this wrong means every amount check
        // fails (or, worse, passes against the wrong figure).
        long amount;
        try {
            amount = Long.parseLong(query.getOrDefault("vnp_Amount", "")) / 100;
        } catch (NumberFormatException e) {
            throw new InvalidCallbackException("vnpay: missing ref or amount");
        }
        if (ref.isEmpty()) throw new InvalidCallbackException("vnpay: missing ref or amount");

        // "00" in both fields is the only combination that means money moved; "24" is the user cancelling.
        String code = query.get("vnp_ResponseCode");
        Callback.Outcome outcome = "00".equals(code) && "00".equals(query.get("vnp_TransactionStatus"))
                ? Callback.Outcome.PAID
                : "24".equals(code) ? Callback.Outcome.CANCELLED : Callback.Outcome.FAILED;
        return new Callback(ref, amount, query.getOrDefault("vnp_TransactionNo", ""), outcome);
    }
}
