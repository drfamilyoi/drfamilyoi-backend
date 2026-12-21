package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.Notification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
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
    private final Inbox inbox;

    public OrderService(ConsultationRpc rpc, FcmClient fcm, Inbox inbox) {
        this.rpc = rpc;
        this.fcm = fcm;
        this.inbox = inbox;
    }

    public JsonNode create(String actor, Map<String, Object> body) {
        return send(rpc.call("order_create", args("p_actor", actor, "p_args", body == null ? Map.of() : body)));
    }

    public JsonNode list(String actor, String role, String status, Integer limit, String before) {
        Map<String, Object> a = args("p_actor", actor, "p_role", role, "p_status", status);
        // Only sent when given: the 3-argument call still matches order_list before migration 155.
        if (limit != null) a.put("p_limit", limit);
        if (before != null) {
            try {
                OffsetDateTime.parse(before);
            } catch (DateTimeParseException e) {
                throw HttpError.badRequest("invalid before");
            }
            a.put("p_before", before);
        }
        return rpc.call("order_list", a);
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

    public JsonNode deliveryIssue(String actor, String id, String action, String reason) {
        return send(rpc.call("order_delivery_issue", args("p_actor", actor, "p_order", uuid(id, "order id"),
                "p_action", action, "p_reason", reason)));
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

    /** DFOI-464: {@code args} = {itemId, drugId, quantity?, note?}. */
    public JsonNode proposeSubstitute(String actor, String id, Map<String, Object> args) {
        return send(rpc.call("order_substitute_propose", args("p_actor", actor, "p_order", uuid(id, "order id"),
                "p_args", args)));
    }

    public JsonNode answerSubstitute(String actor, String id, String item, Boolean accept) {
        return send(rpc.call("order_substitute_answer", args("p_actor", actor, "p_order", uuid(id, "order id"),
                "p_item", uuid(item, "item id"), "p_accept", accept)));
    }

    /** {@code POST /jobs/orders/routing}, every minute: orders nobody accepted within N minutes move on. */
    public JsonNode timeouts() {
        JsonNode result = send(rpc.call("claim_order_timeouts", args()));
        deliverPrescriptionNotices();
        return result;
    }

    private void deliverPrescriptionNotices() {
        try {
            JsonNode batch = rpc.call("prescription_purchase_claim_pushes", args());
            for (JsonNode notice : batch) {
                try {
                    String type = notice.path("type").asString();
                    Map<String, String> data = Map.of(
                            "type", type,
                            "prescriptionId", notice.path("prescriptionId").asString(),
                            "recipientId", notice.path("recipientId").asString(),
                            "role", "PRESCRIPTION_PURCHASE_REVIEWED".equals(type) ? "PATIENT" : "PHARMACIST");
                    for (JsonNode device : notice.path("tokens")) {
                        String token = device.asString("");
                        if (token.isBlank()) continue;
                        // The transaction that enqueued this push also wrote the inbox entry.
                        fcm.send(new Notification(token, notice.path("title").asString(),
                                notice.path("body").asString(), data, CHANNEL), false);
                    }
                    rpc.call("prescription_purchase_ack_push",
                            args("p_notification", notice.path("id").asString(),
                                    "p_lease", notice.path("leaseId").asString()));
                } catch (RuntimeException failure) {
                    log.warn("Prescription notification deferred: {}", failure.getClass().getSimpleName());
                }
            }
        } catch (RuntimeException failure) {
            log.warn("Prescription notification queue unavailable: {}", failure.getClass().getSimpleName());
        }
    }

    JsonNode send(JsonNode r) {
        for (JsonNode p : r.path("pushes")) {
            String title = p.path("title").asString(""), body = p.path("body").asString("");
            String recipient = p.path("recipientId").asString("");
            Map<String, String> data = Map.of("type", p.path("type").asString(""), "orderId", p.path("orderId").asString(""),
                    "role", p.path("role").asString(""), "recipientId", recipient);
            // 138: one inbox row per person, also with no device (DFOI-460 AC3). Before 138 there is no
            // recipientId, and FcmClient records per token as it always did.
            boolean recorded = !recipient.isBlank();
            if (recorded) inbox.record(recipient, null, title, body, data);
            for (JsonNode t : p.path("tokens")) {
                String token = t.asString("");
                if (token.isBlank()) continue;
                try {
                    fcm.send(new Notification(token, title, body, data, CHANNEL), !recorded);
                } catch (RuntimeException e) {
                    log.warn("[orders/push] {} {}", p.path("type").asString(""), e.getClass().getSimpleName());
                }
            }
        }
        if (r instanceof ObjectNode o) o.remove("pushes");
        return r;
    }
}
