package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.common.ApiResponse;
import com.dfoi.drfamilyoi.consultation.ConsultationFailure;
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
     * DFOI-308 (D4): closed. A booking is created by {@code confirm_payment} once its checkout
     * ({@code POST /api/v1/consultations/checkout} with {@code startsAt}) is paid.
     */
    @PostMapping("/api/v1/bookings")
    public ApiResponse create() {
        throw new ConsultationFailure(403, 4002, "payment required");
    }

    @GetMapping("/api/v1/bookings")
    public ApiResponse list(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) String status,
                            @RequestParam(required = false) String sort) {
        return ApiResponse.of(0, "OK", bookings.list(jwt, status, sort));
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

    /** pg_cron every 5 minutes: expire booking requests nobody answered and push the patient. */
    @PostMapping("/jobs/bookings/expiry")
    public ResponseEntity<?> expiry(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!jobs.cronAuthorised(secret)) return ResponseEntity.status(401).body(Map.of("error", "unauthorised"));
        return ResponseEntity.ok(JobRun.run("bookings-expiry", bookings::sweep));
    }

    private static String str(Map<String, Object> body, String key) {
        return body != null && body.get(key) instanceof String s ? s : null;
    }
}
