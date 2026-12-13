package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.common.ApiResponse;
import com.dfoi.drfamilyoi.jobs.JobRun;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.service.BookingService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** DFOI-232 scheduled bookings. Business rules and visibility live in the database RPC. */
@RestController
public class BookingController {
    private final BookingService bookings;
    private final ReminderJob jobs;

    public BookingController(BookingService bookings, ReminderJob jobs) {
        this.bookings = bookings; this.jobs = jobs;
    }

    @GetMapping("/api/v1/bookings/slots")
    public ApiResponse slots(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) String pharmacistId) {
        return ApiResponse.of(0, "OK", bookings.slots(jwt, pharmacistId));
    }

    /**
     * 106: books with a trial/plan call (the database holds one unit until the session or a refusal). With none left
     * the database answers 403/4002 and the app pays through {@code POST /api/v1/consultations/checkout}.
     * DFOI-495 (migration 176): optional {@code attachmentIds} (≤ 5 files the patient uploaded) are linked to the
     * booking in the same transaction; a failed booking links nothing.
     */
    @PostMapping("/api/v1/bookings")
    public ResponseEntity<ApiResponse> create(@AuthenticationPrincipal Jwt jwt,
                                              @RequestBody(required = false) Map<String, Object> body) {
        Long version = ConsultationRpc.optionalPriceVersion(body == null ? null : body.get("priceVersion"));
        String id = str(body, "pharmacistId");
        String startsAt = str(body, "startsAt");
        String topic = str(body, "topic");
        String note = str(body, "requestNote");
        return ResponseEntity.status(201).body(ApiResponse.of(0, "OK",
                bookings.createWithQuota(jwt, id, startsAt, topic, note, version, ids(body))));
    }

    @GetMapping("/api/v1/bookings")
    public ApiResponse list(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) String status,
                            @RequestParam(required = false) String sort) {
        return ApiResponse.of(0, "OK", bookings.list(jwt, status, sort));
    }

    @GetMapping("/api/v1/bookings/closed")
    public ApiResponse closed(@AuthenticationPrincipal Jwt jwt,
                              @RequestParam(defaultValue = "startsAt") String sort,
                              @RequestParam(required = false) String cursor,
                              @RequestParam(defaultValue = "24") int limit) {
        return ApiResponse.of(0, "OK", bookings.closed(jwt, sort, cursor, limit));
    }

    @GetMapping("/api/v1/bookings/{id}")
    public ApiResponse detail(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return ApiResponse.of(0, "OK", bookings.detail(jwt, id));
    }

    @PostMapping("/api/v1/bookings/{id}/accept")
    public ApiResponse accept(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return ApiResponse.of(0, "OK", bookings.accept(jwt, id));
    }

    @PostMapping("/api/v1/bookings/{id}/reject")
    public ApiResponse reject(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                              @RequestBody(required = false) Map<String, Object> body) {
        return ApiResponse.of(0, "OK", bookings.reject(jwt, id, str(body, "reason")));
    }

    @PostMapping("/api/v1/bookings/{id}/join")
    public ApiResponse join(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return ApiResponse.of(0, "OK", bookings.join(jwt, id));
    }

    /** 188: cancel. Body {@code {reason?}} — the pharmacist must give one; the database says who may cancel when. */
    @PostMapping("/api/v1/bookings/{id}/cancel")
    public ApiResponse cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                              @RequestBody(required = false) Map<String, Object> body) {
        return ApiResponse.of(0, "OK", bookings.cancel(jwt, id, str(body, "reason")));
    }

    /** 188: {@code {startsAt}} exactly as {@code /slots} returned it. */
    @PostMapping("/api/v1/bookings/{id}/reschedule")
    public ApiResponse reschedule(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                                  @RequestBody(required = false) Map<String, Object> body) {
        return ApiResponse.of(0, "OK", bookings.reschedule(jwt, id, str(body, "startsAt")));
    }

    /** 199: {@code {proposalId, accept: true|false}} by the participant who did not propose. */
    @PostMapping("/api/v1/bookings/{id}/reschedule/answer")
    public ApiResponse answer(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                              @RequestBody(required = false) Map<String, Object> body) {
        return ApiResponse.of(0, "OK", bookings.answer(jwt, id, str(body, "proposalId"), bool(body, "accept")));
    }

    @PostMapping("/api/v1/bookings/{id}/reschedule/withdraw")
    public ApiResponse withdraw(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                                @RequestBody(required = false) Map<String, Object> body) {
        return ApiResponse.of(0, "OK", bookings.withdraw(jwt, id, str(body, "proposalId")));
    }

    /** pg_cron every 5 minutes: expire booking requests nobody answered and push the patient. */
    @PostMapping("/jobs/bookings/expiry")
    public ResponseEntity<?> expiry(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!jobs.cronAuthorised(secret)) return ResponseEntity.status(401).body(Map.of("error", "unauthorised"));
        return ResponseEntity.ok(JobRun.run("bookings-expiry", bookings::sweep));
    }

    private static java.util.List<String> ids(Map<String, Object> body) {
        Object v = body == null ? null : body.get("attachmentIds");
        if (v == null) return java.util.List.of();
        if (!(v instanceof java.util.List<?> list) || !list.stream().allMatch(String.class::isInstance))
            throw new com.dfoi.drfamilyoi.consultation.ConsultationFailure(400, 4001, "invalid attachmentIds");
        return list.stream().map(String.class::cast).toList();
    }

    private static String str(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        if (v == null) return null;
        if (v instanceof String s) return s;
        throw new com.dfoi.drfamilyoi.consultation.ConsultationFailure(400, 4001, "invalid " + key);
    }

    private static Boolean bool(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        if (v == null) return null;
        if (v instanceof Boolean b) return b;
        throw new com.dfoi.drfamilyoi.consultation.ConsultationFailure(400, 4001, "invalid " + key);
    }
}
