package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;

import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.args;
import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.uuid;

/**
 * DFOI-455/463/459 (migration 133): every order rule, recipient and push text is in the database. Each call
 * forwards, sends the {@code pushes} the function returned ({tokens, title, body, type, orderId}), and hides them.
 * Errors are the functions' {@code invalid:/forbidden:/not found:/conflict:} → 400/403/404/409 {error}.
 */
@Service
public class OrderService {

    /** Android channel; DFOI-460 (Phú) creates it in the app. */
    public static final String CHANNEL = "orders";
    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final ConsultationRpc rpc;
    private final FcmClient fcm;

    public OrderService(ConsultationRpc rpc, FcmClient fcm) {
        this.rpc = rpc;
        this.fcm = fcm;
    }

    public JsonNode create(String actor, Map<String, Object> body) {
        return send(rpc.call("order_create", args("p_actor", actor, "p_args", body == null ? Map.of() : body)));
    }

    public JsonNode list(String actor, String role, String status) {
        return rpc.call("order_list", args("p_actor", actor, "p_role", role, "p_status", status));
    }

    public JsonNode detail(String actor, String id) {
        return rpc.call("order_detail", args("p_actor", actor, "p_order", uuid(id, "order id")));
    }

    public JsonNode cancel(String actor, String id, String reason) {
        return send(rpc.call("order_cancel", args("p_actor", actor, "p_order", uuid(id, "order id"), "p_reason", reason)));
    }

    public JsonNode transfer(String actor, String id) {
        return send(rpc.call("order_transfer", args("p_actor", actor, "p_order", uuid(id, "order id"))));
    }

    public JsonNode received(String actor, String id) {
        return send(rpc.call("order_received", args("p_actor", actor, "p_order", uuid(id, "order id"))));
    }

    public JsonNode accept(String actor, String id) {
        return send(rpc.call("order_accept", args("p_actor", actor, "p_order", uuid(id, "order id"))));
    }

    public JsonNode refuse(String actor, String id, String reason) {
        return send(rpc.call("order_refuse", args("p_actor", actor, "p_order", uuid(id, "order id"), "p_reason", reason)));
    }

    public JsonNode price(String actor, String id, Map<String, Object> body) {
        return send(rpc.call("order_price", args("p_actor", actor, "p_order", uuid(id, "order id"),
                "p_args", body == null ? Map.of() : body)));
    }

    /** {@code POST /jobs/orders/routing}, every minute: orders nobody accepted within N minutes move on. */
    public JsonNode timeouts() {
        return send(rpc.call("claim_order_timeouts", args()));
    }

    JsonNode send(JsonNode r) {
        for (JsonNode p : r.path("pushes")) {
            for (JsonNode t : p.path("tokens")) {
                String token = t.asString("");
                if (token.isBlank()) continue;
                try {
                    fcm.send(new Notification(token, p.path("title").asString(""), p.path("body").asString(""),
                            Map.of("type", p.path("type").asString(""), "orderId", p.path("orderId").asString("")), CHANNEL));
                } catch (RuntimeException e) {
                    log.warn("[orders/push] {} {}", p.path("type").asString(""), e.getClass().getSimpleName());
                }
            }
        }
        if (r instanceof ObjectNode o) o.remove("pushes");
        return r;
    }
}
