package com.dfoi.drfamilyoi.payment;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * MoMo v2 (test-payment.momo.vn): {@code /v2/gateway/api/create} with {@code payWithMethod}
 * (MoMo wallet, ATM or card on one page), a JSON IPN, and {@code /v2/gateway/api/query}.
 * Every signature is HMAC-SHA256 over a fixed, alphabetical field list.
 */
public final class MomoGateway implements PaymentGateway {

    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {};

    private final PaymentProperties props;
    private final RestClient http;
    private final MomoVerifier verifier;

    public MomoGateway(PaymentProperties props, RestClient http) {
        this.props = props;
        this.http = http;
        this.verifier = new MomoVerifier(props.momoAccessKey());
    }

    @Override
    public String code() {
        return "MOMO";
    }

    @Override
    public boolean configured() {
        return PaymentProperties.set(props.momoPartnerCode(), props.momoAccessKey(), props.momoSecretKey());
    }

    @Override
    public Checkout checkout(Order o) {
        String requestId = o.reference() + "-" + System.currentTimeMillis();
        String orderInfo = "Thanh toan goi DrFamilyOi " + o.reference();
        String redirectUrl = props.publicBaseUrl() + "/payments/return";
        String ipnUrl = props.publicBaseUrl() + "/payments/webhook/momo";
        String requestType = "payWithMethod";
        String raw = "accessKey=" + props.momoAccessKey() + "&amount=" + o.amount() + "&extraData="
                + "&ipnUrl=" + ipnUrl + "&orderId=" + o.reference() + "&orderInfo=" + orderInfo
                + "&partnerCode=" + props.momoPartnerCode() + "&redirectUrl=" + redirectUrl
                + "&requestId=" + requestId + "&requestType=" + requestType;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("partnerCode", props.momoPartnerCode());
        body.put("requestId", requestId);
        body.put("amount", o.amount());
        body.put("orderId", o.reference());
        body.put("orderInfo", orderInfo);
        body.put("redirectUrl", redirectUrl);
        body.put("ipnUrl", ipnUrl);
        body.put("requestType", requestType);
        body.put("extraData", "");
        body.put("lang", "vi");
        body.put("signature", Hmac.hex("HmacSHA256", props.momoSecretKey(), raw));

        Map<String, Object> r = post("/v2/gateway/api/create", body);
        if (!"0".equals(text(r, "resultCode"))) {
            throw new IllegalStateException("momo create " + text(r, "resultCode") + " " + text(r, "message"));
        }
        return new Checkout(text(r, "payUrl"), null);
    }

    @Override
    public Callback verify(Map<String, String> query, Map<String, Object> body) {
        return verifier.verify(query, body, props.momoSecretKey());
    }

    @Override
    public Callback query(Order o) {
        String requestId = o.reference() + "-q" + System.currentTimeMillis();
        String raw = "accessKey=" + props.momoAccessKey() + "&orderId=" + o.reference()
                + "&partnerCode=" + props.momoPartnerCode() + "&requestId=" + requestId;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("partnerCode", props.momoPartnerCode());
        body.put("requestId", requestId);
        body.put("orderId", o.reference());
        body.put("lang", "vi");
        body.put("signature", Hmac.hex("HmacSHA256", props.momoSecretKey(), raw));
        Map<String, Object> r = post("/v2/gateway/api/query", body);
        String amount = text(r, "amount");
        return new Callback(o.reference(), amount.isEmpty() ? o.amount() : Long.parseLong(amount),
                text(r, "transId"), MomoVerifier.outcome(text(r, "resultCode")));
    }

    /** MoMo wants 204 for anything it should not resend; a bad signature is a 400, our failure a 500 (it retries). */
    @Override
    public ResponseEntity<?> acknowledge(Ack ack) {
        return switch (ack) {
            case BAD_SIGNATURE -> ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
            case ERROR -> ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
            default -> ResponseEntity.noContent().build();
        };
    }

    private Map<String, Object> post(String path, Map<String, Object> body) {
        return http.post().uri(props.momoApiUrl() + path)
                .contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().body(JSON);
    }

    private static String text(Map<String, Object> m, String key) {
        Object v = m == null ? null : m.get(key);
        return v == null ? "" : v.toString();
    }
}
