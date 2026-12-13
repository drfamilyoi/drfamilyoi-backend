package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.cache.JsonCache;
import com.dfoi.drfamilyoi.consultation.ConsultationFailure;
import com.dfoi.drfamilyoi.consultation.ConsultationFees;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** DFOI-232 scheduled consultation bookings. Rules live in the {@code consultation_booking_api} RPC (068) and, for free bookings with a trial/plan call, {@code plan_booking_create} (106). */
@Service
public class BookingService {
    private static final Logger log = LoggerFactory.getLogger(BookingService.class);
    private static final Set<String> STATUSES = Set.of("REQUESTED", "CONFIRMED", "REJECTED", "EXPIRED", "CANCELLED");
    private static final Set<String> SORTS = Set.of("startsAt", "createdAt");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM")
            .withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
    private static final String CHANNEL = "bookings";

    private final SupabaseClients clients;
    private final FcmClient fcm;
    private final ConsultationFees fees;
    private final Inbox inbox;

    /**
     * DFOI-491: {@code GET /slots} is cached per pharmacist for {@link #SLOTS_TTL} (S55 reads it on open, on resume
     * and after every refusal). Every booking change this service sees bumps {@link #SLOTS_GENERATION}, which drops
     * all cached slots; changes made elsewhere (schedule edits in Supabase, hold expiry, the expiry job) are bounded
     * by the TTL. A stale slot only costs a 409/4101 when booking it, which S55 already handles by reloading.
     */
    public static final Duration SLOTS_TTL = Duration.ofSeconds(15);
    public static final String SLOTS_GENERATION = JsonCache.key("slotsgen", "all");
    private JsonCache cache = JsonCache.OFF;

    @Autowired(required = false)
    void setCache(JsonCache cache) {
        this.cache = cache;
    }

    /** Drops every cached {@code /slots} answer. */
    public void slotsChanged() {
        cache.bump(SLOTS_GENERATION);
    }

    public BookingService(SupabaseClients clients, FcmClient fcm, ConsultationFees fees, Inbox inbox) {
        this.clients = clients; this.fcm = fcm; this.fees = fees; this.inbox = inbox;
    }

    /** The free slots (068) plus, DFOI-308, the {@code fee} one of them costs (null: the pharmacist has no price). */
    public JsonNode slots(Jwt jwt, String pharmacistId) {
        String id = uuid(pharmacistId).toString();
        UUID actor = actor(jwt);
        // The free slots do not depend on the viewer (068 only checks the account exists, which the JWT and the
        // revoked-session filter already did), so one entry serves every patient looking at this pharmacist.
        String key = JsonCache.key("slots", cache.generation(SLOTS_GENERATION), id);
        JsonNode data = cache.get(key, SLOTS_TTL, () -> call("slots", actor, Map.of("pharmacistId", id)));
        if (data instanceof ObjectNode obj) {
            JsonNode fee = fees.of(List.of(id)).get(id);
            if (fee == null) obj.putNull("fee"); else obj.set("fee", fee);
        }
        return data;
    }

    public JsonNode list(Jwt jwt, String status, String sort) {
        Map<String, Object> args = new HashMap<>();
        if (status != null) {
            if (!STATUSES.contains(status)) throw invalid("invalid status");
            args.put("status", status);
        }
        if (sort != null) {
            if (!SORTS.contains(sort)) throw invalid("invalid sort");
            args.put("sort", sort);
        }
        return call("list", actor(jwt), args);
    }

    public JsonNode closed(Jwt jwt, String sort, String cursor, int limit) {
        if (!SORTS.contains(sort) || limit < 1 || limit > 50) {
            throw invalid("invalid page");
        }
        Map<String, Object> args = new HashMap<>();
        args.put("p_actor", actor(jwt));
        args.put("p_sort", sort);
        args.put("p_limit", limit);
        if (cursor != null) args.put("p_after", uuid(cursor));
        return rpc("consultation_closed_booking_page", args);
    }

