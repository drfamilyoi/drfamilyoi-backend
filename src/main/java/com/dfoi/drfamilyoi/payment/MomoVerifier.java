package com.dfoi.drfamilyoi.payment;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * MoMo's IPN is a JSON POST. The signature covers a fixed field list in a fixed
 * order — not sorted, not whatever the body happens to contain — so the string
 * is spelled out rather than derived.
 */
public final class MomoVerifier implements GatewayVerifier {

    private static final List<String> FIELDS = List.of(
            "accessKey", "amount", "extraData", "message", "orderId", "orderInfo", "orderType",
            "partnerCode", "payType", "requestId", "responseTime", "resultCode", "transId");

    /** Not a secret, but part of the signed string and absent from the callback body. */
    private final String accessKey;

    public MomoVerifier(String accessKey) {
        this.accessKey = accessKey == null ? "" : accessKey;
    }

    @Override
    public Callback verify(Map<String, String> query, Map<String, Object> body, String secret) {
        String received = text(body.get("signature"));
        if (received.isEmpty()) throw new InvalidCallbackException("momo: no signature");

        String signed = FIELDS.stream()
                .map(f -> f + "=" + (f.equals("accessKey") ? accessKey : text(body.get(f))))
                .collect(Collectors.joining("&"));

        if (!Hmac.sameSignature(Hmac.hex("HmacSHA256", secret, signed), received)) {
            throw new InvalidCallbackException("momo: bad signature");
        }

        String ref = text(body.get("orderId"));
        long amount;
        try {
            amount = Long.parseLong(text(body.get("amount")));
        } catch (NumberFormatException e) {
            throw new InvalidCallbackException("momo: missing orderId or amount");
        }
        if (ref.isEmpty()) throw new InvalidCallbackException("momo: missing orderId or amount");

        return new Callback(ref, amount, text(body.get("transId")), "0".equals(text(body.get("resultCode"))));
    }

    /** JSON numbers arrive as Integer/Long; MoMo signs their plain decimal form. Null signs as empty. */
    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }
}
