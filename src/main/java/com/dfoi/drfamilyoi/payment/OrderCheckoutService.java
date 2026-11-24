package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.args;
import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.uuid;

/**
 * DFOI-458: {@code POST /api/v1/orders/{id}/checkout}. {@code create_order_payment} (133) prices it from the order;
 * confirm, status polling, reconcile and refunds are the generic payment paths ({@code confirm_payment} dispatches
 * purpose ORDER to {@code private.confirm_order_payment}).
 */
@Service
public class OrderCheckoutService {

    private static final Logger log = LoggerFactory.getLogger(OrderCheckoutService.class);

    private final ConsultationRpc rpc;
    private final SupabaseClients supabase;
    private final Gateways gateways;
    private final PaymentProperties props;

    public OrderCheckoutService(ConsultationRpc rpc, SupabaseClients supabase, Gateways gateways, PaymentProperties props) {
        this.rpc = rpc;
        this.supabase = supabase;
        this.gateways = gateways;
        this.props = props;
    }

    public Map<String, Object> checkout(String actor, String orderId, String gatewayCode, String clientIp) {
        PaymentGateway gateway = gateways.get(gatewayCode)
                .orElseThrow(() -> HttpError.badRequest("gateway must be VNPAY, MOMO or PAYOS"));
        if (!gateway.configured()) throw new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "gateway not available");
        Long divisor = gateway.code().equals("PAYOS") ? props.payosTestDivisor() : null;
        JsonNode data = rpc.call("create_order_payment", args("p_actor", actor, "p_order", uuid(orderId, "order id"),
                "p_gateway", gateway.code(), "p_charge_divisor", divisor));
        String reference = data.path("reference").asString("");
        PaymentGateway.Checkout page;
        try {
            ObjectNode row = JsonNodeFactory.instance.objectNode();
            row.put("reference", reference);
            row.put("order_code", data.path("orderCode").asLong());
            row.put("amount", data.path("amount").asLong());
            row.put("created_at", data.path("createdAt").asString(""));
            page = gateway.checkout(SubscriptionService.order(row, clientIp));
        } catch (RuntimeException e) {
            log.error("[orders/checkout] {} {}: {}", gateway.code(), reference, e.getMessage());
            SubscriptionService.failQuietly(supabase, reference, "checkout: " + e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "gateway unavailable");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("paymentId", data.path("paymentId").asString(""));
        out.put("amount", data.path("amount").asLong());
        out.put("gateway", gateway.code());
        out.put("checkoutUrl", page.url());
        out.put("qrCode", page.qr());
        return out;
    }
}
