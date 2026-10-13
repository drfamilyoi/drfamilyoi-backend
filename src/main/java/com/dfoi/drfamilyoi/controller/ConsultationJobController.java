package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.common.ApiResponse;
import com.dfoi.drfamilyoi.jobs.JobRun;
import com.dfoi.drfamilyoi.jobs.JobsProperties;
import com.dfoi.drfamilyoi.service.ConsultationNotificationService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@RestController
public class ConsultationJobController {
    private final JobsProperties properties;
    private final ConsultationNotificationService notifications;
    public ConsultationJobController(JobsProperties properties, ConsultationNotificationService notifications) {
        this.properties = properties; this.notifications = notifications;
    }
    @PostMapping("/jobs/consultations/expiry")
    public ResponseEntity<ApiResponse> sweep(@RequestHeader(value="X-Cron-Secret", required=false) String secret) {
        String expected = properties.cronSecret();
        if (expected == null || expected.isBlank() || secret == null || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), secret.getBytes(StandardCharsets.UTF_8)))
            return ResponseEntity.status(401).body(ApiResponse.error(1101, "unauthorised"));
        return ResponseEntity.ok(ApiResponse.of(0, "OK", JobRun.run("consultation-expiry", notifications::sweep)));
    }
}
