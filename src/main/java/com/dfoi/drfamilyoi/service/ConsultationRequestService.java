package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.*;
import com.dfoi.drfamilyoi.dto.request.ConsultationRequest;
import com.dfoi.drfamilyoi.dto.response.ConsultationDtos.*;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.time.Instant;
import java.time.format.DateTimeParseException;

@Service
public class ConsultationRequestService {
    private final ConsultationRepository repository;
    private final ConsultationEligibility eligibility;
    private final ConsultationNotificationService notifications;
    private final ObjectMapper json;
    public ConsultationRequestService(ConsultationRepository repository, ConsultationEligibility eligibility,
            ConsultationNotificationService notifications, ObjectMapper json) {
        this.repository = repository; this.eligibility = eligibility; this.notifications = notifications; this.json = json;
    }
    public Directory directory(Jwt jwt, int limit, String afterId) {
        return convert(call("directory", actor(jwt), page(limit, afterId)), Directory.class);
    }
    public PublicPharmacistProfile pharmacistProfile(Jwt jwt, String id, int offset) {
        if (offset < 0 || offset > 10000) throw invalid("invalid review offset");
        return convert(call("profile", actor(jwt), Map.of("id", uuid(id), "offset", offset)),
                PublicPharmacistProfile.class);
    }
    public Sessions list(Jwt jwt, int limit, String afterId, String status) {
        Map<String, Object> args = page(limit, afterId);
        if (status != null) {
            try { args.put("status", Status.valueOf(status).name()); }
            catch (IllegalArgumentException e) { throw invalid("invalid status"); }
        }
        return convert(call("list", actor(jwt), args), Sessions.class);
    }
    public Detail detail(Jwt jwt, String id) {
        return convert(call("detail", actor(jwt), Map.of("id", uuid(id))), Detail.class);
    }
    public Detail create(Jwt jwt, ConsultationRequest request) {
        UUID patient = actor(jwt);
        if (request == null) throw invalid("request required");
        UUID pharmacist = uuid(request.pharmacistId());
        String topic = text(request.topic(), 200, true);
        String note = text(request.requestNote(), 2000, false);
        ConsultationEligibility.Decision decision;
        try { decision = eligibility.check(patient); }
        catch (RuntimeException e) { throw new ConsultationFailure(503, 4003, "eligibility unavailable"); }
        if (decision == ConsultationEligibility.Decision.DENIED)
            throw new ConsultationFailure(403, 4002, "Gold Health coverage required");
        if (decision != ConsultationEligibility.Decision.ALLOWED)
            throw new ConsultationFailure(503, 4003, "eligibility unavailable");
        Map<String, Object> args = new HashMap<>();
        args.put("pharmacistId", pharmacist); args.put("topic", topic); args.put("requestNote", note);
        JsonNode saved = call("create", patient, args);
        Detail detail = convert(saved, Detail.class);
        // The RPC has committed the session AND its outbox event before attempting FCM.
        notifications.trySession(detail.session().id());
        return detail;
    }
    public Detail cancel(Jwt jwt, String id) {
        JsonNode saved = call("cancel", actor(jwt), Map.of("id", uuid(id)));
        Detail detail = convert(saved, Detail.class);
        notifications.trySession(detail.session().id());
        return detail;
    }
    public PendingInbox pending(Jwt jwt, int limit, String afterCreatedAt, String afterId) {
        Map<String, Object> args = page(limit, afterId);
        if ((afterCreatedAt == null) != (afterId == null)) throw invalid("both inbox cursor fields required");
        if (afterCreatedAt != null) {
            try {
                Instant time = Instant.parse(afterCreatedAt);
                // PostgreSQL stores microseconds; reject values that would round across a cursor boundary.
                if (time.getNano() % 1000 != 0) throw invalid("cursor requires microsecond precision");
                args.put("afterCreatedAt", time.toString());
            } catch (DateTimeParseException e) { throw invalid("invalid inbox cursor time"); }
        }
        return convert(call("pending", actor(jwt), args), PendingInbox.class);
    }
    public Detail accept(Jwt jwt, String id) { return transition("accept", jwt, id); }
    public Detail reject(Jwt jwt, String id) { return transition("reject", jwt, id); }
    private Detail transition(String operation, Jwt jwt, String id) {
        Detail detail = convert(call(operation, actor(jwt), Map.of("id", uuid(id))), Detail.class);
        // Exactly one logical event is saved with the transition by the RPC, before this best-effort send.
        notifications.trySession(detail.session().id());
        return detail;
    }
    private JsonNode call(String operation, UUID actor, Map<String, Object> args) {
        JsonNode result;
        try { result = repository.call(operation, actor, args); }
        catch (RuntimeException e) { throw new ConsultationFailure(502, 4008, "consultation service unavailable"); }
        if (result == null || !result.has("code")) throw new ConsultationFailure(502, 4008, "consultation service unavailable");
        int code = result.path("code").asInt();
        if (code != 0) throw new ConsultationFailure(result.path("httpStatus").asInt(502), code,
                result.path("message").asString("consultation request failed"));
        return result.path("data");
    }
    private <T> T convert(JsonNode data, Class<T> type) {
        try { return json.treeToValue(data, type); }
        catch (RuntimeException e) { throw new ConsultationFailure(502, 4008, "consultation service unavailable"); }
    }
    private static Map<String, Object> page(int limit, String afterId) {
        if (limit < 1 || limit > 100) throw invalid("limit must be between 1 and 100");
        Map<String, Object> args = new HashMap<>(); args.put("limit", limit);
        if (afterId != null) args.put("afterId", uuid(afterId));
        return args;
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
            throw invalid("invalid topic or request note length");
        return value.isEmpty() ? null : value;
    }
    private static ConsultationFailure invalid(String message) { return new ConsultationFailure(400, 4001, message); }
}