    public JsonNode detail(Jwt jwt, String id) {
        return call("detail", actor(jwt), Map.of("id", uuid(id).toString()));
    }

    public JsonNode accept(Jwt jwt, String id) {
        try {
            return withPush(call("accept", actor(jwt), Map.of("id", uuid(id).toString())));
        } finally {
            slotsChanged();
        }
    }

    public JsonNode reject(Jwt jwt, String id, String reason) {
        UUID actor = actor(jwt);
        Map<String, Object> args = new HashMap<>();
        args.put("id", uuid(id).toString());
        args.put("reason", text(reason, 500, false));
        try {
            return withPush(call("reject", actor, args));
        } finally {
            slotsChanged();
        }
    }

    public JsonNode join(Jwt jwt, String id) {
        return call("join", actor(jwt), Map.of("id", uuid(id).toString()));
    }

    /** 188: cancel (patient: requested or confirmed; pharmacist: confirmed, reason required — the database decides). */
    public JsonNode cancel(Jwt jwt, String id, String reason) {
        Map<String, Object> args = new HashMap<>();
        args.put("id", uuid(id).toString());
        args.put("reason", text(reason, 500, false));
        return change("cancel", actor(jwt), args);
    }

    /** 188: patient + requested moves the request; anything else opens the one proposal the other side answers. */
    public JsonNode reschedule(Jwt jwt, String id, String startsAt) {
        return change("reschedule", actor(jwt), Map.of("id", uuid(id).toString(), "startsAt", instant(startsAt)));
    }

    public JsonNode answer(Jwt jwt, String id, String proposalId, Boolean accept) {
        if (accept == null) throw invalid("accept required");
        return change("answer", actor(jwt), Map.of("id", uuid(id).toString(),
                "proposalId", uuid(proposalId).toString(), "accept", accept));
    }

    public JsonNode withdraw(Jwt jwt, String id, String proposalId) {
        return change("withdraw", actor(jwt), Map.of("id", uuid(id).toString(),
                "proposalId", uuid(proposalId).toString()));
    }

    private JsonNode change(String operation, UUID actor, Map<String, Object> args) {
        Map<String, Object> body = new HashMap<>();
        body.put("p_operation", operation);
        body.put("p_actor", actor);
        body.put("p_arguments", args);
        try {
            return withChangePush(rpc("consultation_booking_change", body));
        } finally {
            slotsChanged(); // a freed, moved or proposed slot must not come from the /slots cache
        }
    }

    /** Pushes the other participant (best effort, with their role so the app opens p47 or S51) and drops {@code notify}. */
    private JsonNode withChangePush(JsonNode data) {
        JsonNode n = data.path("notify");
        if (data instanceof ObjectNode obj) obj.remove("notify");
        String type = n.path("type").asString("");
        if (type.isEmpty()) return data;
        try {
            String who = n.path("actorName").asString("");
            String time = time(n.path("startsAt").asString(null));
            String reason = n.path("reason").asString("");
            String title, body;
            switch (type) {
                case "BOOKING_CANCELLED" -> {
                    title = "Lịch hẹn đã bị huỷ";
                    body = who + " đã huỷ lịch " + time + (reason.isBlank() ? "" : " · " + reason);
                }
                case "BOOKING_REQUESTED" -> {
                    title = "Yêu cầu đặt lịch đổi giờ";
                    body = who + " · " + time;
                }
                case "BOOKING_CHANGE_PROPOSED" -> {
                    title = "Đề nghị đổi giờ hẹn";
                    body = who + " đề nghị chuyển sang " + time + ". Bạn cần trả lời.";
                }
                case "BOOKING_CHANGE_ACCEPTED" -> {
                    title = "Đã đổi giờ hẹn";
                    body = who + " đồng ý chuyển sang " + time;
                }
                case "BOOKING_CHANGE_DECLINED" -> {
                    title = "Đề nghị đổi giờ không được nhận";
                    body = who + " giữ giờ hẹn cũ " + time;
                }
                default -> { return data; }
            }
            push(n.path("token").asString(null), title, body, type, data.path("booking").path("id").asString(""),
                    n.path("role").asString(null));
        } catch (RuntimeException e) {
            log.warn("booking change push skipped: {}", e.toString());
        }
        return data;
    }

