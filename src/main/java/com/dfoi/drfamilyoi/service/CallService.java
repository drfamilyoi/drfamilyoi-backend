package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.call.ZegoCallback;
import com.dfoi.drfamilyoi.call.ZegoProperties;
import com.dfoi.drfamilyoi.call.ZegoToken;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.Notification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.args;
import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.uuid;

/**
 * Voice / video calls in a consultation (DFOI-56, DFOI-255), over ZegoCloud. Every rule is in migration 072
 * (Flutter repo): who may call, one open call per session, and the only writes to {@code call_records}.
 *
 * The app gets a token for exactly one room (the call id) and can end a call, never prolong it.
 * {@code connected_at} comes only from ZegoCloud's own room-login callbacks, once both sides are in, and
 * {@code ended_at} from the first of: a room-logout callback, the app hanging up, the consultation ending —
 * so the payable duration ({@code payable_calls}, migration 061) is never the client's word.
 */
@Service
public class CallService {

    private static final Logger log = LoggerFactory.getLogger(CallService.class);
    /** Android channel the app creates at startup. */
    public static final String CHANNEL = "calls";
    public static final String INCOMING = "INCOMING_CALL";
    public static final String ENDED = "CALL_ENDED";
    /** DFOI-362: one of the callee's devices answered; the others stop ringing. Data-only. */
    public static final String ANSWERED = "CALL_ANSWERED";
    private static final Pattern DEVICE = Pattern.compile("[A-Za-z0-9_-]{8,64}");

    static final String SESSION_ENDED_TITLE = "Phiên tư vấn đã kết thúc";

    private final ConsultationRpc rpc;
    private final FcmClient fcm;
    private final ZegoProperties zego;
    private final Inbox inbox;

    public CallService(ConsultationRpc rpc, FcmClient fcm, ZegoProperties zego, Inbox inbox) {
        this.rpc = rpc;
        this.fcm = fcm;
        this.zego = zego;
        this.inbox = inbox;
    }

    /** Caller starts a call: a token for them, a push for the other side. */
    public Map<String, Object> start(String actor, String session, String type) {
        requireConfigured();
        JsonNode r = rpc.call("call_start", args("p_actor", actor, "p_session", uuid(session, "consultation id"),
                "p_type", type));
        String callId = r.path("call_id").asString();
        String callType = r.path("type").asString();
        String callerName = r.path("caller_name").asString("");
        String name = callerName.isBlank() ? "Bên kia" : callerName;
        Map<String, String> data = new LinkedHashMap<>(Map.of("type", INCOMING, "callId", callId,
                "sessionId", r.path("session_id").asString(), "callType", callType, "callerName", name));
        String callee = r.path("callee_id").asString("");
        if (!callee.isBlank()) data.put("calleeId", callee);
        // Every registered device of the callee (migration 091) gets data only: the app builds the ringing
        // notification itself, so it can take it away when another device answers and stay silent when this
        // device's account isn't the callee. One dead token doesn't stop the rest.
        Set<String> devices = tokens(r, "callee_tokens", null);
        boolean rings = false;
        for (String token : devices) rings |= ring(Notification.dataOnly(token, data));
        // An app older than 091 has no device row: Android shows this one itself, as before.
        String legacy = r.path("callee_token").asString("");
        if (!legacy.isBlank() && !devices.contains(legacy)) {
            rings |= ring(new Notification(legacy, "Cuộc gọi đến",
                    name + " đang gọi " + ("VIDEO".equals(callType) ? "video" : "thoại") + " cho bạn", data, CHANNEL));
        }
        if (!rings) {
            // Nobody's phone can ring: close the row now (else the session is blocked for 90 s) and tell the
            // caller instead of letting them wait out the 45 s timeout. No CALL_ENDED: there is no device to tell.
            rpc.call("call_end", args("p_actor", actor, "p_call", callId));
            String role = r.path("callee_role").asString("");
            throw new HttpError(HttpStatus.UNPROCESSABLE_CONTENT, role.isBlank() ? "callee unreachable" : "callee unreachable " + role);
        }
        return joinInfo(callId, r.path("session_id").asString(), callType, actor);
    }

