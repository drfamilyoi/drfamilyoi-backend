package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.common.LicenceRules;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dịch vụ gửi thông báo đẩy hàng loạt (Admin Broadcast Push Notification) qua FCM HTTP v1.
 *
 * Quy tắc:
 * - Đối tượng: ALL (PATIENT + PHARMACIST), PATIENT, PHARMACIST. Luôn loại ADMIN, banned_at != null, deleted_at != null.
 * - Lấy danh sách người nhận theo trang từ PostgREST (không giả định một lần lấy đủ), xử lý theo lô tối đa 500 người.
 * - FCM HTTP v1 không có multicast: mỗi lô được gửi song song có giới hạn ({@link #SEND_CONCURRENCY} luồng).
 * - Không có fcm_token -> SKIPPED; gửi thành công -> SUCCESS; lỗi -> FAILED (kèm error_code).
 * - Chỉ xóa users.fcm_token khi mã lỗi là UNREGISTERED (và token trong DB vẫn là token cũ vừa bị từ chối).
 * - Không bao giờ ghi log giá trị fcm_token hay dữ liệu cá nhân.
 */
@Service
public class BroadcastService {

    private static final Logger log = LoggerFactory.getLogger(BroadcastService.class);

    public static final int MAX_TITLE_LENGTH = 65;
    public static final int MAX_BODY_LENGTH = 240;
    public static final int MULTICAST_BATCH_SIZE = 500;
    public static final int DEFAULT_USER_PAGE_SIZE = 500;
    public static final int SEND_CONCURRENCY = 16;
    /** Một broadcast SENDING cũ hơn mức này coi như bị bỏ dở (server restart, timeout...) và được đóng lại FAILED. */
    public static final Duration STALE_SENDING_AFTER = Duration.ofMinutes(10);
    public static final ZoneId VN_ZONE = LicenceRules.VN_ZONE;
    public static final Duration MIN_SCHEDULE_LEAD = Duration.ofMinutes(5);
    public static final Duration MAX_SCHEDULE_AHEAD = Duration.ofDays(30);

    private static final String UNIQUE_VIOLATION = "23505";
    private static final String FCM_UNAVAILABLE = "FCM_UNAVAILABLE";
    private static final String BROADCAST_SELECT =
            "id,title,body,target_audience,created_by,status,total_targets,success_count,failure_count,skipped_count,created_at,sent_at,scheduled_at,updated_at,cancelled_at,cancelled_by";

    private static final Set<String> VALID_AUDIENCES = Set.of("ALL", "PATIENT", "PHARMACIST");
    private static final Set<String> VALID_DELIVERY_STATUSES = Set.of("SUCCESS", "FAILED", "SKIPPED");
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern HTTP_STATUS_PATTERN = Pattern.compile("HTTP\\s+(\\d{3})");

    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<Map<String, Object>> ROW =
            new ParameterizedTypeReference<>() {};

    /** Kết quả gửi cho một người nhận; không bao giờ ném lỗi. */
    private record SendResult(String userId, String token, String status, String errorCode) {
    }

    private final SupabaseClients supabase;
    private final FcmClient fcm;
    private volatile int userPageSize = DEFAULT_USER_PAGE_SIZE;

    public BroadcastService(SupabaseClients supabase, FcmClient fcm) {
        this.supabase = supabase;
        this.fcm = fcm;
    }

    public void setUserPageSize(int userPageSize) {
        this.userPageSize = userPageSize > 0 ? userPageSize : DEFAULT_USER_PAGE_SIZE;
    }

    // -------------------------------------------------------------------------
    // 1. GET /admin/broadcasts/preview?audience=ALL|PATIENT|PHARMACIST
    // -------------------------------------------------------------------------

    public Map<String, Object> preview(String audience) {
        String normalizedAudience = validateAudience(audience);
        List<Map<String, Object>> recipients;
        try {
            recipients = fetchAllEligibleRecipients(normalizedAudience);
        } catch (PostgrestException | RestClientResponseException e) {
            log.error("[broadcast/preview] Lỗi lấy danh sách người nhận: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lấy danh sách người nhận");
        }

        long withToken = 0;
        long withoutToken = 0;
        for (Map<String, Object> u : recipients) {
            if (str(u.get("fcm_token")) != null) {
                withToken++;
            } else {
                withoutToken++;
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("audience", normalizedAudience);
        out.put("total_targets", recipients.size());
        out.put("with_token", withToken);
        out.put("without_token", withoutToken);
        return out;
    }

    // -------------------------------------------------------------------------
    // 2. POST /admin/broadcasts (Gửi ngay hoặc Hẹn giờ)
    // -------------------------------------------------------------------------

    private record ValidatedBroadcast(String title, String body, String audience, Instant scheduledAt) {
    }

    public Map<String, Object> sendBroadcast(String adminId, Map<String, Object> body) {
        ValidatedBroadcast req = validatePayload(body, false);
        boolean isScheduled = req.scheduledAt() != null;
        if (!isScheduled) {
            // Đóng các broadcast bị bỏ dở, rồi chặn gửi trùng: đang có SENDING thì trả 409
            failStaleBroadcasts();
            ensureNoBroadcastSending();
        }

        String nowIso = Instant.now().toString();
        Map<String, Object> insertPayload = new LinkedHashMap<>();
        insertPayload.put("title", req.title());
        insertPayload.put("body", req.body());
        insertPayload.put("target_audience", req.audience());
        insertPayload.put("created_by", adminId);
        insertPayload.put("status", isScheduled ? "SCHEDULED" : "SENDING");
        if (isScheduled) {
            insertPayload.put("scheduled_at", req.scheduledAt().toString());
            insertPayload.put("updated_at", nowIso);
        }
        insertPayload.put("total_targets", 0);
        insertPayload.put("success_count", 0);
        insertPayload.put("failure_count", 0);
        insertPayload.put("skipped_count", 0);
        insertPayload.put("created_at", nowIso);

        Map<String, Object> created = insertBroadcastRow(insertPayload);
        String broadcastId = created != null ? str(created.get("id")) : null;
        if (broadcastId == null) {
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không nhận được ID chiến dịch thông báo");
        }

        if (isScheduled) {
            log.info("[broadcast/schedule] Đã hẹn giờ broadcast {}: audience={}, scheduledAt={}",
                    broadcastId, req.audience(), req.scheduledAt());
            return created;
        }

        return executeBroadcastSend(
                broadcastId, req.title(), req.body(), req.audience(), adminId, created, nowIso);
    }

    // -------------------------------------------------------------------------
    // 2b. PUT/PATCH /admin/broadcasts/{id} & POST /admin/broadcasts/{id}/cancel
    // -------------------------------------------------------------------------

    public Map<String, Object> updateScheduledBroadcast(String adminId, String broadcastId, Map<String, Object> body) {
        String cleanId = requireUuid(broadcastId);
        ValidatedBroadcast req = validatePayload(body, true);
        String nowIso = Instant.now().toString();

        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("title", req.title());
        patch.put("body", req.body());
        patch.put("target_audience", req.audience());
        patch.put("scheduled_at", req.scheduledAt().toString());
        patch.put("updated_at", nowIso);

        List<Map<String, Object>> updated = patchScheduledBroadcast(cleanId, patch);
        if (updated == null || updated.isEmpty()) {
            throw conflictOrNotFoundForScheduled(cleanId, "Chỉ có thể chỉnh sửa chiến dịch đang ở trạng thái SCHEDULED");
        }
        log.info("[broadcast/update] Admin {} cập nhật broadcast {} -> scheduledAt={}",
                adminId, cleanId, req.scheduledAt());
        return updated.get(0);
    }

    public Map<String, Object> cancelScheduledBroadcast(String adminId, String broadcastId) {
        String cleanId = requireUuid(broadcastId);
        String nowIso = Instant.now().toString();

        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("status", "CANCELLED");
        patch.put("cancelled_at", nowIso);
        patch.put("cancelled_by", adminId);
        patch.put("updated_at", nowIso);

        List<Map<String, Object>> updated = patchScheduledBroadcast(cleanId, patch);
        if (updated == null || updated.isEmpty()) {
            throw conflictOrNotFoundForScheduled(cleanId, "Chỉ có thể huỷ chiến dịch đang ở trạng thái SCHEDULED");
        }
        log.info("[broadcast/cancel] Admin {} huỷ broadcast {}", adminId, cleanId);
        return updated.get(0);
    }

    private static String requireUuid(String id) {
        if (id == null || !UUID_PATTERN.matcher(id.trim()).matches()) {
            throw HttpError.badRequest("id phải là UUID hợp lệ");
        }
        return id.trim();
    }

    // -------------------------------------------------------------------------
    // 2c. @Scheduled: gửi các broadcast SCHEDULED đã đến giờ (mỗi phút)
    // -------------------------------------------------------------------------

    @Scheduled(cron = "0 * * * * *")
    public void processDueScheduledBroadcasts() {
        try {
            failStaleBroadcasts();
            List<Map<String, Object>> claimed = supabase.asAdmin().post()
                    .uri("/rest/v1/rpc/claim_due_scheduled_broadcast")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Collections.emptyMap())
                    .retrieve()
                    .body(ROWS);

            if (claimed == null || claimed.isEmpty()) {
                return;
            }
            Map<String, Object> row = claimed.get(0);
            String broadcastId = str(row.get("id"));
            String title = str(row.get("title"));
            String msgBody = str(row.get("body"));
            String audience = str(row.get("target_audience"));
            String createdBy = str(row.get("created_by"));
            if (broadcastId == null || title == null || msgBody == null || audience == null) {
                log.error("[broadcast/scheduler] Dữ liệu broadcast claim được không hợp lệ: id={}", broadcastId);
                return;
            }

            log.info("[broadcast/scheduler] Bắt đầu gửi broadcast hẹn giờ {}: audience={}, scheduled_at={}",
                    broadcastId, audience, row.get("scheduled_at"));
            executeBroadcastSend(broadcastId, title, msgBody, audience, createdBy, row, Instant.now().toString());
        } catch (PostgrestException | RestClientResponseException e) {
            log.error("[broadcast/scheduler] Lỗi khi xử lý broadcast hẹn giờ: {}", e.getMessage());
        } catch (RuntimeException e) {
            log.error("[broadcast/scheduler] Lỗi ngoài dự kiến trong scheduler: {}", e.getMessage());
        }
    }

    private Map<String, Object> executeBroadcastSend(
            String broadcastId,
            String rawTitle,
            String rawBody,
            String audience,
            String adminId,
            Map<String, Object> created,
            String fallbackCreatedAt) {

        int totalTargets = 0;
        int successCount = 0;
        int failureCount = 0;
        int skippedCount = 0;
        int batchErrors = 0;
        boolean unexpected = false;
        // Số lượng theo mã lỗi (không chứa token) để chẩn đoán nhanh qua log
        Map<String, Integer> errorCounts = new java.util.TreeMap<>();
        try {
            List<Map<String, Object>> recipients = fetchAllEligibleRecipients(audience);
            totalTargets = recipients.size();

            // Ghi vào hộp thông báo trong app (public.notifications) trước khi gửi FCM;
            // nếu bước đẩy FCM lỗi thì các dòng trong inbox vẫn được giữ lại (AC11).
            if (totalTargets > 0) {
                insertInboxNotificationsQuietly(broadcastId, audience, rawTitle, rawBody);
            }

            // Lỗi cấu hình/OAuth của FCM: dừng gọi FCM cho phần còn lại thay vì thử lại hàng trăm lần
            AtomicBoolean fcmDown = new AtomicBoolean(false);
            ExecutorService pool = Executors.newFixedThreadPool(SEND_CONCURRENCY);
            try {
                for (int start = 0; start < totalTargets; start += MULTICAST_BATCH_SIZE) {
                    int end = Math.min(start + MULTICAST_BATCH_SIZE, totalTargets);
                    List<Map<String, Object>> batch = recipients.subList(start, end);

                    try {
                        List<CompletableFuture<SendResult>> futures = new ArrayList<>(batch.size());
                        for (Map<String, Object> user : batch) {
                            futures.add(CompletableFuture.supplyAsync(
                                    () -> sendOne(broadcastId, rawTitle, rawBody, user, fcmDown), pool));
                        }

                        String batchSentAt = Instant.now().toString();
                        List<Map<String, Object>> deliveries = new ArrayList<>(batch.size());
                        List<SendResult> unregistered = new ArrayList<>();

                        for (CompletableFuture<SendResult> f : futures) {
                            SendResult r = f.join();
                            switch (r.status()) {
                                case "SUCCESS" -> successCount++;
                                case "SKIPPED" -> skippedCount++;
                                default -> failureCount++;
                            }
                            if ("UNREGISTERED".equals(r.errorCode())) {
                                unregistered.add(r);
                            }
                            if (r.errorCode() != null) {
                                errorCounts.merge(r.errorCode(), 1, Integer::sum);
                            }
                            deliveries.add(deliveryRow(broadcastId, r.userId(), r.status(), r.errorCode(), batchSentAt));
                        }

                        insertDeliveriesQuietly(broadcastId, deliveries);
                        for (SendResult r : unregistered) {
                            clearUserFcmTokenQuietly(r.userId(), r.token());
                        }
                    } catch (RuntimeException batchErr) {
                        // Một lô lỗi không được làm hỏng các lô khác
                        batchErrors++;
                        log.error("[broadcast/send] Lỗi xử lý lô {}-{} của broadcast {}: {}",
                                start, end, broadcastId, batchErr.getMessage());
                    }
                }
            } finally {
                pool.shutdown();
            }
        } catch (RuntimeException e) {
            unexpected = true;
            log.error("[broadcast/send] Lỗi ngoài dự kiến khi gửi broadcast {}: {}", broadcastId, e.getMessage());
        }

        // COMPLETED nếu đã xử lý hết (kể cả có token lỗi); FAILED nếu không gửi được gì hoặc có lỗi hệ thống
        boolean nothingSent = successCount == 0 && failureCount > 0;
        boolean systemFailure = unexpected || (batchErrors > 0 && successCount == 0);
        String finalStatus = (nothingSent || systemFailure) ? "FAILED" : "COMPLETED";

        String sentAt = Instant.now().toString();
        Map<String, Object> updatePayload = new LinkedHashMap<>();
        updatePayload.put("status", finalStatus);
        updatePayload.put("total_targets", totalTargets);
        updatePayload.put("success_count", successCount);
        updatePayload.put("failure_count", failureCount);
        updatePayload.put("skipped_count", skippedCount);
        updatePayload.put("sent_at", sentAt);
        updatePayload.put("updated_at", sentAt);
        updateBroadcastRowQuietly(broadcastId, updatePayload);

        log.info("[broadcast/send] Hoàn tất broadcast {}: status={}, total={}, success={}, failed={}, skipped={}, errors={}",
                broadcastId, finalStatus, totalTargets, successCount, failureCount, skippedCount, errorCounts);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("id", broadcastId);
        summary.put("title", rawTitle);
        summary.put("body", rawBody);
        summary.put("target_audience", audience);
        summary.put("created_by", adminId);
        summary.put("status", finalStatus);
        summary.put("scheduled_at", created != null ? created.get("scheduled_at") : null);
        summary.put("total_targets", totalTargets);
        summary.put("success_count", successCount);
        summary.put("failure_count", failureCount);
        summary.put("skipped_count", skippedCount);
        summary.put("created_at", created != null && created.get("created_at") != null ? created.get("created_at") : fallbackCreatedAt);
        summary.put("sent_at", sentAt);
        return summary;
    }

    private ValidatedBroadcast validatePayload(Map<String, Object> body, boolean requireSchedule) {
        if (body == null) {
            throw HttpError.badRequest("Request body không được để trống");
        }

        String rawTitle = str(body.get("title"));
        String rawBody = str(body.get("body"));
        String rawAudience = str(body.get("audience"));
        if (rawAudience == null) {
            rawAudience = str(body.get("target_audience"));
        }

        if (rawTitle == null) {
            throw HttpError.badRequest("title không được để trống");
        }
        if (rawTitle.length() > MAX_TITLE_LENGTH) {
            throw HttpError.badRequest("title tối đa " + MAX_TITLE_LENGTH + " ký tự");
        }
        if (rawBody == null) {
            throw HttpError.badRequest("body không được để trống");
        }
        if (rawBody.length() > MAX_BODY_LENGTH) {
            throw HttpError.badRequest("body tối đa " + MAX_BODY_LENGTH + " ký tự");
        }
        String audience = validateAudience(rawAudience);

        String rawScheduledAt = str(body.get("scheduled_at"));
        if (rawScheduledAt == null) {
            rawScheduledAt = str(body.get("scheduledAt"));
        }
        Instant scheduledAt = null;
        if (rawScheduledAt != null) {
            scheduledAt = parseScheduleInstant(rawScheduledAt);
            Instant nowVn = Instant.now().atZone(VN_ZONE).toInstant();
            if (scheduledAt.isBefore(nowVn.plus(MIN_SCHEDULE_LEAD))) {
                throw HttpError.badRequest("Thời gian hẹn gửi phải cách hiện tại ít nhất 5 phút (giờ Việt Nam)");
            }
            if (scheduledAt.isAfter(nowVn.plus(MAX_SCHEDULE_AHEAD))) {
                throw HttpError.badRequest("Thời gian hẹn gửi tối đa 30 ngày kể từ hiện tại (giờ Việt Nam)");
            }
        } else if (requireSchedule) {
            throw HttpError.badRequest("scheduled_at không được để trống");
        }

        return new ValidatedBroadcast(rawTitle, rawBody, audience, scheduledAt);
    }

    private Instant parseScheduleInstant(String raw) {
        try {
            return OffsetDateTime.parse(raw).toInstant();
        } catch (DateTimeParseException ignored) {
            try {
                return LocalDateTime.parse(raw).atZone(VN_ZONE).toInstant();
            } catch (DateTimeParseException e) {
                throw HttpError.badRequest("scheduled_at không đúng định dạng ISO-8601");
            }
        }
    }

    private Map<String, Object> insertBroadcastRow(Map<String, Object> insertPayload) {
        try {
            return supabase.asAdmin().post()
                    .uri(u -> u.path("/rest/v1/broadcasts")
                            .queryParam("select", "*")
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(SupabaseClients.SINGLE_OBJECT)
                    .header("Prefer", "return=representation")
                    .body(insertPayload)
                    .retrieve()
                    .body(ROW);
        } catch (PostgrestException e) {
            if (UNIQUE_VIOLATION.equals(e.getCode())) {
                throw new HttpError(HttpStatus.CONFLICT, "Đang có một chiến dịch thông báo đang được gửi (SENDING)");
            }
            log.error("[broadcast/create] Không thể tạo bản ghi broadcast: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể khởi tạo chiến dịch thông báo");
        } catch (RestClientResponseException e) {
            log.error("[broadcast/create] Không thể tạo bản ghi broadcast: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể khởi tạo chiến dịch thông báo");
        }
    }

    private List<Map<String, Object>> patchScheduledBroadcast(String broadcastId, Map<String, Object> patch) {
        try {
            return supabase.asAdmin().patch()
                    .uri(u -> u.path("/rest/v1/broadcasts")
                            .queryParam("id", "eq." + broadcastId)
                            .queryParam("status", "eq.SCHEDULED")
                            .queryParam("select", "*")
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Prefer", "return=representation")
                    .body(patch)
                    .retrieve()
                    .body(ROWS);
        } catch (PostgrestException | RestClientResponseException e) {
            log.error("[broadcast/patch] Không thể cập nhật broadcast {}: {}", broadcastId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể cập nhật chiến dịch thông báo");
        }
    }

    private HttpError conflictOrNotFoundForScheduled(String broadcastId, String conflictMessage) {
        try {
            List<Map<String, Object>> existing = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/broadcasts")
                            .queryParam("select", "id,status")
                            .queryParam("id", "eq." + broadcastId)
                            .queryParam("limit", "1")
                            .build())
                    .retrieve()
                    .body(ROWS);
            if (existing == null || existing.isEmpty()) {
                return new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy chiến dịch thông báo");
            }
            return new HttpError(HttpStatus.CONFLICT, conflictMessage);
        } catch (PostgrestException | RestClientResponseException e) {
            log.error("[broadcast/check] Lỗi kiểm tra broadcast {}: {}", broadcastId, e.getMessage());
            return new HttpError(HttpStatus.BAD_GATEWAY, "Không thể kiểm tra trạng thái chiến dịch thông báo");
        }
    }

    private void insertInboxNotificationsQuietly(String broadcastId, String audience, String title, String body) {
        try {
            Map<String, Object> rpcBody = new LinkedHashMap<>();
            rpcBody.put("p_broadcast_id", broadcastId);
            rpcBody.put("p_audience", audience);
            rpcBody.put("p_title", title);
            rpcBody.put("p_body", body);

            supabase.asAdmin().post()
                    .uri("/rest/v1/rpc/insert_broadcast_notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(rpcBody)
                    .retrieve()
                    .toBodilessEntity();
        } catch (PostgrestException | RestClientResponseException e) {
            log.error("[broadcast/inbox] Không thể ghi thông báo inbox cho broadcast {}: {}",
                    broadcastId, e.getMessage());
        }
    }

    /** Gửi cho một người nhận. Không bao giờ ném lỗi: mọi lỗi được đổi thành kết quả FAILED. */
    private SendResult sendOne(String broadcastId, String title, String body,
                               Map<String, Object> user, AtomicBoolean fcmDown) {
        String userId = str(user.get("id"));
        String token = str(user.get("fcm_token"));

        if (token == null) {
            return new SendResult(userId, null, "SKIPPED", null);
        }
        if (fcmDown.get()) {
            return new SendResult(userId, token, "FAILED", FCM_UNAVAILABLE);
        }

        try {
            boolean ok = fcm.send(new Notification(token, title, body,
                    Map.of("type", "BROADCAST", "broadcast_id", broadcastId, "category", "SYSTEM_ANNOUNCEMENT"),
                    "general"));
            // FcmClient.send trả false khi và chỉ khi mã lỗi Firebase là UNREGISTERED
            return ok
                    ? new SendResult(userId, token, "SUCCESS", null)
                    : new SendResult(userId, token, "FAILED", "UNREGISTERED");
        } catch (FcmClient.RetryableFailure e) {
            // Lỗi tạm thời từ FCM (5xx, 429...): chỉ ghi FAILED, không xóa token
            return new SendResult(userId, token, "FAILED", classifyFcmError(e));
        } catch (IllegalStateException e) {
            // Thiếu/sai FCM_SERVICE_ACCOUNT_JSON hoặc OAuth lỗi: lỗi phía hệ thống, không phải của người nhận
            if (fcmDown.compareAndSet(false, true)) {
                log.error("[broadcast/send] FCM không khả dụng, dừng gọi FCM cho phần còn lại: {}", e.getMessage());
            }
            return new SendResult(userId, token, "FAILED", FCM_UNAVAILABLE);
        } catch (RuntimeException e) {
            return new SendResult(userId, token, "FAILED", classifyFcmError(e));
        }
    }

    // -------------------------------------------------------------------------
    // 3. GET /admin/broadcasts (phân trang ở server, mới nhất trước)
    // -------------------------------------------------------------------------

    public Map<String, Object> listBroadcasts(int page, int size) {
        int currentPage = Math.max(1, page);
        int pageSize = Math.min(100, Math.max(1, size));
        int offset = (currentPage - 1) * pageSize;

        try {
            ResponseEntity<List<Map<String, Object>>> resp = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/broadcasts")
                            .queryParam("select", BROADCAST_SELECT)
                            .queryParam("order", "created_at.desc,id.desc")
                            .queryParam("limit", pageSize)
                            .queryParam("offset", offset)
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .header("Prefer", "count=exact")
                    .retrieve()
                    .toEntity(ROWS);

            List<Map<String, Object>> items = resp.getBody() != null ? resp.getBody() : Collections.emptyList();
            long totalItems = parseTotalCount(resp, items.size());
            int totalPages = totalItems == 0 ? 1 : (int) Math.ceil((double) totalItems / pageSize);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("items", items);
            out.put("page", currentPage);
            out.put("size", pageSize);
            out.put("total_items", totalItems);
            out.put("total_pages", totalPages);
            return out;
        } catch (PostgrestException | RestClientResponseException e) {
            log.error("[broadcast/list] Lỗi lấy danh sách broadcasts: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lấy lịch sử thông báo");
        }
    }

    // -------------------------------------------------------------------------
    // 4. GET /admin/broadcasts/{id} (chi tiết + deliveries phân trang, lọc status)
    // -------------------------------------------------------------------------

    public Map<String, Object> getBroadcastDetail(String id, String deliveryStatus, int page, int size) {
        String cleanId = requireUuid(id);

        String normalizedStatus = null;
        if (deliveryStatus != null && !deliveryStatus.isBlank() && !"ALL".equalsIgnoreCase(deliveryStatus.trim())) {
            normalizedStatus = deliveryStatus.trim().toUpperCase(Locale.ROOT);
            if (!VALID_DELIVERY_STATUSES.contains(normalizedStatus)) {
                throw HttpError.badRequest("status phải là một trong: SUCCESS, FAILED, SKIPPED");
            }
        }

        int currentPage = Math.max(1, page);
        int pageSize = Math.min(100, Math.max(1, size));
        int offset = (currentPage - 1) * pageSize;

        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/broadcasts")
                            .queryParam("select", BROADCAST_SELECT)
                            .queryParam("id", "eq." + cleanId)
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (rows == null || rows.isEmpty()) {
                throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy chiến dịch thông báo");
            }

            Map<String, Object> detail = new LinkedHashMap<>(rows.get(0));
            final String filterStatus = normalizedStatus;

            ResponseEntity<List<Map<String, Object>>> delivResp = supabase.asAdmin().get()
                    .uri(u -> {
                        u.path("/rest/v1/broadcast_deliveries")
                                .queryParam("select", "id,broadcast_id,user_id,status,error_code,sent_at")
                                .queryParam("broadcast_id", "eq." + cleanId);
                        if (filterStatus != null) {
                            u.queryParam("status", "eq." + filterStatus);
                        }
                        u.queryParam("order", "sent_at.desc,id.asc")
                                .queryParam("limit", pageSize)
                                .queryParam("offset", offset);
                        return u.build();
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .header("Prefer", "count=exact")
                    .retrieve()
                    .toEntity(ROWS);

            List<Map<String, Object>> deliveryItems = delivResp.getBody() != null ? delivResp.getBody() : Collections.emptyList();
            long totalDeliveries = parseTotalCount(delivResp, deliveryItems.size());
            int totalPages = totalDeliveries == 0 ? 1 : (int) Math.ceil((double) totalDeliveries / pageSize);

            Map<String, Object> deliveriesPage = new LinkedHashMap<>();
            deliveriesPage.put("items", deliveryItems);
            deliveriesPage.put("page", currentPage);
            deliveriesPage.put("size", pageSize);
            deliveriesPage.put("total_items", totalDeliveries);
            deliveriesPage.put("total_pages", totalPages);

            detail.put("deliveries", deliveriesPage);
            return detail;
        } catch (HttpError e) {
            throw e;
        } catch (PostgrestException | RestClientResponseException e) {
            log.error("[broadcast/detail] Lỗi lấy chi tiết broadcast {}: {}", cleanId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lấy chi tiết chiến dịch thông báo");
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    static String validateAudience(String audience) {
        if (audience == null || audience.isBlank()) {
            throw HttpError.badRequest("audience là bắt buộc (ALL, PATIENT hoặc PHARMACIST)");
        }
        String upper = audience.trim().toUpperCase(Locale.ROOT);
        if (!VALID_AUDIENCES.contains(upper)) {
            throw HttpError.badRequest("audience chỉ nhận một trong 3 giá trị: ALL, PATIENT, PHARMACIST");
        }
        return upper;
    }

    /** Đóng lại (FAILED) các broadcast SENDING bị bỏ dở quá {@link #STALE_SENDING_AFTER}, để không chặn gửi mãi mãi. */
    private void failStaleBroadcasts() {
        try {
            Instant now = Instant.now();
            String cutoff = now.minus(STALE_SENDING_AFTER).toString();
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("status", "FAILED");
            patch.put("sent_at", now.toString());
            supabase.asAdmin().patch()
                    .uri(u -> u.path("/rest/v1/broadcasts")
                            .queryParam("status", "eq.SENDING")
                            .queryParam("created_at", "lt." + cutoff)
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(patch)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RuntimeException e) {
            log.warn("[broadcast/stale] Không thể đóng các broadcast SENDING bị bỏ dở: {}", e.getMessage());
        }
    }

    private void ensureNoBroadcastSending() {
        List<Map<String, Object>> sending;
        try {
            sending = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/broadcasts")
                            .queryParam("select", "id")
                            .queryParam("status", "eq.SENDING")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
        } catch (PostgrestException | RestClientResponseException e) {
            log.error("[broadcast/check] Lỗi kiểm tra broadcast đang gửi: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể kiểm tra trạng thái gửi thông báo");
        }

        if (sending != null && !sending.isEmpty()) {
            throw new HttpError(HttpStatus.CONFLICT, "Đang có một chiến dịch thông báo đang được gửi (SENDING)");
        }
    }

    /**
     * Lấy toàn bộ người nhận đủ điều kiện theo từng trang từ bảng users.
     * Không giả định kích thước trang: PostgREST có thể giới hạn số dòng (max-rows) thấp hơn limit yêu cầu,
     * nên chỉ dừng khi nhận trang rỗng và tăng offset theo số dòng thực nhận được.
     */
    private List<Map<String, Object>> fetchAllEligibleRecipients(String audience) {
        List<Map<String, Object>> all = new ArrayList<>();
        int pageSize = this.userPageSize;
        int offset = 0;

        while (true) {
            final int currentOffset = offset;
            List<Map<String, Object>> page = supabase.asAdmin().get()
                    .uri(u -> {
                        u.path("/rest/v1/users")
                                .queryParam("select", "id,role,fcm_token,banned_at,deleted_at")
                                .queryParam("banned_at", "is.null")
                                .queryParam("deleted_at", "is.null");
                        if ("PATIENT".equals(audience)) {
                            u.queryParam("role", "eq.PATIENT");
                        } else if ("PHARMACIST".equals(audience)) {
                            u.queryParam("role", "eq.PHARMACIST");
                        } else {
                            u.queryParam("role", "in.(PATIENT,PHARMACIST)");
                        }
                        u.queryParam("order", "id.asc")
                                .queryParam("limit", pageSize)
                                .queryParam("offset", currentOffset);
                        return u.build();
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (page == null || page.isEmpty()) {
                break;
            }

            for (Map<String, Object> user : page) {
                if (isEligibleRecipient(user, audience)) {
                    all.add(user);
                }
            }
            offset += page.size();
        }

        return all;
    }

    static boolean isEligibleRecipient(Map<String, Object> user, String audience) {
        if (user == null) return false;
        String id = str(user.get("id"));
        if (id == null) return false;
        if (user.get("banned_at") != null) return false;
        if (user.get("deleted_at") != null) return false;

        String role = str(user.get("role"));
        if (role == null) return false;
        String roleUpper = role.toUpperCase(Locale.ROOT);
        if ("ADMIN".equals(roleUpper)) return false;

        return switch (audience) {
            case "PATIENT" -> "PATIENT".equals(roleUpper);
            case "PHARMACIST" -> "PHARMACIST".equals(roleUpper);
            case "ALL" -> "PATIENT".equals(roleUpper) || "PHARMACIST".equals(roleUpper);
            default -> false;
        };
    }

    /**
     * Xóa fcm_token đã chết. Chỉ xóa khi token trong DB vẫn đúng là token vừa bị FCM từ chối:
     * nếu app đã kịp đăng ký token mới trong lúc đang gửi thì không được xóa nhầm token mới.
     */
    private void clearUserFcmTokenQuietly(String userId, String deadToken) {
        if (userId == null || deadToken == null) return;
        try {
            Map<String, Object> patchBody = new LinkedHashMap<>();
            patchBody.put("fcm_token", null);
            supabase.asAdmin().patch()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("id", "eq." + userId)
                            .queryParam("fcm_token", "eq." + deadToken)
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(patchBody)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RuntimeException e) {
            log.warn("[broadcast/clear-token] Không thể xóa fcm_token hết hạn cho user {}: {}", userId, e.getMessage());
        }
    }

    private void insertDeliveriesQuietly(String broadcastId, List<Map<String, Object>> deliveries) {
        if (deliveries == null || deliveries.isEmpty()) return;
        try {
            supabase.asAdmin().post()
                    .uri("/rest/v1/broadcast_deliveries")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(deliveries)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RuntimeException e) {
            log.error("[broadcast/deliveries] Không thể ghi {} dòng broadcast_deliveries cho broadcast {}: {}",
                    deliveries.size(), broadcastId, e.getMessage());
        }
    }

    private void updateBroadcastRowQuietly(String broadcastId, Map<String, Object> updatePayload) {
        try {
            supabase.asAdmin().patch()
                    .uri(u -> u.path("/rest/v1/broadcasts")
                            .queryParam("id", "eq." + broadcastId)
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(updatePayload)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RuntimeException e) {
            // Bản ghi sẽ ở SENDING cho tới khi failStaleBroadcasts() đóng nó lại ở lần gửi sau.
            log.error("[broadcast/update] Không thể cập nhật kết quả cho broadcast {}: {}", broadcastId, e.getMessage());
        }
    }

    private static Map<String, Object> deliveryRow(String broadcastId, String userId, String status, String errorCode, String sentAt) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("broadcast_id", broadcastId);
        row.put("user_id", userId);
        row.put("status", status);
        row.put("error_code", errorCode);
        row.put("sent_at", sentAt);
        return row;
    }

    static String classifyFcmError(Throwable e) {
        if (e == null || e.getMessage() == null) return "FCM_ERROR";
        String msg = e.getMessage();
        if (msg.contains("UNREGISTERED")) {
            return "UNREGISTERED";
        }
        Matcher m = HTTP_STATUS_PATTERN.matcher(msg);
        if (m.find()) {
            return "HTTP_" + m.group(1);
        }
        return "FCM_SEND_FAILED";
    }

    private static long parseTotalCount(ResponseEntity<?> resp, int fallbackSize) {
        String contentRange = resp.getHeaders().getFirst("Content-Range");
        if (contentRange == null || contentRange.isBlank()) return fallbackSize;
        return DashboardService.parseCount(contentRange);
    }

    private static String str(Object o) {
        if (o == null) return null;
        String s = o.toString().trim();
        return s.isEmpty() ? null : s;
    }
}
