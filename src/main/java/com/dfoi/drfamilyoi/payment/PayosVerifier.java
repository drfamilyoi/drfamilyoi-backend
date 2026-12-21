package com.dfoi.drfamilyoi.payment;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * PayOS's webhook is a JSON POST whose {@code data} object is signed: its keys sorted
 * alphabetically, joined as {@code k=v} with {@code &}, null as empty, HMAC-SHA256 with the
 * checksum key. Our reference is {@code DFOI<orderCode>} (migration 060).
 */
public final class PayosVerifier implements GatewayVerifier {

    @Override
    public Callback verify(Map<String, String> query, Map<String, Object> body, String secret) {
        String received = text(body.get("signature"));
        if (!(body.get("data") instanceof Map<?, ?> data) || received.isEmpty()) {
            throw new InvalidCallbackException("payos: no data or signature");
        }
        if (!Hmac.sameSignature(Hmac.hex("HmacSHA256", secret, signedString(data)), received)) {
            throw new InvalidCallbackException("payos: bad signature");
        }
        String orderCode = text(data.get("orderCode"));
        long amount;
        try {
            amount = Long.parseLong(text(data.get("amount")));
        } catch (NumberFormatException e) {
            throw new InvalidCallbackException("payos: missing orderCode or amount");
        }
        if (orderCode.isEmpty()) throw new InvalidCallbackException("payos: missing orderCode or amount");
        // PayOS only calls back for money received; "00" is that.
        Callback.Outcome outcome = "00".equals(text(data.get("code"))) ? Callback.Outcome.PAID : Callback.Outcome.FAILED;
        return new Callback("DFOI" + orderCode, amount, text(data.get("reference")), outcome);
    }

    static String signedString(Map<?, ?> data) {
        return new TreeMap<>(data.entrySet().stream()
                        .collect(Collectors.toMap(e -> e.getKey().toString(), e -> value(e.getValue()))))
                .entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("&"));
    }

    private static String value(Object v) {
        // ponytail: a payment webhook's data is flat (PayOS's own sample); nested values only appear in payouts.
        if (v instanceof Map<?, ?> || v instanceof List<?>) throw new InvalidCallbackException("payos: nested data");
        String s = v == null ? "" : v.toString();
        return s.equals("null") || s.equals("undefined") ? "" : s;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }
}
