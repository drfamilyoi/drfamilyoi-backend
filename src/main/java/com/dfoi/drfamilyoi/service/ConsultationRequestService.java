package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.*;
import com.dfoi.drfamilyoi.dto.response.ConsultationDtos.*;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import com.dfoi.drfamilyoi.cache.JsonCache;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.time.Instant;
import java.time.format.DateTimeParseException;

@Service
public class ConsultationRequestService {
    private final ConsultationRepository repository;
    private final ConsultationNotificationService notifications;
    private final ConsultationFees fees;
    private final ObjectMapper json;
    /** Directory pages per viewer, 30 s. on_duty is toggled straight in Supabase; the app re-reads with {@code fresh} when the 167 broadcast says so. */
    static final java.time.Duration DIRECTORY_TTL = java.time.Duration.ofSeconds(30);
    static final String DIRECTORY_GENERATION = "dir:generation";
    private JsonCache cache = JsonCache.OFF;
    @Autowired(required = false) void setCache(JsonCache cache) { this.cache = cache; }
    public ConsultationRequestService(ConsultationRepository repository, ConsultationNotificationService notifications,
            ConsultationFees fees, ObjectMapper json) {
        this.repository = repository; this.notifications = notifications; this.fees = fees; this.json = json;
    }
    public Directory directory(Jwt jwt, int limit, String afterId) {
        UUID actor = actor(jwt);
        Map<String, Object> args = page(limit, afterId);
        JsonNode data = cache.get(JsonCache.key("dir", "directory", cache.generation(DIRECTORY_GENERATION), actor, limit, afterId), DIRECTORY_TTL,
                () -> priced(call("directory", actor, args)));
        return convert(data, Directory.class);
    }
    public RankedDirectory rankedDirectory(Jwt jwt, int limit, String ranking, String cursor, String afterId) {
        return rankedDirectory(jwt, limit, ranking, cursor, afterId, false);
    }
    /**
     * DFOI-491: {@code fresh} skips the cached page and stores the new one. S31 asks for it right after the
     * {@code pharmacist-directory} Realtime broadcast (167) says a card changed (went on/off duty, new fee), so the
     * 30 s cache cannot hide the change it was just told about.
     */
    public RankedDirectory rankedDirectory(Jwt jwt, int limit, String ranking, String cursor, String afterId, boolean fresh) {
        if (!"ranked-v1".equals(ranking) || afterId != null || limit < 1 || limit > 100)
            throw invalid("invalid ranked directory query");
        Map<String, Object> args = new HashMap<>();
        args.put("limit", limit);
        if (cursor != null) {
            if (cursor.length() > 128 || cursor.isBlank()) throw invalid("invalid directory cursor");
            args.put("cursor", cursor);
        }
        UUID actor = actor(jwt);
        String key = JsonCache.key("dir", "ranked", cache.generation(DIRECTORY_GENERATION), actor, limit, cursor);
        java.util.function.Supplier<JsonNode> load = () -> priced(call("ranked_directory", actor, args));
        JsonNode data = fresh ? cache.refresh(key, DIRECTORY_TTL, load) : cache.get(key, DIRECTORY_TTL, load);
        return convert(data, RankedDirectory.class);
    }
    private JsonNode priced(JsonNode data) {
        List<String> ids = new ArrayList<>();
        for (JsonNode item : data.path("items")) ids.add(item.path("id").asString(""));
        Map<String, JsonNode> priced = fees.of(ids);
        for (JsonNode item : data.path("items")) withFee(item, priced.get(item.path("id").asString("")));
        return data;
    }
    public PublicPharmacistProfile pharmacistProfile(Jwt jwt, String id, int offset) {
        if (offset < 0 || offset > 10000) throw invalid("invalid review offset");
        UUID pharmacist = uuid(id);
        JsonNode data = call("profile", actor(jwt), Map.of("id", pharmacist, "offset", offset));
        withFee(data, fees.of(List.of(pharmacist.toString())).get(pharmacist.toString()));
        return convert(data, PublicPharmacistProfile.class);
    }
    /** DFOI-339: {@code fee: {feeVnd}}, or null when the pharmacist has no price. */
    private static void withFee(JsonNode item, JsonNode fee) {
        if (!(item instanceof ObjectNode obj)) return;
        if (fee == null) obj.putNull("fee"); else obj.set("fee", fee);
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
    private static ConsultationFailure invalid(String message) { return new ConsultationFailure(400, 4001, message); }
}