    /** Cron: expires unanswered requests, then pushes the patient once per expired booking. */
    public Map<String, Object> sweep() {
        JsonNode data = call("sweep", null, Map.of());
        if (data.path("expired").asInt(0) > 0) slotsChanged();
        int notified = 0;
        for (JsonNode n : data.path("notify")) {
            String time = time(n.path("startsAt").asString(null));
            if (push(n.path("token").asString(null), "Yêu cầu đặt lịch đã hết hạn",
                    n.path("pharmacistName").asString("Dược sĩ") + " chưa phản hồi lịch " + time,
                    "BOOKING_EXPIRED", n.path("bookingId").asString(""))) notified++;
        }
        return Map.of("expired", data.path("expired").asInt(0), "notified", notified);
    }

    /** 106: free booking with a trial/plan call; pushes BOOKING_REQUESTED to the pharmacist like a paid one. */
    public JsonNode createWithQuota(Jwt jwt, String pharmacistId, String startsAt, String topic, String note) {
        return createWithQuota(jwt, pharmacistId, startsAt, topic, note, null);
    }

    public JsonNode createWithQuota(Jwt jwt, String pharmacistId, String startsAt, String topic, String note,
                                    Long priceVersion) {
        return createWithQuota(jwt, pharmacistId, startsAt, topic, note, priceVersion, java.util.List.of());
    }

    /** DFOI-495: {@code attachmentIds} (≤ 5) are linked by {@code plan_booking_create} (176) only if the booking is made. */
    public JsonNode createWithQuota(Jwt jwt, String pharmacistId, String startsAt, String topic, String note,
                                    Long priceVersion, java.util.List<String> attachmentIds) {
        java.util.List<String> files = attachmentIds == null ? java.util.List.of() : attachmentIds;
        if (files.size() > 5) throw invalid("at most 5 attachments");
        java.util.List<String> fileIds = files.stream().map(f -> uuid(f).toString()).distinct().toList();
        UUID actor = actor(jwt);
        Map<String, Object> args = new HashMap<>();
        args.put("pharmacistId", uuid(pharmacistId).toString());
        args.put("startsAt", instant(startsAt));
        args.put("topic", text(topic, 200, true));
        args.put("requestNote", text(note, 2000, false));
        if (priceVersion != null) args.put("priceVersion", priceVersion);
        // Sent only when set, so a request without files is the same as before 176.
        if (!fileIds.isEmpty()) args.put("attachmentIds", fileIds);
        Map<String, Object> body = new HashMap<>();
        body.put("p_actor", actor);
        body.put("p_arguments", args);
        JsonNode data;
        try {
            data = rpc("plan_booking_create", body);
        } finally {
            // Also on a 409/4101: the slot S55 showed was taken, so its next read must not come from the cache.
            slotsChanged();
        }
        JsonNode notify = data.path("notify");
        if (data instanceof ObjectNode obj) obj.remove("notify");
        JsonNode booking = data.path("booking");
        pushRequested(notify.path("token").asString(null), booking.path("patientName").asString("Bệnh nhân"),
                booking.path("startsAt").asString(null), booking.path("id").asString(""));
        return data;
    }

    /**
     * DFOI-308: a paid booking is created by {@code confirm_payment} (free ones by {@link #createWithQuota});
     * this sends the pharmacist the BOOKING_REQUESTED push.
     */
    public void notifyRequested(JsonNode notify, String bookingId) {
        slotsChanged();
        pushRequested(notify.path("token").asString(null), notify.path("patientName").asString("Bệnh nhân"),
                notify.path("startsAt").asString(null), bookingId);
    }

    private void pushRequested(String token, String patientName, String startsAt, String bookingId) {
        push(token, "Yêu cầu đặt lịch mới", patientName + " · " + time(startsAt), "BOOKING_REQUESTED", bookingId);
    }