    /**
     * false only when the callee certainly can't ring: no push address, or FCM says it's dead. A broken sender
     * (FCM down, bad config) is not the callee's fault, so the call goes ahead as before.
     */
    private boolean ring(Notification n) {
        if (n.token().isBlank()) return false;
        try {
            return fcm.send(n);
        } catch (RuntimeException e) {
            log.warn("[call/push] {} {}", INCOMING, e.getClass().getSimpleName());
            return true;
        }
    }

    /**
     * The callee answers, or either side asks again for a token (app restarted, token expired). The callee's
     * first answering device wins the call (migration 091); another device of theirs gets 409 and the rest are
     * told {@code CALL_ANSWERED} so they stop ringing.
     */
    public Map<String, Object> join(String actor, String call, String device) {
        requireConfigured();
        String callId = uuid(call, "call id");
        JsonNode r = rpc.call("call_join", withDevice(args("p_actor", actor, "p_call", callId), device));
        String answeredOn = r.path("device").asString("");
        for (String token : tokens(r, "answered_tokens", null)) {
            push(Notification.dataOnly(token, Map.of("type", ANSWERED, "callId", callId, "deviceId", answeredOn)), ANSWERED);
        }
        return joinInfo(r.path("call_id").asString(), r.path("session_id").asString(), r.path("type").asString(), actor);
    }

    /**
     * Hang up or decline. Idempotent; every device of both sides gets a data-only push to stop ringing, unless
     * already told. A device that lost the answer race can't end the winner's call (migration 091).
     */
    public Map<String, Object> end(String actor, String call, String device) {
        return end(actor, call, device, null);
    }

