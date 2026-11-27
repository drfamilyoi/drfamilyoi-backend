package com.dfoi.drfamilyoi.payment;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DFOI-233 expiry and DFOI-295 cancel. Both decisions are migration-073 functions called as
 * {@code service_role}; this class only turns their result into pushes. What a downgrade freezes
 * or locks is derived from dates in SQL, so a renewal ({@code activate_subscription}) undoes it
 * with no code here, and a second run of the job changes nothing.
 */
@Service
public class SubscriptionLifecycle {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionLifecycle.class);
    public static final String EXPIRED = "SUBSCRIPTION_EXPIRED";
    public static final String CANCELLED = "SUBSCRIPTION_CANCELLED";
    public static final String BOOKING_CANCELLED = "BOOKING_CANCELLED";
    static final String BOOKINGS_CHANNEL = "bookings";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM").withZone(VnpayGateway.VN);

    private final SupabaseClients supabase;
    private final FcmClient fcm;

    public SubscriptionLifecycle(SupabaseClients supabase, FcmClient fcm) {
        this.supabase = supabase;
        this.fcm = fcm;
    }

    /** {@code /jobs/subscriptions/expiry} (pg_cron every 5 minutes). */
    public Map<String, Object> expire() {
        JsonNode r = rpc("claim_subscription_expiries", Map.of());
        int notified = 0;
        for (JsonNode e : r.path("expired")) {
            if (push(e.path("token").asString(""), "Gói " + e.path("packageName").asString("") + " đã hết hạn",
                    "Bạn đang dùng gói " + e.path("currentName").asString("Miễn phí")
                            + ". Gia hạn để mở lại nhóm, thành viên và tư vấn dược sĩ.",
                    Map.of("type", EXPIRED), SubscriptionService.CHANNEL)) notified++;
        }
        return Map.of("expired", r.path("expired").size(), "notified", notified,
                "bookingsCancelled", notifyBookings(r.path("bookings")));
    }

    /** {@code GET /subscriptions/cancel-preview}: shows the remaining paid period without modifying it. */
    public Map<String, Object> preview(String userId) {
        return impact(cancelRpc(userId, null, true));
    }

    /** {@code POST /subscriptions/cancel}: stops renewal while preserving the paid period. */
    public Map<String, Object> cancel(String userId, String reason) {
        if (reason != null && reason.codePointCount(0, reason.length()) > 500) throw HttpError.badRequest("reason too long");
        JsonNode preview = cancelRpc(userId, null, true);
        if (!preview.hasNonNull("endsAt")) {
            throw new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "period-end cancellation unavailable");
        }
        JsonNode r = cancelRpc(userId, reason, false);
        if (r.path("changed").asBoolean(false)) {
            String expires = time(r.path("endsAt").asString(null));
            push(r.path("token").asString(""),
                    "Đã dừng gia hạn gói " + String.join(", ", new java.util.LinkedHashSet<>(texts(r.path("subscriptions"), "packageName"))),
                    "Quyền lợi của gói có hiệu lực đến " + expires + ".",
                    Map.of("type", CANCELLED), SubscriptionService.CHANNEL);
        }
        return impact(r);
    }

    private JsonNode cancelRpc(String userId, String reason, boolean dryRun) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("p_user", userId);
        args.put("p_reason", reason);
        args.put("p_dry_run", dryRun);
        try {
            return rpc("cancel_subscription", args);
        } catch (PostgrestException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (m.startsWith("conflict:")) throw new HttpError(HttpStatus.CONFLICT, "no active subscription");
            if (m.startsWith("invalid:")) throw HttpError.badRequest("reason too long");
            throw e;
        }
    }

    /** Only what the confirm dialog needs: never tokens, never other people's bookings. */
    private static Map<String, Object> impact(JsonNode r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("packages", texts(r.path("subscriptions"), "packageName"));
        out.put("endsAt", r.path("endsAt").asText(null));
        out.put("lockedMembers", texts(r.path("lockedMembers"), null));
        out.put("frozenGroups", texts(r.path("frozenGroups"), null));
        out.put("bookingsCancelled", r.path("bookings").size());
        return out;
    }

    private static List<String> texts(JsonNode array, String field) {
        List<String> out = new ArrayList<>();
        for (JsonNode n : array) out.add((field == null ? n : n.path(field)).asString(""));
        return out;
    }

    private int notifyBookings(JsonNode bookings) {
        for (JsonNode b : bookings) {
            String id = b.path("bookingId").asString("");
            String time = time(b.path("startsAt").asString(null));
            push(b.path("patientToken").asString(""), "Lịch hẹn đã bị huỷ",
                    b.path("pharmacistName").asString("Dược sĩ") + " · " + time + " · Gói Gold đã kết thúc",
                    Map.of("type", BOOKING_CANCELLED, "bookingId", id, "role", "PATIENT"), BOOKINGS_CHANNEL);
            push(b.path("pharmacistToken").asString(""), "Lịch hẹn đã bị huỷ",
                    b.path("patientName").asString("Bệnh nhân") + " · " + time + " · bệnh nhân không còn gói Gold",
                    Map.of("type", BOOKING_CANCELLED, "bookingId", id, "role", "PHARMACIST"), BOOKINGS_CHANNEL);
        }
        return bookings.size();
    }

    /** Best effort: the state already changed in SQL; a lost push only means the user learns it in the app. */
    private boolean push(String token, String title, String body, Map<String, String> data, String channel) {
        if (token == null || token.isBlank()) return false;
        try {
            return fcm.send(new Notification(token, title, body, data, channel));
        } catch (RuntimeException e) {
            log.warn("[subscriptions] push {} failed: {}", data.get("type"), e.getMessage());
            return false;
        }
    }

    private static String time(String iso) {
        try {
            return iso == null ? "" : TIME.format(OffsetDateTime.parse(iso));
        } catch (RuntimeException e) {
            return "";
        }
    }

    private JsonNode rpc(String function, Map<String, Object> args) {
        JsonNode body = supabase.asAdmin().post()
                .uri("/rest/v1/rpc/" + function)
                .contentType(MediaType.APPLICATION_JSON)
                .body(args)
                .retrieve().body(JsonNode.class);
        if (body == null) throw new IllegalStateException(function + " returned no body");
        return body;
    }
}
