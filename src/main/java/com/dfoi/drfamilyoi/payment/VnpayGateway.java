package com.dfoi.drfamilyoi.payment;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * VNPay 2.1.0: a signed redirect URL, a GET IPN, and {@code querydr}. Amounts travel x100;
 * dates are yyyyMMddHHmmss in GMT+7.
 */
public final class VnpayGateway implements PaymentGateway {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(VN);
    static final Duration EXPIRES = Duration.ofMinutes(15);
    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {};

    private final PaymentProperties props;
    private final RestClient http;
    private final VnpayVerifier verifier = new VnpayVerifier();

    public VnpayGateway(PaymentProperties props, RestClient http) {
        this.props = props;
        this.http = http;
    }

    @Override
    public String code() {
        return "VNPAY";
    }

    @Override
    public boolean configured() {
        return PaymentProperties.set(props.vnpayTmnCode(), props.vnpayHashSecret());
    }

    @Override
    public Checkout checkout(Order o) {
        Map<String, String> p = new TreeMap<>();
        p.put("vnp_Version", "2.1.0");
        p.put("vnp_Command", "pay");
        p.put("vnp_TmnCode", props.vnpayTmnCode());
        p.put("vnp_Amount", Long.toString(o.amount() * 100));
        p.put("vnp_CurrCode", "VND");
        p.put("vnp_TxnRef", o.reference());
        p.put("vnp_OrderInfo", "Thanh toan goi DrFamilyOi " + o.reference());   // no diacritics, per VNPay
        p.put("vnp_OrderType", "other");
        p.put("vnp_Locale", "vn");
        p.put("vnp_ReturnUrl", props.publicBaseUrl() + "/payments/return");
        p.put("vnp_IpAddr", o.clientIp());
        p.put("vnp_CreateDate", STAMP.format(o.createdAt()));
        p.put("vnp_ExpireDate", STAMP.format(o.createdAt().plus(EXPIRES)));
        // The same string VnpayVerifier signs: sorted, k=URLEncoder(v), joined with &.
        String query = p.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        String hash = Hmac.hex("HmacSHA512", props.vnpayHashSecret(), query);
        return new Checkout(props.vnpayPayUrl() + "?" + query + "&vnp_SecureHash=" + hash, null);
    }

    @Override
    public Callback verify(Map<String, String> query, Map<String, Object> body) {
        return verifier.verify(query, body, props.vnpayHashSecret());
    }

    @Override
    public Callback query(Order o) {
        String requestId = UUID.randomUUID().toString().replace("-", "");
        String now = STAMP.format(Instant.now());
        String txnDate = STAMP.format(o.createdAt());   // must be the vnp_CreateDate sent at checkout
        String info = "Kiem tra " + o.reference();
        String data = String.join("|", requestId, "2.1.0", "querydr", props.vnpayTmnCode(), o.reference(),
                txnDate, now, o.clientIp(), info);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("vnp_RequestId", requestId);
        body.put("vnp_Version", "2.1.0");
        body.put("vnp_Command", "querydr");
        body.put("vnp_TmnCode", props.vnpayTmnCode());
        body.put("vnp_TxnRef", o.reference());
        body.put("vnp_OrderInfo", info);
        body.put("vnp_TransactionDate", txnDate);
        body.put("vnp_CreateDate", now);
        body.put("vnp_IpAddr", o.clientIp());
        body.put("vnp_SecureHash", Hmac.hex("HmacSHA512", props.vnpayHashSecret(), data));

        // ponytail: the response's own vnp_SecureHash is not checked; this is our own call to VNPay over TLS.
        Map<String, Object> r = http.post().uri(props.vnpayApiUrl())
                .contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().body(JSON);
        String code = text(r, "vnp_ResponseCode");
        if ("91".equals(code)) {   // VNPay has no such transaction: the user never submitted the payment form
            return new Callback(o.reference(), o.amount(), "", Callback.Outcome.PENDING);
        }
        if (!"00".equals(code)) throw new IllegalStateException("vnpay querydr " + code);
        Callback.Outcome outcome = switch (text(r, "vnp_TransactionStatus")) {
            case "00" -> Callback.Outcome.PAID;
            case "01" -> Callback.Outcome.PENDING;
            default -> Callback.Outcome.FAILED;
        };
        String amount = text(r, "vnp_Amount");
        return new Callback(o.reference(), amount.isEmpty() ? o.amount() : Long.parseLong(amount) / 100,
                text(r, "vnp_TransactionNo"), outcome);
    }

    @Override
    public ResponseEntity<?> acknowledge(Ack ack) {
        String[] answer = switch (ack) {
            case OK -> new String[]{"00", "Confirm Success"};
            case ALREADY_CONFIRMED -> new String[]{"02", "Order already confirmed"};
            case UNKNOWN_ORDER -> new String[]{"01", "Order not found"};
            case BAD_AMOUNT -> new String[]{"04", "Invalid amount"};
            case BAD_SIGNATURE -> new String[]{"97", "Invalid signature"};
            case ERROR -> new String[]{"99", "Unknown error"};
        };
        return ResponseEntity.ok(Map.of("RspCode", answer[0], "Message", answer[1]));
    }

    private static String text(Map<String, Object> m, String key) {
        Object v = m == null ? null : m.get(key);
        return v == null ? "" : v.toString();
    }
}
