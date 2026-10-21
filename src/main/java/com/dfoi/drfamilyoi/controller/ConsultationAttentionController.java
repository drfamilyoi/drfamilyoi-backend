package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.common.ApiResponse;
import com.dfoi.drfamilyoi.jobs.JobRun;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.service.ConsultationAttentionService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
public class ConsultationAttentionController {
    private final ConsultationAttentionService alerts;
    private final ReminderJob jobs;
    public ConsultationAttentionController(ConsultationAttentionService alerts, ReminderJob jobs) {
        this.alerts=alerts; this.jobs=jobs;
    }
    @GetMapping("/api/v1/consultations/attention")
    public ApiResponse summary(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.of(0,"OK",alerts.summary(jwt));
    }
    @PostMapping("/api/v1/consultations/{id}/entered")
    public ApiResponse entered(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                              @RequestBody Map<String,String> body) {
        return ApiResponse.of(0,"OK",alerts.entered(jwt,id,body.get("sequence")));
    }
    @PostMapping("/jobs/bookings/due")
    public ResponseEntity<?> due(@RequestHeader(value="X-Cron-Secret",required=false) String secret) {
        if (!jobs.cronAuthorised(secret)) return ResponseEntity.status(401).body(Map.of("error","unauthorised"));
        return ResponseEntity.ok(JobRun.run("bookings-due",alerts::due));
    }
}
