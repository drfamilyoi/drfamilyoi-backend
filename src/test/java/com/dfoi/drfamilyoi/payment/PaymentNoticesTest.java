package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class PaymentNoticesTest {

    static final String RPC = "https://example.supabase.co/rest/v1/rpc/";
    MockRestServiceServer db;
    FcmClient fcm = mock(FcmClient.class);
    PaymentNotices notices;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients supabase = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        notices = new PaymentNotices(supabase, fcm);
    }

    private void claim(String eventsJson) {
        db.expect(once(), requestTo(RPC + "claim_payment_events"))
                .andRespond(withSuccess("{\"events\":" + eventsJson + "}", MediaType.APPLICATION_JSON));
    }

    private static String refunded(long id, String token, String reason, String report) {
        return "{\"id\":" + id + ",\"type\":\"PAYMENT_REFUNDED\",\"paymentId\":\"p" + id + "\",\"role\":\"PATIENT\","
                + "\"token\":" + (token == null ? "null" : "\"" + token + "\"") + ",\"data\":{\"reason\":\"" + reason
                + "\",\"amount\":60000" + (report == null ? "" : ",\"reportReference\":\"" + report + "\"") + "}}";
    }

    @Test
    void everyRefundReasonHasItsSentence() {
        assertEquals("Dược sĩ đã từ chối yêu cầu.", PaymentNotices.reason("REJECTED", ""));
        assertEquals("Dược sĩ chưa phản hồi kịp.", PaymentNotices.reason("EXPIRED", ""));
        assertEquals("Bạn đã huỷ yêu cầu.", PaymentNotices.reason("CANCELLED_BY_PATIENT", ""));
        assertEquals("Lịch hẹn đã bị huỷ.", PaymentNotices.reason("BOOKING_CANCELLED", ""));
        assertEquals("Dược sĩ không vào phiên.", PaymentNotices.reason("NO_SHOW", ""));
        assertEquals("Dược sĩ không còn nhận tư vấn.", PaymentNotices.reason("PHARMACIST_UNAVAILABLE", ""));
        assertEquals("Khung giờ đã có người đặt.", PaymentNotices.reason("SLOT_TAKEN", ""));
        assertEquals("Thanh toán đến sau khi yêu cầu đã huỷ.", PaymentNotices.reason("LATE_PAYMENT", ""));
        assertEquals("Không tạo được yêu cầu.", PaymentNotices.reason("REQUEST_FAILED", ""));
        assertEquals("Khiếu nại KN000003 được chấp nhận.", PaymentNotices.reason("COMPLAINT", "KN000003"));
    }

    @Test
    void sendsRefundAndInvoiceThenAcksEach() {
        when(fcm.send(any())).thenReturn(true);
        claim("[" + refunded(1, "tok-a", "EXPIRED", null) + ",{\"id\":2,\"type\":\"INVOICE_ISSUED\",\"paymentId\":\"p2\","
                + "\"role\":\"PHARMACIST\",\"token\":\"tok-b\",\"data\":{\"invoiceId\":\"i2\",\"reference\":\"HD000002\"}}]");
        db.expect(once(), requestTo(RPC + "ack_payment_event")).andExpect(jsonPath("$.p_id").value(1))
                .andExpect(jsonPath("$.p_sent").value(true)).andRespond(withSuccess());
        db.expect(once(), requestTo(RPC + "ack_payment_event")).andExpect(jsonPath("$.p_id").value(2))
                .andExpect(jsonPath("$.p_sent").value(true)).andRespond(withSuccess());

        assertEquals(2, notices.drain());

        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, times(2)).send(sent.capture());
        Notification refund = sent.getAllValues().get(0), invoice = sent.getAllValues().get(1);
        assertEquals("Đã hoàn 60.000₫", refund.title());
        assertEquals("Dược sĩ chưa phản hồi kịp. Tiền về phương thức thanh toán ban đầu.", refund.body());
        assertEquals("PAYMENT_REFUNDED", refund.data().get("type"));
        assertEquals("p1", refund.data().get("paymentId"));
        assertEquals("PATIENT", refund.data().get("role"));
        assertEquals("payments", refund.channel());
        assertEquals("Hoá đơn HD000002", invoice.title());
        assertEquals("Phiên tư vấn đã hoàn tất.", invoice.body());
        assertEquals("i2", invoice.data().get("invoiceId"));
        db.verify();
    }

    @Test
    void aMissingTokenIsAckedSentWithoutPushing() {
        claim("[" + refunded(3, null, "REJECTED", null) + "]");
        db.expect(once(), requestTo(RPC + "ack_payment_event")).andExpect(jsonPath("$.p_sent").value(true)).andRespond(withSuccess());
        notices.drain();
        verify(fcm, never()).send(any());
        db.verify();
    }

    @Test
    void aFullBatchWithAFailureStopsAfterOneClaim() {
        when(fcm.send(any())).thenThrow(new IllegalStateException("fcm down"));
        StringBuilder events = new StringBuilder("[");
        for (int i = 1; i <= 50; i++) events.append(i > 1 ? "," : "").append(refunded(i, "tok", "EXPIRED", null));
        claim(events.append("]").toString());
        for (int i = 0; i < 50; i++)
            db.expect(once(), requestTo(RPC + "ack_payment_event")).andExpect(jsonPath("$.p_sent").value(false)).andRespond(withSuccess());
        assertEquals(0, notices.drain());
        db.verify();
    }

    @Test
    void anFcmFailureIsAckedNotSentSoItIsRetried() {
        when(fcm.send(any())).thenThrow(new IllegalStateException("fcm down"));
        claim("[" + refunded(4, "tok", "COMPLAINT", "KN000003") + "]");
        db.expect(once(), requestTo(RPC + "ack_payment_event")).andExpect(jsonPath("$.p_sent").value(false)).andRespond(withSuccess());
        assertEquals(0, notices.drain());
        db.verify();
    }
}
