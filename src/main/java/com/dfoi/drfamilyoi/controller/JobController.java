package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.jobs.DoseTakenJob;
import com.dfoi.drfamilyoi.jobs.JobRun;
import com.dfoi.drfamilyoi.jobs.MissedDoseJob;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.service.ApplicationPrecheckService;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Scheduled work. Not a user endpoint and not a timer in this process — the
 * free tier sleeps, so the scheduler lives outside and the call wakes us up.
 * Authentication is the X-Cron-Secret header and nothing else.
 */
@RestController
public class JobController {

    private static final Logger log = LoggerFactory.getLogger(JobController.class);

    private final ReminderJob reminders;

    private final MissedDoseJob missedDoses;

    private final DoseTakenJob dosesTaken;

    private final ApplicationPrecheckService prechecks;

    public JobController(ReminderJob reminders, MissedDoseJob missedDoses, DoseTakenJob dosesTaken,
                         ApplicationPrecheckService prechecks) {
        this.reminders = reminders;
        this.missedDoses = missedDoses;
        this.dosesTaken = dosesTaken;
        this.prechecks = prechecks;
    }

    /** DFOI-361: "Đã uống ___" to the caregivers of a member who just took a dose. pg_cron every minute (117). */
    @PostMapping("/jobs/dose-taken")
    public ResponseEntity<?> dosesTaken(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!reminders.cronAuthorised(secret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorised"));
        }
        try {
            return ResponseEntity.ok(JobRun.run("dose-taken", dosesTaken::run));
        } catch (PostgrestException e) {
            log.error("[jobs/dose-taken] claim failed: {} {}", e.getCode(), e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                    "error", "could not claim doses taken",
                    "db", Map.of("message", e.getMessage(), "code", e.getCode())));
        }
    }

    /** DFOI-336: pre-check of PENDING pharmacist applications. pg_cron every minute (118). */
    @PostMapping("/jobs/application-prechecks")
    public ResponseEntity<?> applicationPrechecks(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!reminders.cronAuthorised(secret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorised"));
        }
        try {
            return ResponseEntity.ok(JobRun.run("application-prechecks", prechecks::runDue));
        } catch (PostgrestException e) {
            log.error("[jobs/application-prechecks] claim failed: {} {}", e.getCode(), e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                    "error", "could not claim application prechecks",
                    "db", Map.of("message", e.getMessage(), "code", e.getCode())));
        }
    }

    /** DFOI-44: pushes caregivers about doses 30 minutes overdue. pg_cron calls it every 5 minutes. */
    @PostMapping("/jobs/missed-doses")
    public ResponseEntity<?> missedDoses(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!reminders.cronAuthorised(secret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorised"));
        }
        try {
            return ResponseEntity.ok(JobRun.run("missed-doses", missedDoses::run));
        } catch (PostgrestException e) {
            log.error("[jobs/missed-doses] claim failed: {} {}", e.getCode(), e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                    "error", "could not claim missed doses",
                    "db", Map.of("message", e.getMessage(), "code", e.getCode())));
        }
    }

    @PostMapping("/jobs/reminders")
    public ResponseEntity<?> reminders(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!reminders.cronAuthorised(secret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorised"));
        }
        return ResponseEntity.ok(JobRun.run("reminders", reminders::run));
    }

    /**
     * The claim failed. The database error goes in the response, not just the
     * log: the only caller is a scheduler holding CRON_SECRET, so there is
     * nobody to leak it to — and hiding it means a round trip through Render's
     * log viewer every time this breaks. User-facing endpoints keep their
     * generic messages; this local handler wins over the global one.
     */
    @ExceptionHandler(PostgrestException.class)
    public ResponseEntity<Map<String, Object>> claimFailed(PostgrestException e) {
        log.error("[jobs/reminders] claim failed: {} {}", e.getCode(), e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                "error", "could not claim reminders",
                "db", Map.of("message", e.getMessage(), "code", e.getCode())));
    }
}
