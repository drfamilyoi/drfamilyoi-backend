package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationFailure;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** DFOI-232 scheduled consultation bookings. All rules live in the {@code consultation_booking_api} RPC (068). */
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

    public BookingService(SupabaseClients clients, FcmClient fcm) {
        this.clients = clients; this.fcm = fcm;
    }

    public JsonNode slots(Jwt jwt, String pharmacistId) {
        return call("slots", actor(jwt), Map.of("pharmacistId", uuid(pharmacistId).toString()));
    }

    public JsonNode create(Jwt jwt, String pharmacistId, String startsAt, String topic, String requestNote) {
        UUID actor = actor(jwt);
        Map<String, Object> args = new HashMap<>();
        args.put("pharmacistId", uuid(pharmacistId).toString());
        args.put("startsAt", instant(startsAt));
        args.put("topic", text(topic, 200, true));
        args.put("requestNote", text(requestNote, 2000, false));
        return withPush(call("create", actor, args));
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

    public JsonNode detail(Jwt jwt, String id) {
        return call("detail", actor(jwt), Map.of("id", uuid(id).toString()));
    }

    public JsonNode accept(Jwt jwt, String id) {
        return withPush(call("accept", actor(jwt), Map.of("id", uuid(id).toString())));
    }

    public JsonNode reject(Jwt jwt, String id, String reason) {
        UUID actor = actor(jwt);
        Map<String, Object> args = new HashMap<>();
        args.put("id", uuid(id).toString());
        args.put("reason", text(reason, 500, false));
        return withPush(call("reject", actor, args));
    }

    public JsonNode join(Jwt jwt, String id) {
        return call("join", actor(jwt), Map.of("id", uuid(id).toString()));
    }

    /** Cron: expires unanswered requests, then pushes the patient once per expired booking. */
    public Map<String, Object> sweep() {
        JsonNode data = call("sweep", null, Map.of());
        int notified = 0;
        for (JsonNode n : data.path("notify")) {
            String time = time(n.path("startsAt").asString(null));
            if (push(n.path("token").asString(null), "Yêu cầu đặt lịch đã hết hạn",
                    n.path("pharmacistName").asString("Dược sĩ") + " chưa phản hồi lịch " + time,
                    "BOOKING_EXPIRED", n.path("bookingId").asString(""))) notified++;
        }
        return Map.of("expired", data.path("expired").asInt(0), "notified", notified);
    }

    /**
     * DFOI-308: a paid booking is created by {@code confirm_payment}, not by {@link #create}; this sends the
     * pharmacist the same BOOKING_REQUESTED push. {@code patientName}/{@code startsAt} are read from
     * {@code notify} when present; otherwise the body falls back like {@link #withPush} does.
     */
    public void notifyRequested(JsonNode notify, String bookingId) {
        push(notify.path("token").asString(null), "Yêu cầu đặt lịch mới",
                notify.path("patientName").asString("Bệnh nhân") + " · " + time(notify.path("startsAt").asString(null)),
                "BOOKING_REQUESTED", bookingId);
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
                case "BOOKING_REQUESTED" -> {
                    title = "Yêu cầu đặt lịch mới";
                    body = booking.path("patientName").asString("Bệnh nhân") + " · " + time;
                }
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
        if (token == null || token.isBlank()) return false;
        try {
            return fcm.send(new Notification(token, title, body, Map.of("type", type, "bookingId", bookingId), CHANNEL));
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
        JsonNode result;
        try {
            Map<String, Object> body = new HashMap<>();
            body.put("p_operation", operation);
            body.put("p_actor", actor);
            body.put("p_arguments", args);
            result = clients.asAdmin().post().uri("/rest/v1/rpc/consultation_booking_api")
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

    private static UUID actor(Jwt jwt) {
        if (jwt == null) throw new ConsultationFailure(401, 1101, "unauthenticated");
        return uuid(jwt.getSubject());
    }

    private static UUID uuid(String value) {
        if (value == null || !value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))
            throw invalid("canonical UUID required");
        return UUID.fromString(value);
    }

    private static String instant(String value) {
        try { return OffsetDateTime.parse(value).toInstant().toString(); }
        catch (DateTimeParseException | NullPointerException e) { throw invalid("invalid startsAt"); }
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
