package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.args;
import static com.dfoi.drfamilyoi.consultation.ConsultationRpc.uuid;

/**
 * Creates consultation requests and dispatches pushes. The database owns ranking, offer deadlines and acceptance.
 */
@Service
public class PlanCallService {

    private static final Logger log = LoggerFactory.getLogger(PlanCallService.class);
    /** To every on-duty pharmacist; tapping it opens p15. */
    public static final String REQUEST = "PLAN_CALL_REQUEST";
    /** To the patient once a pharmacist has accepted; tapping it opens the consultation chat. */
    public static final String ACCEPTED = "PLAN_CALL_ACCEPTED";

    /** Anti-spam: after a patient cancels a request, no new one for 30 seconds (Huy, 12/11). The app shows the same countdown. */
    public static final Duration COOLDOWN = Duration.ofSeconds(30);

    private final ConsultationRpc rpc;
    private final FcmClient fcm;
    private final Clock clock;
    private final Executor pushExecutor;
    /** When each patient last cancelled a request. One Render instance, so memory is enough; a restart forgets. */
    private final Map<String, Instant> lastCancelled = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public PlanCallService(ConsultationRpc rpc, FcmClient fcm) {
        this(rpc, fcm, Clock.systemUTC(), Thread::startVirtualThread);
    }

    public PlanCallService(ConsultationRpc rpc, FcmClient fcm, Clock clock) {
        this(rpc, fcm, clock, Runnable::run);
    }

    private PlanCallService(ConsultationRpc rpc, FcmClient fcm, Clock clock, Executor pushExecutor) {
        this.rpc = rpc;
        this.fcm = fcm;
        this.clock = clock;
        this.pushExecutor = pushExecutor;
    }

    /** 200 with the open request (an already open one comes back with {@code existing: true}); 409 with no calls left
     *  or (106) when the chosen pharmacist is not on duty. */
    public JsonNode create(String actor, String pharmacist) {
        return create(actor, pharmacist, null, null, null);
    }

    /**
     * (110) With the request sheet's topic (1–200), note (≤ 2000) and up to 5 already-uploaded attachment ids. They are
     * sent to the database only when present, so requests without a topic still work before migration 110 is run.
     */
    public JsonNode create(String actor, String pharmacist, String topic, String note, java.util.List<String> attachmentIds) {
        return create(actor, pharmacist, topic, note, attachmentIds, null, false, false);
    }

    /** (DFOI-443/454) Quoted-price routing, never free. */
    public JsonNode create(String actor, String pharmacist, String topic, String note, java.util.List<String> attachmentIds,
                           Long priceVersion, boolean autoVoice) {
        return create(actor, pharmacist, topic, note, attachmentIds, priceVersion, autoVoice, false);
    }

    /**
     * (132, DFOI-445) {@code free}: a free consultation — no pharmacist chosen, no quota, chat + voice only; the
     * database answers 409 {@code no free pharmacist} when no on-duty 0₫ / "Nhận khách hàng mới" pharmacist exists.
     * {@code priceVersion} / {@code autoVoice} (DFOI-443/454) are quoted-price routing and are mutually exclusive
     * with {@code free} in practice: a free request never carries a pharmacist, so it never carries a quote either.
     */
    public JsonNode create(String actor, String pharmacist, String topic, String note, java.util.List<String> attachmentIds,
                           Long priceVersion, boolean autoVoice, boolean free) {
        return create(actor, pharmacist, topic, note, attachmentIds, priceVersion, autoVoice, free, false);
    }

    /**
     * (168, DFOI-492) {@code quick}: "Tư vấn ngay" — the pharmacist is the server's own quote, not the patient's
     * choice. The database gives each pharmacist 30 seconds and passes the request along on timeout or decline.
     */
    public JsonNode create(String actor, String pharmacist, String topic, String note, java.util.List<String> attachmentIds,
                           Long priceVersion, boolean autoVoice, boolean free, boolean quick) {
        return create(actor, pharmacist, topic, note, attachmentIds, priceVersion, autoVoice, free, quick, null);
    }