    /** DFOI-370: {@code reason = BUSY} when the callee's device dropped the ring because it is in another call. */
    public Map<String, Object> end(String actor, String call, String device, String reason) {
        String callId = uuid(call, "call id");
        JsonNode r = rpc.call("call_end", withDevice(args("p_actor", actor, "p_call", callId), device));
        pushEnded(r, callId, "BUSY".equals(reason) ? "BUSY" : null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("callId", r.path("call_id").asString());
        out.put("endedAt", r.path("ended_at").asString(null));
        return out;
    }

    /** DFOI-367: every call of the session, oldest first, with a server-side outcome (migration 097). */
    public JsonNode log(String actor, String session) {
        return rpc.call("consultation_calls", args("p_actor", actor, "p_session", uuid(session, "consultation id")));
    }

    /** DFOI-377: the patient's "Gia hạn" — one more plan call, one more period (migration 099). */
    public JsonNode extend(String actor, String session) {
        return rpc.call("plan_call_extend", args("p_actor", actor, "p_session", uuid(session, "consultation id")));
    }

    /**
     * {@code POST /jobs/plan-calls}, every minute: calls past their plan limit are closed at the limit and both sides
     * told CALL_ENDED. Free and plan consultations that reach an idle or plan timeout are completed
     * and both sides are told CONSULT_ENDED. Never throws per push.
     */
    public Map<String, Object> timeouts() {
        JsonNode r = rpc.call("claim_plan_call_timeouts", args());
        int calls = 0, sessions = 0;
        for (JsonNode c : r.path("endedCalls")) {
            calls++;
            for (JsonNode t : c.path("tokens")) {
                push(Notification.dataOnly(t.asString(""), Map.of("type", ENDED, "callId", c.path("callId").asString())), ENDED);
            }
        }
        for (JsonNode s : r.path("endedSessions")) {
            sessions++;
            String id = s.path("sessionId").asString();
            String body = "FREE_IDLE_TIMEOUT".equals(s.path("reason").asString())
                    ? "Phiên tư vấn tự động kết thúc sau 5 phút không có cuộc gọi hoặc tin nhắn."
                    : "Đã hết thời gian của lượt gọi.";
            for (String side : new String[] {"patientTokens", "pharmacistTokens"}) {
                Map<String, String> data = Map.of("type", ConsultationWorkspaceService.ENDED, "sessionId", id,
                        "role", side.startsWith("patient") ? "PATIENT" : "PHARMACIST");
                // One inbox row per person (089 finds them from sessionId + role), not one per device,
                // and also for someone with no registered device. The pushes below then skip the inbox.
                inbox.record(null, null, SESSION_ENDED_TITLE, body, data);
                for (JsonNode t : s.path(side)) {
                    push(new Notification(t.asString(""), SESSION_ENDED_TITLE, body, data,
                            ConsultationWorkspaceService.CHANNEL), ConsultationWorkspaceService.ENDED, false);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("endedCalls", calls);
        out.put("endedSessions", sessions);
        out.put("expiredRequests", r.path("expiredRequests").asInt(0)); // DFOI-376 (103): quick-match requests past 3 min
        return out;
    }

    /**
     * ZegoCloud's server callback. 401 on a bad signature, before anything is read or written; 2xx for every
     * verified callback, recorded or not (anything else makes ZegoCloud retry). A database failure is a 5xx on
     * purpose: then the retry is wanted.
     */
    public HttpStatus callback(Map<String, String> fields) {
        if (!zego.callbackConfigured()) throw new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "calls not available");
        if (!ZegoCallback.verify(zego.callbackSecret(), fields, Instant.now())) return HttpStatus.UNAUTHORIZED;
        Optional<ZegoCallback.Event> event = ZegoCallback.event(fields);
        event.ifPresent(e -> pushEnded(rpc.call("call_event", args("p_call", e.callId(), "p_user", e.userId(),
                "p_event", e.kind(), "p_at", e.at() == null ? null : e.at().toString())), e.callId()));
        return HttpStatus.OK;
    }

    /**
     * {@code other_token} is present only for whichever of {@code call_end} / a room-logout callback claimed
     * {@code end_notified_at} first (migration 074), so the other side hears {@code CALL_ENDED} exactly once
     * however the two race (DFOI-306).
     */
    private void pushEnded(JsonNode r, String callId) {
        pushEnded(r, callId, null);
    }

    private void pushEnded(JsonNode r, String callId, String reason) {
        if (r == null) return;
        Map<String, String> data = reason == null ? Map.of("type", ENDED, "callId", callId)
                : Map.of("type", ENDED, "callId", callId, "reason", reason);
        for (String token : tokens(r, "end_tokens", "other_token")) {
            push(Notification.dataOnly(token, data), ENDED);
        }
    }

    /** {@code many} (091) when the database has it, else the single pre-091 {@code one}; blanks dropped. */
    static Set<String> tokens(JsonNode r, String many, String one) {
        Set<String> out = new LinkedHashSet<>();
        JsonNode list = r.path(many);
        if (list.isArray()) {
            list.forEach(t -> { if (!t.asString("").isBlank()) out.add(t.asString()); });
        } else if (one != null && !r.path(one).asString("").isBlank()) {
            out.add(r.path(one).asString());
        }
        return out;
    }

    /** Old apps send no device: then the pre-091 call shape. A device id needs migration 091. */
    private static Map<String, Object> withDevice(Map<String, Object> args, String device) {
        if (device == null || device.isBlank()) return args;
        if (!DEVICE.matcher(device).matches()) throw HttpError.badRequest("invalid device id");
        args.put("p_device", device);
        return args;
    }

    private Map<String, Object> joinInfo(String callId, String sessionId, String type, String userId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("callId", callId);
        out.put("sessionId", sessionId);
        out.put("type", type);
        out.put("roomId", callId);
        out.put("appId", zego.appId());
        out.put("userId", userId);
        out.put("token", ZegoToken.forRoom(zego.appId(), zego.serverSecret(), userId, callId));
        return out;
    }

    private void requireConfigured() {
        if (!zego.configured()) throw new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "calls not available");
    }

    private void push(Notification n, String type) {
        push(n, type, true);
    }

    /** {@code recordInbox} false: the caller already wrote the one inbox row for this person. */
    private void push(Notification n, String type, boolean recordInbox) {
        if (n.token().isBlank()) return;
        try {
            if (recordInbox) fcm.send(n);
            else fcm.send(n, false);
        } catch (RuntimeException e) {
            log.warn("[call/push] {} {}", type, e.getClass().getSimpleName());
        }
    }
}
