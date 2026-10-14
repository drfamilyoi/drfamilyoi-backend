package com.dfoi.drfamilyoi.payment;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * PayOS (api-merchant.payos.vn), live: a payment link with a VietQR code, a signed JSON
 * webhook, and {@code GET /v2/payment-requests/{orderCode}}. Also covers DFOI-254 (VietQR):
 * PayOS issues the VietQR and is the confirmation source.
 */
public final class PayosGateway implements PaymentGateway {

    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {};

    private final PaymentProperties props;
    private final RestClient http;
    private final PayosVerifier verifier = new PayosVerifier();

    public PayosGateway(PaymentProperties props, RestClient http) {
        this.props = props;
        this.http = http;
    }

    @Override
    public String code() {
        return "PAYOS";
    }

    @Override
    public boolean configured() {
        return PaymentProperties.set(props.payosClientId(), props.payosApiKey(), props.payosChecksumKey());
    }

    @Override
    public Checkout checkout(Order o) {
        // ponytail: the transfer note is the reference ("DFOI123"). Banks not linked through PayOS keep
        // only 9 characters, which holds while order codes stay under 100000.
        String description = o.reference();
        String returnUrl = props.publicBaseUrl() + "/payments/return";
        String cancelUrl = returnUrl + "?cancel=1";
        String raw = "amount=" + o.amount() + "&cancelUrl=" + cancelUrl + "&description=" + description
                + "&orderCode=" + o.orderCode() + "&returnUrl=" + returnUrl;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("orderCode", o.orderCode());
        body.put("amount", o.amount());
        body.put("description", description);
        body.put("cancelUrl", cancelUrl);
        body.put("returnUrl", returnUrl);
        body.put("expiredAt", Instant.now().plus(VnpayGateway.EXPIRES).getEpochSecond());
        body.put("signature", Hmac.hex("HmacSHA256", props.payosChecksumKey(), raw));

        Map<String, Object> r = http.post().uri(props.payosApiUrl() + "/v2/payment-requests")
                .header("x-client-id", props.payosClientId())
                .header("x-api-key", props.payosApiKey())
                .contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().body(JSON);
        if (!"00".equals(text(r, "code")) || !(r.get("data") instanceof Map<?, ?> data)) {
            throw new IllegalStateException("payos create " + text(r, "code") + " " + text(r, "desc"));
        }
        return new Checkout(text(data, "checkoutUrl"), text(data, "qrCode"));
    }

    @Override
    public Callback verify(Map<String, String> query, Map<String, Object> body) {
        return verifier.verify(query, body, props.payosChecksumKey());
    }

    @Override
    public Callback query(Order o) {
        // ponytail: the response's own signature is not checked; this is our own call to PayOS over TLS.
        Map<String, Object> r = http.get().uri(props.payosApiUrl() + "/v2/payment-requests/" + o.orderCode())
                .header("x-client-id", props.payosClientId())
                .header("x-api-key", props.payosApiKey())
                .retrieve().body(JSON);
        if (!"00".equals(text(r, "code")) || !(r.get("data") instanceof Map<?, ?> data)) {
            throw new IllegalStateException("payos query " + text(r, "code") + " " + text(r, "desc"));
        }
        String status = text(data, "status");
        Callback.Outcome outcome = switch (status) {
            case "PAID" -> Callback.Outcome.PAID;
            case "CANCELLED" -> Callback.Outcome.CANCELLED;
            case "EXPIRED" -> Callback.Outcome.FAILED;
            default -> Callback.Outcome.PENDING;   // PENDING, PROCESSING, UNDERPAID
        };
        String paid = text(data, outcome == Callback.Outcome.PAID ? "amountPaid" : "amount");
        String txn = data.get("transactions") instanceof List<?> list && !list.isEmpty()
                && list.get(0) instanceof Map<?, ?> first ? text(first, "reference") : text(data, "id");
        return new Callback(o.reference(), paid.isEmpty() ? o.amount() : Long.parseLong(paid), txn, outcome);
    }

    /** PayOS only wants a 2xx. Its dashboard's test call (orderCode 123) lands here too and must get one. */
    @Override
    public ResponseEntity<?> acknowledge(Ack ack) {
        return switch (ack) {
            // The dashboard's "confirm webhook" test call (sample data, VQRIO123) does not carry a signature
            // our checksum key verifies, and PayOS refuses the URL unless it gets a 2xx. Nothing is settled.
            case BAD_SIGNATURE -> ResponseEntity.ok(Map.of("success", false));
            case ERROR -> ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("success", false));
            default -> ResponseEntity.ok(Map.of("success", true));
        };
    }

    private static String text(Map<?, ?> m, String key) {
        Object v = m == null ? null : m.get(key);
        return v == null ? "" : v.toString();
    }
}