    /** Sends the push described by {@code notify} (best effort) and returns the data without it. */
    private JsonNode withPush(JsonNode data) {
        JsonNode notify = data.path("notify");
        if (data instanceof ObjectNode obj) obj.remove("notify");
        try {
            JsonNode booking = data.path("booking");
            String type = notify.path("type").asString("");
            String time = time(booking.path("startsAt").asString(null));
            String title, body;
            switch (type) {
                case "BOOKING_CONFIRMED" -> {
                    title = "Lịch hẹn đã được xác nhận";
                    body = booking.path("pharmacistName").asString("Dược sĩ") + " · " + time;
                }
                case "BOOKING_REJECTED" -> {
                    title = "Lịch hẹn bị từ chối";
                    String reason = booking.path("rejectReason").asString(null);
                    body = booking.path("pharmacistName").asString("Dược sĩ") + " · " + time
                            + (reason == null || reason.isBlank() ? "" : " · " + reason);
                }
                default -> { return data; }
            }
            push(notify.path("token").asString(null), title, body, type, booking.path("id").asString(""));
        } catch (RuntimeException e) {
            log.warn("booking push skipped: {}", e.toString());
        }
        return data;
    }

    private boolean push(String token, String title, String body, String type, String bookingId) {
        return push(token, title, body, type, bookingId, null);
    }

    private boolean push(String token, String title, String body, String type, String bookingId, String role) {
        Map<String, String> data = role == null
                ? Map.of("type", type, "bookingId", bookingId)
                : Map.of("type", type, "bookingId", bookingId, "role", role);
        if (token == null || token.isBlank()) {
            inbox.record(null, null, title, body, data);
            return false;
        }
        try {
            return fcm.send(new Notification(token, title, body, data, CHANNEL));
        } catch (RuntimeException e) {
            log.warn("booking push failed ({}): {}", type, e.toString());
            return false;
        }
    }

    private static String time(String iso) {
        try { return iso == null ? "" : TIME.format(OffsetDateTime.parse(iso)); }
        catch (DateTimeParseException e) { return ""; }
    }

    private JsonNode call(String operation, UUID actor, Map<String, Object> args) {
        Map<String, Object> body = new HashMap<>();
        body.put("p_operation", operation);
        body.put("p_actor", actor);
        body.put("p_arguments", args);
        return rpc("consultation_booking_api", body);
    }

    private JsonNode rpc(String function, Map<String, Object> body) {
        JsonNode result;
        try {
            result = clients.asAdmin().post().uri("/rest/v1/rpc/" + function)
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
        } catch (RuntimeException e) {
            throw new ConsultationFailure(502, 4008, "booking service unavailable");
        }
        if (result == null || !result.has("code")) throw new ConsultationFailure(502, 4008, "booking service unavailable");
        int code = result.path("code").asInt();
        if (code != 0) throw new ConsultationFailure(result.path("httpStatus").asInt(502), code,
                result.path("message").asString("booking request failed"));
        return result.path("data");
    }

    private static String instant(String value) {
        try { return OffsetDateTime.parse(value).toInstant().toString(); }
        catch (DateTimeParseException | NullPointerException e) { throw invalid("invalid startsAt"); }
    }

    private static UUID actor(Jwt jwt) {
        if (jwt == null) throw new ConsultationFailure(401, 1101, "unauthenticated");
        return uuid(jwt.getSubject());
    }

    private static UUID uuid(String value) {
        if (value == null || !value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))
            throw invalid("canonical UUID required");
        return UUID.fromString(value);
    }

    private static String text(String value, int max, boolean required) {
        if (value == null) { if (required) throw invalid("topic required"); return null; }
        value = value.strip();
        if ((required && value.isEmpty()) || value.codePointCount(0, value.length()) > max)
            throw invalid("invalid text length");
        return value.isEmpty() ? null : value;
    }

    private static ConsultationFailure invalid(String message) { return new ConsultationFailure(400, 4001, message); }
}
