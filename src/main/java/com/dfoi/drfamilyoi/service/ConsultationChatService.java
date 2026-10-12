package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.*;
import com.dfoi.drfamilyoi.dto.request.ConsultationMessageRequest;
import com.dfoi.drfamilyoi.dto.response.ConsultationChatDtos.*;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;

@Service
public class ConsultationChatService {
    private final ConsultationRepository repository;
    private final ConsultationChatNotificationService notifications;
    private final ObjectMapper json;
    public ConsultationChatService(ConsultationRepository repository, ConsultationChatNotificationService notifications,
                                   ObjectMapper json) {
        this.repository = repository; this.notifications = notifications; this.json = json;
    }
    public Sent send(Jwt jwt, String id, ConsultationMessageRequest body) {
        UUID actor = actor(jwt), session = uuid(id);
        if (body == null) throw invalid("message required");
        UUID message = uuid(body.id());
        if (body.messageType() != null && !body.messageType().equals("TEXT")) throw invalid("TEXT required");
        String content = body.content();
        if (content == null || content.isBlank() || content.indexOf('\0') >= 0
                || content.codePointCount(0, content.length()) > 4000) throw invalid("invalid message content");
        // Do not trim: equality on retries is against the exact accepted content.
        Sent saved = call("send_message", actor, Map.of("id",session,"messageId",message,"content",content), Sent.class);
        // The single RPC has returned after durable commit. Even a provider/lease failure preserves success.
        try { notifications.tryMessage(actor, session, message); }
        catch (RuntimeException ignored) { /* Durable message remains retrievable; no private data logging. */ }
        return saved;
    }
    public History history(Jwt jwt, String id, String after, int limit) {
        UUID actor = actor(jwt), session = uuid(id);
        if (after == null) after = "0";
        if (limit < 1 || limit > 100 || !after.matches("0|[1-9][0-9]{0,18}"))
            throw invalid("invalid message page");
        try { Long.parseLong(after); } catch (NumberFormatException e) { throw invalid("invalid message cursor"); }
        return call("message_history", actor, Map.of("id",session,"after",after,"limit",limit), History.class);
    }
    private <T> T call(String op, UUID actor, Map<String,Object> args, Class<T> type) {
        JsonNode result;
        try { result = repository.call(op, actor, args); }
        catch (RuntimeException e) { throw unavailable(); }
        if (result == null || !result.has("code")) throw unavailable();
        if (result.path("code").asInt() != 0)
            throw new ConsultationFailure(result.path("httpStatus").asInt(502), result.path("code").asInt(),
                    result.path("message").asString("chat request failed"));
        try { return json.treeToValue(result.path("data"), type); }
        catch (RuntimeException e) { throw unavailable(); }
    }
    private static UUID actor(Jwt jwt) {
        if (jwt == null) throw new ConsultationFailure(401,1101,"unauthenticated");
        return uuid(jwt.getSubject());
    }
    private static UUID uuid(String value) {
        if (value == null || !value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))
            throw invalid("canonical UUID required");
        return UUID.fromString(value);
    }
    private static ConsultationFailure invalid(String message) { return new ConsultationFailure(400,4001,message); }
    private static ConsultationFailure unavailable() { return new ConsultationFailure(502,4008,"consultation service unavailable"); }
}
