package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.JobRun;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.service.CallRecordingService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * fix #3 — ghi âm cuộc gọi tư vấn (migration 119 của mobile).
 * {@code /zego/recording-callback} không cần đăng nhập ({@code SecurityConfig}): người gọi là ZegoCloud, chữ ký được
 * kiểm trước mọi thứ. {@code /jobs/recordings/purge} kiểm {@code X-Cron-Secret} như các job khác.
 */
@RestController
public class CallRecordingController {

    private final CallRecordingService recordings;
    private final PharmacistService pharmacists;
    private final ReminderJob jobs;
    private final ObjectMapper json;

    public CallRecordingController(CallRecordingService recordings, PharmacistService pharmacists, ReminderJob jobs,
                                   ObjectMapper json) {
        this.recordings = recordings;
        this.pharmacists = pharmacists;
        this.jobs = jobs;
        this.json = json;
    }

    @PostMapping("/zego/recording-callback")
    public ResponseEntity<Map<String, Object>> callback(HttpServletRequest request) throws IOException {
        JsonNode body;
        try {
            body = json.readTree(request.getInputStream());
        } catch (JacksonException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "malformed request body"));
        }
        HttpStatus status = recordings.callback(body);
        return ResponseEntity.status(status)
                .body(status.is2xxSuccessful() ? Map.of("code", 0) : Map.of("error", status.getReasonPhrase()));
    }

    /** pg_cron mỗi ngày: xoá tệp quá 30 ngày của phiên không có khiếu nại đang mở. */
    @PostMapping("/jobs/recordings/purge")
    public ResponseEntity<?> purge(@RequestHeader(value = "X-Cron-Secret", required = false) String secret) {
        if (!jobs.cronAuthorised(secret)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "unauthorised"));
        }
        return ResponseEntity.ok(JobRun.run("recordings-purge", recordings::purge));
    }

    /** Admin nghe lại cuộc gọi của phiên gắn với khiếu nại. URL ký sống 1 giờ. */
    @GetMapping("/admin/reports/{id}/recordings")
    public Map<String, Object> forReport(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        if (!pharmacists.isAdmin(jwt.getSubject())) throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
        List<Map<String, Object>> items = recordings.forReport(id);
        return Map.of("items", items, "retentionDays", 30);
    }
}
