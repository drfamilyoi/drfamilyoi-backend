package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.consultation.ConsultationFailure;
import com.dfoi.drfamilyoi.consultation.ConsultationFees;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * White-box tests (Report 5, F143): every guard of {@code ConsultationCheckoutService.checkout} in the order the
 * code checks them, and the two ways {@code create_consultation_payment} can fail without its envelope.
 */
class ConsultationCheckoutServiceWhiteBoxTest {

    static final String RPC = "https://example.supabase.co/rest/v1/rpc/create_consultation_payment";
    static final String USER = "1d2c3b4a-5e6f-4a7b-8c9d-0e1f2a3b4c5d";
    static final String PHARMACIST = "9a8b7c6d-5e4f-4a3b-2c1d-0e9f8a7b6c5d";
    MockRestServiceServer db;
    Gateways gateways = mock(Gateways.class);
    PaymentGateway payos = mock(PaymentGateway.class);
    ConsultationFees fees = mock(ConsultationFees.class);
    ConsultationCheckoutService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients supabase = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        service = new ConsultationCheckoutService(supabase, gateways, PaymentGatewaysTest.PROPS, fees);
        when(gateways.get(any())).thenReturn(Optional.empty());
        when(gateways.get("PAYOS")).thenReturn(Optional.of(payos));
        when(payos.code()).thenReturn("PAYOS");
        when(payos.configured()).thenReturn(true);
    }

    private static Jwt jwt(String subject) {
        return Jwt.withTokenValue("t").header("alg", "none").subject(subject).build();
    }

    private static Map<String, Object> body() {
        Map<String, Object> b = new HashMap<>();
        b.put("pharmacistId", PHARMACIST);
        b.put("topic", " Đau đầu ");
        b.put("gateway", "PAYOS");
        return b;
    }

    private ConsultationFailure refused(Jwt jwt, Map<String, Object> body) {
        return assertThrows(ConsultationFailure.class, () -> service.checkout(jwt, body, "1.2.3.4"));
    }

    private void assertInvalid(Map<String, Object> body, String message) {
        ConsultationFailure f = refused(jwt(USER), body);
        assertEquals(400, f.status());
        assertEquals(4001, f.code());
        assertEquals(message, f.getMessage());
    }

    @Test
    void aMissingOrNonUuidSubjectIs401() {
        assertEquals(1101, refused(null, body()).code());
        assertEquals(401, refused(jwt("service-account"), body()).status());
    }

    @Test
    void eachFieldIsCheckedBeforeTheDatabase() {
        Map<String, Object> b = body();
        b.put("pharmacistId", "ph-1");
        assertInvalid(b, "canonical UUID required");

        b = body();
        b.put("topic", "   ");
        assertInvalid(b, "topic required, at most 200 characters");

        b = body();
        b.put("topic", "a".repeat(201));
        assertInvalid(b, "topic required, at most 200 characters");

        b = body();
        b.put("requestNote", "n".repeat(2001));
        assertInvalid(b, "request note at most 2000 characters");

        b = body();
        b.put("startsAt", "tomorrow 9am");
        assertInvalid(b, "invalid startsAt");

        b = body();
        b.put("topic", 42);
        assertInvalid(b, "invalid topic");

        b = body();
        b.put("gateway", "ZALOPAY");
        assertInvalid(b, "gateway must be VNPAY, MOMO or PAYOS");

        db.verify(); // nothing reached create_consultation_payment
    }

    @Test
    void paidFallbackQuoteUsesThePriorSearchExclusions() {
        String previous = "50000000-0000-4000-8000-000000000001";
        db.expect(once(), requestTo("https://example.supabase.co/rest/v1/rpc/consultation_paid_fallback_quote"))
                .andExpect(jsonPath("$.p_actor").value(USER))
                .andExpect(jsonPath("$.p_previous").value(previous))
                .andRespond(withSuccess("""
                        {"code":0,"data":{"pharmacistId":"%s","feeVnd":10000}}
                        """.formatted(PHARMACIST), MediaType.APPLICATION_JSON));
        assertEquals(PHARMACIST, service.paidFallbackQuote(jwt(USER), previous).path("pharmacistId").asString());
        db.verify();
    }

    @Test
    void continuedQuickSearchStoresTheOriginalRequestBeforeOpeningCheckout() {
        String previous = "50000000-0000-4000-8000-000000000001";
        Map<String, Object> b = body();
        b.put("priceVersion", 3);
        b.put("quick", true);
        b.put("previousQuickSearchId", previous);
        db.expect(once(), requestTo("https://example.supabase.co/rest/v1/rpc/continue_quoted_consultation_payment"))
                .andExpect(jsonPath("$.p_actor").value(USER))
                .andExpect(jsonPath("$.p_previous").value(previous))
                .andExpect(jsonPath("$.p_starts_at").doesNotExist())
                .andRespond(withSuccess("""
                        {"code":4004,"httpStatus":409,"message":"pharmacist unavailable"}
                        """, MediaType.APPLICATION_JSON));
        assertEquals(4004, refused(jwt(USER), b).code());
        verify(payos, never()).checkout(any());
        db.verify();
    }

    @Test
    void boundaryValuesAreAccepted() {
        Map<String, Object> b = body();
        b.put("topic", "a".repeat(200));
        b.put("requestNote", "n".repeat(2000));
        b.put("startsAt", "2026-11-16T09:30:00+07:00");
        db.expect(once(), requestTo(RPC))
                .andExpect(jsonPath("$.p_topic").value("a".repeat(200)))
                .andExpect(jsonPath("$.p_starts_at").value("2026-11-16T09:30:00+07:00"))
                .andRespond(withSuccess("{\"code\":4101,\"httpStatus\":409,\"message\":\"slot taken\"}", MediaType.APPLICATION_JSON));

        ConsultationFailure f = refused(jwt(USER), b);

        assertEquals(409, f.status());
        assertEquals(4101, f.code());
        db.verify();
    }

    @Test
    void aDatabaseErrorOrAMissingEnvelopeIs4008() {
        db.expect(once(), requestTo(RPC)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        ConsultationFailure f = refused(jwt(USER), body());
        assertEquals(502, f.status());
        assertEquals(4008, f.code());
        db.verify();

        db.reset();
        db.expect(once(), requestTo(RPC)).andRespond(withSuccess("{\"data\":{}}", MediaType.APPLICATION_JSON));
        assertEquals(4008, refused(jwt(USER), body()).code());
        db.verify();
    }

    @Test
    void anInstantRequestHasNoHoldAndPayosWithoutTestModeChargesNothingExtra() {
        db.expect(once(), requestTo(RPC))
                .andExpect(jsonPath("$.p_note").doesNotExist())
                .andExpect(jsonPath("$.p_charge_vnd").doesNotExist())
                .andExpect(jsonPath("$.p_topic").value("Đau đầu"))
                .andRespond(withSuccess("{\"code\":0,\"data\":{\"paymentId\":\"p1\",\"reference\":\"DFOI5\",\"orderCode\":5,"
                        + "\"amount\":50000,\"fee\":50000,\"holdExpiresAt\":null,\"createdAt\":\"2026-11-15T13:00:00Z\"}}",
                        MediaType.APPLICATION_JSON));
        when(payos.checkout(any())).thenReturn(new PaymentGateway.Checkout("https://pay.payos.vn/x", "qr"));

        Map<String, Object> out = service.checkout(jwt(USER), body(), "1.2.3.4");

        assertNull(out.get("holdExpiresAt"));
        assertEquals(50000L, out.get("amount"));
        assertEquals("https://pay.payos.vn/x", out.get("checkoutUrl"));
        verifyNoInteractions(fees); // no test divisor configured
        db.verify();
    }
}
