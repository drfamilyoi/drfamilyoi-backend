package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.service.PharmacistDutyReminderService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class PharmacistDutyJobController {
    private final ReminderJob jobs;
    private final PharmacistDutyReminderService duty;

    public PharmacistDutyJobController(ReminderJob jobs, PharmacistDutyReminderService duty) {
        this.jobs = jobs;
        this.duty = duty;
    }

    @PostMapping("/jobs/pharmacist-duty")
    public ResponseEntity<?> run(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!jobs.cronAuthorised(secret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorised"));
        }
        return ResponseEntity.ok(Map.of("sent", duty.run()));
    }
}
