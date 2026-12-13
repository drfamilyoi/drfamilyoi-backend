package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * DFOI-308 (D14): sends the pushes the money functions wrote to the {@code payment_events} outbox (082) in the
 * same transaction as the change. Claim → send → ack: a failed send is acked {@code false} and comes back after
 * its 2-minute lease, at most 5 times; nothing is sent for a change that rolled back.
 */
@Component
public class PaymentNotices {

    private static final Logger log = LoggerFactory.getLogger(PaymentNotices.class);
    public static final String REFUNDED = "PAYMENT_REFUNDED";
    public static final String INVOICE = "INVOICE_ISSUED";
    private static final int BATCH = 50;

    private final SupabaseClients supabase;
    private final FcmClient fcm;

    public PaymentNotices(SupabaseClients supabase, FcmClient fcm) {
        this.supabase = supabase;
        this.fcm = fcm;
    }

    /** Sends every event that can be claimed now; returns how many were delivered. */
    public int drain() {
        int delivered = 0;
        while (true) {
            JsonNode events = rpc("claim_payment_events", Map.of("p_limit", BATCH)).path("events");
            boolean anyFailed = false;
            for (JsonNode e : events) {
                boolean sent = send(e);
                rpc("ack_payment_event", Map.of("p_id", e.path("id").asLong(), "p_sent", sent));
                if (sent) delivered++;
                else anyFailed = true;
            }
            // A failed batch means FCM is struggling: stop here, the cron retries after the lease.
            if (events.size() < BATCH || anyFailed) return delivered;
        }
    }

    /** After a write that may have produced events; the cron job sends whatever this misses. Returns how many were delivered. */
    public int drainQuietly() {
        try {
            return drain();
        } catch (RuntimeException e) {
            log.warn("[payments/notices] {}", e.toString());
            return 0;
        }
    }

    private boolean send(JsonNode e) {
        String token = e.path("token").asString("");
        if (token.isBlank()) return true; // nobody to tell
        String type = e.path("type").asString("");
        JsonNode data = e.path("data");
        String title, body;
        if (REFUNDED.equals(type)) {
            boolean simulated = data.path("simulated").asBoolean(false);
            title = (simulated ? "Hoàn tiền mô phỏng " : "Đã hoàn ") + PayoutService.vnd(data.path("amount").asLong());
            body = reason(data.path("reason").asString(""), data.path("reportReference").asString(""))
                    + (simulated ? " Đã ghi nhận giao dịch mô phỏng." : " Tiền về phương thức thanh toán ban đầu.");
        } else {
            title = "Hoá đơn " + data.path("reference").asString("");
            body = "Phiên tư vấn đã hoàn tất.";
        }
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("type", type);
        payload.put("paymentId", e.path("paymentId").asString(""));
        payload.put("role", e.path("role").asString(""));
        if (data.hasNonNull("orderId")) payload.put("orderId", data.path("orderId").asString());
        if (data.hasNonNull("invoiceId")) payload.put("invoiceId", data.path("invoiceId").asString());
        try {
            fcm.send(new Notification(token, title, body, payload, SubscriptionService.CHANNEL));
            return true; // false from FCM = dead token: also nobody to tell
        } catch (RuntimeException ex) {
            log.warn("[payments/notices] event {}: {}", e.path("id").asLong(), ex.toString());
            return false;
        }
    }

    /** The refund reasons of 082 {@code payments_refund_reason_check}; the app mirrors this table (consultation_checkout_api.dart). */
    static String reason(String code, String reportReference) {
        return switch (code) {
            case "REJECTED" -> "Dược sĩ đã từ chối yêu cầu.";
            case "EXPIRED" -> "Dược sĩ chưa phản hồi kịp.";
            case "CANCELLED_BY_PATIENT" -> "Bạn đã huỷ yêu cầu.";
            case "DELIVERY_FAILED" -> "Đơn không giao được.";
            case "BOOKING_CANCELLED" -> "Lịch hẹn đã bị huỷ.";
            case "NO_SHOW" -> "Dược sĩ không vào phiên.";
            case "PHARMACIST_UNAVAILABLE" -> "Dược sĩ không còn nhận tư vấn.";
            case "SLOT_TAKEN" -> "Khung giờ đã có người đặt.";
            case "LATE_PAYMENT" -> "Thanh toán đến sau khi yêu cầu đã huỷ.";
            case "COMPLAINT" -> "Khiếu nại " + reportReference + " được chấp nhận.";
            default -> "Không tạo được yêu cầu.";
        };
    }

    private JsonNode rpc(String function, Map<String, Object> args) {
        JsonNode out = supabase.asAdmin().post().uri("/rest/v1/rpc/" + function)
                .contentType(MediaType.APPLICATION_JSON).body(args)
                .retrieve().body(JsonNode.class);
        return out == null ? tools.jackson.databind.node.MissingNode.getInstance() : out;
    }
}
