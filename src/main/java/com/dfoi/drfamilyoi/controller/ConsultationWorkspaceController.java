package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.cache.JsonCache;
import com.dfoi.drfamilyoi.service.ComplaintService;
import com.dfoi.drfamilyoi.service.ConsultationWorkspaceService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * An accepted consultation and what follows it (migration 065). Request / accept / reject / cancel
 * are DFOI-235/237 ({@code ConsultationController}, Huy); these paths do not overlap with them —
 * {@code /consultations/mine} is a literal segment, so it wins over his {@code /{id}}. Chat messages
 * ({@code /consultations/{id}/messages}) are served by {@code ConsultationChatController} (DFOI-239).
 */
@RestController
public class ConsultationWorkspaceController {

    public record RatingBody(Integer rating, String feedback) { }
    public record NoteBody(String content) { }
    /** category (mới) do client chọn; queue / priority / target_pharmacist_id luôn do server quyết định. */
    public record ReportBody(String topic, String category, String reason, String sessionId, List<String> messageIds) { }
    public record ReportUpdateBody(String status, String adminNotes, Boolean refund, java.time.OffsetDateTime expectedUpdatedAt) { }

    private final ConsultationWorkspaceService consultations;
    private final ComplaintService complaints;
    private JsonCache cache = JsonCache.OFF;

    @Autowired(required = false)
    void setCache(JsonCache cache) {
        this.cache = cache;
    }

    public ConsultationWorkspaceController(ConsultationWorkspaceService consultations, ComplaintService complaints) {
        this.consultations = consultations;
        this.complaints = complaints;
    }

    @GetMapping("/api/v1/consultations/mine")
    public JsonNode mine(@AuthenticationPrincipal Jwt jwt, @RequestParam String status) {
        return consultations.mine(jwt.getSubject(), status);
    }

    // ---- end + rating (DFOI-49) --------------------------------------------------------------

    @PostMapping("/api/v1/consultations/{id}/end")
    public JsonNode end(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return touched(jwt, consultations.end(jwt.getSubject(), id));
    }

    @PostMapping("/api/v1/consultations/{id}/rating")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode rate(@AuthenticationPrincipal Jwt jwt, @PathVariable String id, @RequestBody RatingBody body) {
        return touched(jwt, consultations.rate(jwt.getSubject(), id, body.rating(), body.feedback()));
    }

    /** End and rating change S54/S58 and P28/P52: drop both sides' cached history. */
    private JsonNode touched(Jwt jwt, JsonNode session) {
        HistoryController.touch(cache, jwt.getSubject(),
                session == null ? null : session.path("patientId").asString(""),
                session == null ? null : session.path("pharmacistId").asString(""));
        return session;
    }

    // ---- pharmacist note (DFOI-30) and reviews (DFOI-31) -------------------------------------

    @GetMapping("/api/v1/consultations/{id}/note")
    public JsonNode note(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return consultations.note(jwt.getSubject(), id);
    }

    @PutMapping("/api/v1/consultations/{id}/note")
    public JsonNode saveNote(@AuthenticationPrincipal Jwt jwt, @PathVariable String id, @RequestBody NoteBody body) {
        return consultations.saveNote(jwt.getSubject(), id, body.content());
    }

    @GetMapping("/api/v1/consultations/{id}/emr")
    public JsonNode emr(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return consultations.emr(jwt.getSubject(), id);
    }

    @GetMapping("/api/v1/pharmacist/reviews")
    public JsonNode reviews(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "0") int page,
                            @RequestParam(defaultValue = "20") int size,
                            @RequestParam(required = false) Integer minRating,
                            @RequestParam(required = false) Integer maxRating) {
        return consultations.reviews(jwt.getSubject(), page, size, minRating, maxRating);
    }

    @GetMapping("/api/v1/pharmacist/reviews/{id}/history")
    public JsonNode reviewHistory(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                                  @RequestParam(defaultValue = "0") long after) {
        return consultations.reviewHistory(jwt.getSubject(), id, after);
    }

    // ---- complaints (DFOI-55) ----------------------------------------------------------------

    @PostMapping("/api/v1/reports")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode submit(@AuthenticationPrincipal Jwt jwt, @RequestBody ReportBody body) {
        return complaints.submit(jwt, jwt.getSubject(), body.topic(), body.category(), body.reason(), body.sessionId(), body.messageIds());
    }

    @GetMapping("/api/v1/reports")
    public JsonNode myReports(@AuthenticationPrincipal Jwt jwt) {
        return complaints.mine(jwt.getSubject());
    }

    /** DFOI-20 (admin web) calls this; the function refuses anyone without role ADMIN. */
    @PatchMapping("/admin/reports/{id}")
    public JsonNode updateReport(@AuthenticationPrincipal Jwt jwt, @PathVariable String id,
                                 @RequestBody ReportUpdateBody body) {
        return complaints.adminUpdate(jwt.getSubject(), id, body.status(), body.adminNotes(), Boolean.TRUE.equals(body.refund()), body.expectedUpdatedAt());
    }
}
