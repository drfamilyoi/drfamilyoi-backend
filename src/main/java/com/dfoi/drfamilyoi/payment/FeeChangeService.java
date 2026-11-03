package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.Map;
import java.util.Set;

import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.args;

/** DFOI-341: Admin reviews pharmacist fee change requests. Every rule is in 086; this pushes the outcome. */
@Service
public class FeeChangeService {
    private static final Logger log = LoggerFactory.getLogger(FeeChangeService.class);
    private static final Set<String> STATUSES = Set.of("PENDING", "APPROVED", "REJECTED");

    private final ConsultationRpc rpc;
    private final SupabaseClients supabase;
    private final FcmClient fcm;
    private final Inbox inbox;

    public FeeChangeService(ConsultationRpc rpc, SupabaseClients supabase, FcmClient fcm, Inbox inbox) {
        this.rpc = rpc;
        this.supabase = supabase;
        this.fcm = fcm;
        this.inbox = inbox;
    }

    public JsonNode list(String admin, String status, int page, int size) {
        if (status != null && !STATUSES.contains(status)) throw HttpError.badRequest("status must be PENDING, APPROVED or REJECTED");
        if (page < 0 || size < 1 || size > 100) throw HttpError.badRequest("bad paging");
        return rpc.call("admin_fee_change_requests", args("p_admin", admin, "p_status", status,
                "p_limit", size, "p_offset", page * size));
    }

    public JsonNode review(String admin, String request, boolean approve, String reason) {
        ConsultationRpc.uuid(request, "request id");
        if (!approve && (reason == null || reason.strip().length() < 10 || reason.strip().length() > 500)) {
            throw HttpError.badRequest("Lý do từ chối cần từ 10 đến 500 ký tự");
        }
        JsonNode out = rpc.call("admin_review_fee_change", args("p_admin", admin, "p_request", request,
                "p_approve", approve, "p_reason", approve ? null : reason.strip()));
        push(out);
        return out;
    }

    /** Never fails the review: the fee is already changed when this runs. */
    private void push(JsonNode r) {
        try {
            String pharmacist = r.path("pharmacistId").asString("");
            JsonNode users = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users").queryParam("select", "fcm_token")
                            .queryParam("id", "eq." + pharmacist).build())
                    .retrieve().body(JsonNode.class);
            String token = users != null && users.size() == 1 ? users.get(0).path("fcm_token").asString("") : "";
            boolean approved = "APPROVED".equals(r.path("status").asString(""));
            String fee = PayoutService.vnd(r.path("requestedFeeVnd").asLong());
            String title = approved ? "Đề nghị đổi giá đã được duyệt" : "Đề nghị đổi giá bị từ chối";
            String body = approved ? "Giá mới " + fee + "/phiên áp dụng cho các lượt thanh toán từ bây giờ."
                                   : "Lý do: " + r.path("adminReason").asString("");
            Map<String, String> data = Map.of("type", approved ? "FEE_CHANGE_APPROVED" : "FEE_CHANGE_REJECTED",
                    "requestId", r.path("id").asString(""), "recipientId", pharmacist);
            // DFOI-361: không có token thì vẫn vào hộp thư (có token thì FcmClient ghi).
            if (token.isBlank()) { inbox.record(pharmacist, null, title, body, data); return; }
            fcm.send(new Notification(token, title, body, data, SubscriptionService.CHANNEL));
        } catch (RuntimeException e) {
            log.warn("[fee-change/push] {}", e.toString());
        }
    }
}