    public JsonNode create(String actor, String pharmacist, String topic, String note, java.util.List<String> attachmentIds,
                           Long priceVersion, boolean autoVoice, boolean free, boolean quick, String previousQuickSearchId) {
        if (previousQuickSearchId != null && (!quick || priceVersion == null || free)) {
            throw com.dfoi.drfamilyoi.exception.HttpError.badRequest("previousQuickSearchId requires quoted quick search");
        }
        if (free && pharmacist != null)
            throw com.dfoi.drfamilyoi.exception.HttpError.badRequest("a free request has no pharmacistId");
        String chosen = pharmacist == null ? null : uuid(pharmacist, "pharmacist id");
        String subject = topic == null || topic.isBlank() ? null : topic.strip();
        String n = note == null || note.isBlank() ? null : note.strip();
        if (subject != null && subject.codePointCount(0, subject.length()) > 200)
            throw com.dfoi.drfamilyoi.exception.HttpError.badRequest("topic must be 1 to 200 characters");
        if (n != null && n.codePointCount(0, n.length()) > 2000)
            throw com.dfoi.drfamilyoi.exception.HttpError.badRequest("note must be at most 2000 characters");
        java.util.List<String> files = attachmentIds == null ? java.util.List.of() : attachmentIds;
        if (files.size() > 5) throw com.dfoi.drfamilyoi.exception.HttpError.badRequest("at most 5 attachments");
        for (String f : files) uuid(f, "attachment id");
        Instant now = clock.instant(), last = lastCancelled.get(actor);
        if (last != null && now.isBefore(last.plus(COOLDOWN))) {
            // 429 before the database: nothing is created and no pharmacist is pushed.
            throw new com.dfoi.drfamilyoi.exception.HttpError(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,
                    "too many requests");
        }

        JsonNode r;
        if (priceVersion != null) {
            if (free) throw com.dfoi.drfamilyoi.exception.HttpError.badRequest("a free request has no priceVersion");
            if (chosen == null || subject == null) {
                throw com.dfoi.drfamilyoi.exception.HttpError.badRequest("pharmacist and topic required");
            }
            Map<String, Object> call = args("p_actor", actor, "p_pharmacist", chosen,
                    "p_version", priceVersion, "p_auto_voice", autoVoice, "p_topic", subject,
                    "p_note", n, "p_attachments", files);
            // Sent only when set, so this build still runs against a database without migration 168.
            if (previousQuickSearchId != null) {
                call.put("p_previous", uuid(previousQuickSearchId, "previous quick search id"));
                r = rpc.call("continue_quoted_plan_call", call);
            } else {
                if (quick) call.put("p_quick", true);
                r = rpc.call("quoted_plan_call_create", call);
            }
        } else {
            Map<String, Object> call = free ? args("p_actor", actor) : args("p_actor", actor, "p_pharmacist", chosen);
            if (subject != null) call.put("p_topic", subject);
            if (n != null) call.put("p_note", n);
            if (!files.isEmpty()) call.put("p_attachments", files);
            r = rpc.call(free ? "free_consult_create" : "plan_call_create", call);
        }

        if (quick) {
            String id = r.path("id").asString("");
            if (r.hasNonNull("offerExpiresAt")) claimAndPushQuickOffer(id);
            else pushQuickOffer(r, id);
            return strip(r, "pharmacistTokens");
        }
        String id = r.path("id").asString("");
        String title = free ? "Yêu cầu tư vấn miễn phí" : "Yêu cầu gọi theo gói";
        String body = free ? "Có người cần tư vấn miễn phí (nhắn tin, gọi thoại). Nhận trước khi hết giờ chờ."
                    : pharmacist == null ? "Có người cần tư vấn ngay. Nhận trước khi hết 3 phút."
                                         : "Một bệnh nhân chọn bạn để tư vấn. Nhận trước khi hết 3 phút.";
        for (JsonNode t : r.path("pharmacistTokens")) {
                push(new Notification(t.asString(""), title, body,
                        Map.of("type", REQUEST, "requestId", id), ConsultationNotificationService.CHANNEL), REQUEST);
        }
        return strip(r, "pharmacistTokens");
    }

    /** Tests share one Spring context; forget every patient's clock between them. */
    public void resetCooldowns() {
        lastCancelled.clear();
    }

    public JsonNode detail(String actor, String request) {
        JsonNode r = rpc.call("plan_call_detail", args("p_actor", actor, "p_request", uuid(request, "request id")));
        if (r.path("quick").asBoolean(false) && "OPEN".equals(r.path("status").asString(""))
                && r.path("offerPushPending").asBoolean(r.path("handoffs").asInt(0) > 0)) {
            claimAndPushQuickOffer(r.path("id").asString(""));
        }
        return strip(r, "offerPushPending");
    }

