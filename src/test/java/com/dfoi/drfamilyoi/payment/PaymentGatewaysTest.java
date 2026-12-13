package com.dfoi.drfamilyoi.payment;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** The three DFOI-51 adapters against each gateway's documented signing rules. No network. */
class PaymentGatewaysTest {

    static final PaymentProperties PROPS = new PaymentProperties(
            "https://be.example", "TMNCODE1", "vnpay-secret",
            "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html",
            "https://sandbox.vnpayment.vn/merchant_webapi/api/transaction",
            "MOMOPARTNER", "momo-access", "momo-secret", "https://test-payment.momo.vn",
            "payos-client", "payos-api", "payos-checksum", "https://api-merchant.payos.vn", null, false, false);
    // 2026-10-09 12:00:00 in Vietnam.
    static final Instant CREATED = Instant.parse("2026-10-09T05:00:00Z");
    static final PaymentGateway.Order ORDER = new PaymentGateway.Order("DFOI42", 42, 399999, CREATED, "1.2.3.4");

    private static RestClient.Builder builder() {
        return RestClient.builder();
    }

    // ---- PayOS's own published sample (payos.vn/docs, "Kiểm tra dữ liệu với signature") -------------

    static Map<String, Object> payosSample() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderCode", 123);
        data.put("amount", 3000);
        data.put("description", "VQRIO123");
        data.put("accountNumber", "12345678");
        data.put("reference", "TF230204212323");
        data.put("transactionDateTime", "2023-02-04 18:25:00");
        data.put("currency", "VND");
        data.put("paymentLinkId", "124c33293c43417ab7879e14c8d9eb18");
        data.put("code", "00");
        data.put("desc", "Thành công");
        data.put("counterAccountBankId", "");
        data.put("counterAccountBankName", "");
        data.put("counterAccountName", "");
        data.put("counterAccountNumber", "");
        data.put("virtualAccountName", "");
        data.put("virtualAccountNumber", "");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", "00");
        body.put("desc", "success");
        body.put("success", true);
        body.put("data", data);
        body.put("signature", "412e915d2871504ed31be63c8f62a149a4410d34c4c42affc9006ef9917eaa03");
        return body;
    }

    static final String PAYOS_SAMPLE_KEY = "1a54716c8f0efb2744fb28b6e38b25da7f67a925d98bc1c18bd8faaecadd7675";

    @Test
    void payosSampleWebhookVerifies() {
        Callback c = new PayosVerifier().verify(Map.of(), payosSample(), PAYOS_SAMPLE_KEY);
        assertEquals(new Callback("DFOI123", 3000, "TF230204212323", Callback.Outcome.PAID), c);
    }

    @Test
    void payosTamperedAmountOrWrongKeyIsRejected() {
        Map<String, Object> body = payosSample();
        @SuppressWarnings("unchecked") Map<String, Object> data = (Map<String, Object>) body.get("data");
        data.put("amount", 300000);
        assertThrows(InvalidCallbackException.class, () -> new PayosVerifier().verify(Map.of(), body, PAYOS_SAMPLE_KEY));
        assertThrows(InvalidCallbackException.class, () -> new PayosVerifier().verify(Map.of(), payosSample(), "other-key"));
        Map<String, Object> unsigned = payosSample();
        unsigned.remove("signature");
        assertThrows(InvalidCallbackException.class, () -> new PayosVerifier().verify(Map.of(), unsigned, PAYOS_SAMPLE_KEY));
    }

    @Test
    void payosNullSignsAsEmpty() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("b", null);
        data.put("a", 1);
        assertEquals("a=1&b=", PayosVerifier.signedString(data));
    }

    // ---- VNPay ---------------------------------------------------------------------------------------

    @Test
    void vnpayCheckoutUrlCarriesASignatureOurOwnIpnVerifierAccepts() {
        String url = new VnpayGateway(PROPS, builder().build()).checkout(ORDER).url();
        assertTrue(url.startsWith("https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?"), url);
        Map<String, String> query = new LinkedHashMap<>();
        for (String pair : URI.create(url).getRawQuery().split("&")) {
            String[] kv = pair.split("=", 2);
            query.put(kv[0], URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
        }
        assertEquals("39999900", query.get("vnp_Amount"), "VND x 100");
        assertEquals("20261009120000", query.get("vnp_CreateDate"), "GMT+7");
        assertEquals("20261009121500", query.get("vnp_ExpireDate"));
        assertEquals("https://be.example/payments/return", query.get("vnp_ReturnUrl"));
        // The redirect is signed exactly the way VNPay signs its IPN back to us.
        Callback c = new VnpayVerifier().verify(query, Map.of(), "vnpay-secret");
        assertEquals("DFOI42", c.ref());
        assertEquals(399999, c.amount());
    }

    @Test
    void vnpayQueryIsSignedWithThePipeStringAndReadsStatus() {
        RestClient.Builder b = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(b).build();
        server.expect(requestTo("https://sandbox.vnpayment.vn/merchant_webapi/api/transaction"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.vnp_Command").value("querydr"))
                .andExpect(jsonPath("$.vnp_TransactionDate").value("20261009120000"))
                .andExpect(request -> {
                    String body = request.getBody().toString();
                    Map<String, String> f = new LinkedHashMap<>();
                    for (String k : new String[]{"vnp_RequestId", "vnp_CreateDate", "vnp_SecureHash"}) {
                        f.put(k, body.replaceAll(".*\"" + k + "\":\"([^\"]*)\".*", "$1"));
                    }
                    String data = String.join("|", f.get("vnp_RequestId"), "2.1.0", "querydr", "TMNCODE1", "DFOI42",
                            "20261009120000", f.get("vnp_CreateDate"), "1.2.3.4", "Kiem tra DFOI42");
                    assertEquals(Hmac.hex("HmacSHA512", "vnpay-secret", data), f.get("vnp_SecureHash"));
                })
                .andRespond(withSuccess("{\"vnp_ResponseCode\":\"00\",\"vnp_TransactionStatus\":\"00\","
                        + "\"vnp_Amount\":\"39999900\",\"vnp_TransactionNo\":\"14422574\"}", MediaType.APPLICATION_JSON));
        Callback c = new VnpayGateway(PROPS, b.build()).query(ORDER);
        assertEquals(new Callback("DFOI42", 399999, "14422574", Callback.Outcome.PAID), c);
        server.verify();
    }

    @Test
    void vnpayQueryForATransactionVnpayNeverSawIsStillPending() {
        RestClient.Builder b = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(b).build();
        server.expect(requestTo("https://sandbox.vnpayment.vn/merchant_webapi/api/transaction"))
                .andRespond(withSuccess("{\"vnp_ResponseCode\":\"91\"}", MediaType.APPLICATION_JSON));
        assertEquals(Callback.Outcome.PENDING, new VnpayGateway(PROPS, b.build()).query(ORDER).outcome());
    }

    @Test
    void vnpayAcknowledgesInItsOwnCodes() {
        VnpayGateway g = new VnpayGateway(PROPS, builder().build());
        assertEquals(Map.of("RspCode", "02", "Message", "Order already confirmed"),
                g.acknowledge(PaymentGateway.Ack.ALREADY_CONFIRMED).getBody());
        assertEquals("97", ((Map<?, ?>) g.acknowledge(PaymentGateway.Ack.BAD_SIGNATURE).getBody()).get("RspCode"));
        assertEquals("04", ((Map<?, ?>) g.acknowledge(PaymentGateway.Ack.BAD_AMOUNT).getBody()).get("RspCode"));
    }

    // ---- MoMo ----------------------------------------------------------------------------------------

    @Test
    void momoCreateIsSignedOverTheDocumentedFieldOrder() {
        RestClient.Builder b = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(b).build();
        server.expect(requestTo("https://test-payment.momo.vn/v2/gateway/api/create"))
                .andExpect(jsonPath("$.amount").value(399999))
                .andExpect(jsonPath("$.orderId").value("DFOI42"))
                .andExpect(jsonPath("$.ipnUrl").value("https://be.example/payments/webhook/momo"))
                .andExpect(request -> {
                    String body = request.getBody().toString();
                    String requestId = body.replaceAll(".*\"requestId\":\"([^\"]*)\".*", "$1");
                    String raw = "accessKey=momo-access&amount=399999&extraData=&ipnUrl=https://be.example/payments/webhook/momo"
                            + "&orderId=DFOI42&orderInfo=Thanh toan goi DrFamilyOi DFOI42&partnerCode=MOMOPARTNER"
                            + "&redirectUrl=https://be.example/payments/return&requestId=" + requestId
                            + "&requestType=payWithMethod";
                    assertEquals(Hmac.hex("HmacSHA256", "momo-secret", raw),
                            body.replaceAll(".*\"signature\":\"([^\"]*)\".*", "$1"));
                })
                .andRespond(withSuccess("{\"resultCode\":0,\"payUrl\":\"https://test-payment.momo.vn/pay/x\"}",
                        MediaType.APPLICATION_JSON));
        assertEquals("https://test-payment.momo.vn/pay/x", new MomoGateway(PROPS, b.build()).checkout(ORDER).url());
        server.verify();
    }

    @Test
    void momoRefusalAtCreateIsAnError() {
        RestClient.Builder b = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(b).build();
        server.expect(requestTo("https://test-payment.momo.vn/v2/gateway/api/create"))
                .andRespond(withSuccess("{\"resultCode\":13,\"message\":\"bad signature\"}", MediaType.APPLICATION_JSON));
        assertThrows(IllegalStateException.class, () -> new MomoGateway(PROPS, b.build()).checkout(ORDER));
    }

    @Test
    void momoQueryMapsResultCodes() {
        RestClient.Builder b = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(b).build();
        server.expect(requestTo("https://test-payment.momo.vn/v2/gateway/api/query"))
                .andRespond(withSuccess("{\"resultCode\":1000,\"amount\":399999}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://test-payment.momo.vn/v2/gateway/api/query"))
                .andRespond(withSuccess("{\"resultCode\":0,\"amount\":399999,\"transId\":555}", MediaType.APPLICATION_JSON));
        MomoGateway g = new MomoGateway(PROPS, b.build());
        assertEquals(Callback.Outcome.PENDING, g.query(ORDER).outcome());
        assertEquals(new Callback("DFOI42", 399999, "555", Callback.Outcome.PAID), g.query(ORDER));
        assertEquals(204, g.acknowledge(PaymentGateway.Ack.OK).getStatusCode().value());
        assertEquals(400, g.acknowledge(PaymentGateway.Ack.BAD_SIGNATURE).getStatusCode().value());
    }

    // ---- PayOS ---------------------------------------------------------------------------------------

    @Test
    void payosCreateIsSignedOverTheFiveDocumentedFields() {
        RestClient.Builder b = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(b).build();
        String raw = "amount=399999&cancelUrl=https://be.example/payments/return?cancel=1&description=DFOI42"
                + "&orderCode=42&returnUrl=https://be.example/payments/return";
        server.expect(requestTo("https://api-merchant.payos.vn/v2/payment-requests"))
                .andExpect(header("x-client-id", "payos-client"))
                .andExpect(header("x-api-key", "payos-api"))
                .andExpect(jsonPath("$.orderCode").value(42))
                .andExpect(jsonPath("$.signature").value(Hmac.hex("HmacSHA256", "payos-checksum", raw)))
                .andRespond(withSuccess("{\"code\":\"00\",\"data\":{\"checkoutUrl\":\"https://pay.payos.vn/web/x\","
                        + "\"qrCode\":\"000201010212\"}}", MediaType.APPLICATION_JSON));
        PaymentGateway.Checkout c = new PayosGateway(PROPS, b.build()).checkout(ORDER);
        assertEquals(new PaymentGateway.Checkout("https://pay.payos.vn/web/x", "000201010212"), c);
        server.verify();
    }

    @Test
    void payosQueryReadsStatus() {
        RestClient.Builder b = builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(b).build();
        server.expect(requestTo("https://api-merchant.payos.vn/v2/payment-requests/42"))
                .andRespond(withSuccess("{\"code\":\"00\",\"data\":{\"status\":\"PAID\",\"amount\":399999,"
                        + "\"amountPaid\":399999,\"transactions\":[{\"reference\":\"FT123\"}]}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api-merchant.payos.vn/v2/payment-requests/42"))
                .andRespond(withSuccess("{\"code\":\"00\",\"data\":{\"status\":\"CANCELLED\",\"amount\":399999}}",
                        MediaType.APPLICATION_JSON));
        PayosGateway g = new PayosGateway(PROPS, b.build());
        assertEquals(new Callback("DFOI42", 399999, "FT123", Callback.Outcome.PAID), g.query(ORDER));
        assertEquals(Callback.Outcome.CANCELLED, g.query(ORDER).outcome());
        assertEquals(200, g.acknowledge(PaymentGateway.Ack.UNKNOWN_ORDER).getStatusCode().value(),
                "PayOS's dashboard test call must get a 2xx");
        assertEquals(Map.of("success", false), g.acknowledge(PaymentGateway.Ack.BAD_SIGNATURE).getBody(),
                "an unverified call is answered 200 (PayOS's URL check) but never settled");
    }
}
