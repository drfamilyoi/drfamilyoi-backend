package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * DFOI-308 {@code POST /jobs/payments/refunds}, pg_cron every 5 minutes. Claim → refund → complete (082):
 * {@code claim_refunds} leases each row for 10 minutes before the gateway is called, so two runs never refund
 * one payment twice; it also queues bookings nobody joined ({@code NO_SHOW}). Then sends the outbox.
 */
@Component
public class RefundJob {

    private static final Logger log = LoggerFactory.getLogger(RefundJob.class);

    @org.springframework.beans.factory.annotation.Value("${payments.simulate-settlement:true}")
    boolean simulateSettlement = true;

    private final SupabaseClients supabase;
    private final PaymentProperties props;
    private final PaymentNotices notices;

    public RefundJob(SupabaseClients supabase, PaymentProperties props, PaymentNotices notices) {
        this.supabase = supabase;
        this.props = props;
        this.notices = notices;
    }

    public Map<String, Object> run() {
        JsonNode claims = rpc("claim_refunds", Map.of("p_limit", 20)).path("refunds");
        int refunded = 0, failed = 0, escalated = 0;
        for (JsonNode claim : claims) {
            String id = claim.path("paymentId").asString("");
            String gatewayRef;
            try {
                gatewayRef = refund(claim);
            } catch (RuntimeException e) {
                failed++;
                log.warn("[payments/refunds] {}: {}", id, e.toString());
                try {
                    if (rpc("fail_refund", Map.of("p_payment", id, "p_error", String.valueOf(e.getMessage())))
                            .path("escalated").asBoolean(false)) escalated++;
                } catch (RuntimeException f) {
                    log.error("[payments/refunds] fail_refund {}: {}", id, f.toString());
                }
                continue;
            }
            // The gateway already refunded: a failing complete_refund is not a failed refund. Leave the row,
            // its 10-minute lease brings it back and the payment id is the gateway's idempotency key.
            try {
                if (rpc("complete_refund", Map.of("p_payment", id, "p_gateway_ref", gatewayRef))
                        .path("changed").asBoolean(false)) refunded++;
            } catch (RuntimeException e) {
                log.error("[payments/refunds] complete_refund {} after a successful refund: {}", id, e.toString());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("claimed", claims.size());
        out.put("refunded", refunded);
        out.put("failed", failed);
        out.put("escalated", escalated);
        out.put("notified", notices.drainQuietly());
        return out;
    }

    /**
     * D5: the simulated refund for all three sandbox gateways. A real refund API replaces this method's body only;
     * the payment id is its idempotency key. The reference is stable across attempts.
     */
    String refund(JsonNode claim) {
        // No real gateway yet: fail into fail_refund's retry ladder, which escalates to Admin.
        if (!simulateSettlement) throw new IllegalStateException("refund gateway not configured");
        if (props.sandboxRefundFail()) throw new IllegalStateException("sandbox refund configured to fail");
        return "SBRF-" + claim.path("reference").asString("");
    }

    private JsonNode rpc(String function, Map<String, Object> args) {
        JsonNode out = supabase.asAdmin().post().uri("/rest/v1/rpc/" + function)
                .contentType(MediaType.APPLICATION_JSON).body(args)
                .retrieve().body(JsonNode.class);
        return out == null ? tools.jackson.databind.node.MissingNode.getInstance() : out;
    }
}