    private static final String QUICK_BODY = "Có người cần tư vấn ngay. Mở yêu cầu để nhận.";

    /**
     * Paid confirmation, polling and rejection can send immediately. The server also processes due offers
     * independently, including when the patient is offline.
     */
    public void claimAndPushQuickOffer(String request) {
        if (request.isBlank()) return;
        try {
            JsonNode offer = rpc.call("claim_quick_offer_push", args("p_request", request));
            if (offer != null) pushQuickOffer(offer, request);
        } catch (RuntimeException e) {
            log.warn("[plan-call/handoff] {}", e.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelayString = "${consultations.quick-offer-poll-ms:2000}", initialDelay = 10000)
    public void processQuickOffers() {
        try {
            for (JsonNode offer : rpc.call("process_quick_offers", Map.of())) {
                pushQuickOffer(offer, offer.path("requestId").asString(""));
            }
        } catch (RuntimeException e) {
            log.warn("[plan-call/worker] {}", e.getClass().getSimpleName());
        }
    }

    private void pushQuickOffer(JsonNode offer, String request) {
        if (request.isBlank()) return;
        String deadline = offer.path("offerExpiresAt").asString("");
        Instant expiresAt = deadline.isBlank() ? clock.instant().plusSeconds(30) : Instant.parse(deadline);
        for (JsonNode t : offer.path("pharmacistTokens")) {
            Notification notification = new Notification(t.asString(""), "Yêu cầu tư vấn ngay", QUICK_BODY,
                    Map.of("type", REQUEST, "requestId", request, "offerExpiresAt", expiresAt.toString()),
                    ConsultationNotificationService.CHANNEL, expiresAt);
            pushExecutor.execute(() -> push(notification, REQUEST));
        }
    }

    /** Cancelling starts the 30-second cooldown — only when it really cancelled (accepted / expired meanwhile: no clock). */
    public JsonNode cancel(String actor, String request) {
        JsonNode r = rpc.call("plan_call_cancel", args("p_actor", actor, "p_request", uuid(request, "request id")));
        if ("CANCELLED".equals(r.path("status").asString(""))) lastCancelled.put(actor, clock.instant());
        return r;
    }

    public JsonNode pending(String actor, int limit) {
        if (limit < 1 || limit > 100) throw com.dfoi.drfamilyoi.exception.HttpError.badRequest("limit must be between 1 and 100");
        return rpc.call("plan_call_pending", args("p_actor", actor, "p_limit", limit));
    }

    /**
     * {@code accepted: true} + {@code sessionId}: this pharmacist won. 409 "already taken": someone else was first.
     * {@code accepted: false, reason: NO_QUOTA}: the patient ran out meanwhile; the request is closed.
     */
    public JsonNode accept(String actor, String request) {
        JsonNode r = rpc.call("plan_call_accept", args("p_actor", actor, "p_request", uuid(request, "request id")));
        if (r.path("accepted").asBoolean(false)) {
            String session = r.path("sessionId").asString("");
            for (JsonNode t : r.path("patientTokens")) {
                Notification notification = new Notification(t.asString(""), "Đã có dược sĩ nhận", "Mở phiên tư vấn để bắt đầu.",
                        Map.of("type", ACCEPTED, "requestId", request, "sessionId", session, "role", "PATIENT"),
                        ConsultationNotificationService.CHANNEL);
                pushExecutor.execute(() -> push(notification, ACCEPTED));
            }
        }
        return strip(r, "patientTokens");
    }

    public JsonNode reject(String actor, String request) {
        String id = uuid(request, "request id");
        JsonNode r = rpc.call("plan_call_reject", args("p_actor", actor, "p_request", id));
        if (r.path("rejected").asBoolean(false)) claimAndPushQuickOffer(id);
        return r;
    }

    /** Tokens are for this service only; the app never sees another person's device tokens. */
    private static JsonNode strip(JsonNode r, String field) {
        if (r instanceof ObjectNode o) o.remove(field);
        return r;
    }

    private void push(Notification n, String type) {
        if (n.token().isBlank()) return;
        try {
            fcm.send(n);
        } catch (RuntimeException e) {
            log.warn("[plan-call/push] {} {}", type, e.getClass().getSimpleName());
        }
    }
}
