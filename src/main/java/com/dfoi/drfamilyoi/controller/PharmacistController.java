package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.dto.request.PharmacistApplicationForm;
import com.dfoi.drfamilyoi.dto.request.ReviewApplicationRequest;
import com.dfoi.drfamilyoi.dto.response.PharmacistSession;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.ApplicationPrecheckService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * UC-15 and the pharmacist session (SDD 3.1.2: everything but identity goes
 * through Spring Boot). Supabase Auth signs the pharmacist in; these endpoints
 * take it from there. The review endpoint is the only thing in the system that
 * can change a user's role; its ADMIN check lives in the SQL function.
 */
@RestController
public class PharmacistController {

    private final PharmacistService pharmacists;
    private final ApplicationPrecheckService prechecks;

    public PharmacistController(PharmacistService pharmacists, ApplicationPrecheckService prechecks) {
        this.pharmacists = pharmacists;
        this.prechecks = prechecks;
    }

    /** DFOI-336: run the pre-check of one PENDING application now. */
    @PostMapping("/admin/pharmacist-applications/{id}/precheck")
    public Map<String, Object> recheck(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        checkAdminRole(jwt);
        return prechecks.recheck(id);
    }

    /** DFOI-169. Where a signed-in pharmacist stands; always 200 for a valid token. */
    @GetMapping("/api/v1/auth/pharmacist/session")
    public PharmacistSession.Response session(@AuthenticationPrincipal Jwt jwt) {
        return new PharmacistSession.Response(pharmacists.session(jwt));
    }

    /** DFOI-170. The application wizard's submit (p03 → p04 → p44), files included. */
    @PostMapping(path = "/api/v1/pharmacist-applications", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, String> submit(@AuthenticationPrincipal Jwt jwt,
                                      @ModelAttribute PharmacistApplicationForm form) {
        return pharmacists.submit(jwt, form);
    }

    @PostMapping("/admin/pharmacist-applications/{id}/review")
    public Map<String, String> review(@AuthenticationPrincipal Jwt jwt,
                                      @PathVariable String id,
                                      @RequestBody(required = false) ReviewApplicationRequest body) {
        // 1. Kiểm tra quyền trực tiếp từ DB (Single Source of Truth)
        checkAdminRole(jwt);

        // 2. Lấy adminId để lưu vào cột reviewed_by (Audit Trail)
        String adminId = jwt.getSubject();

        // 3. Gọi Service
        return Collections.singletonMap("status", pharmacists.review(adminId, id, body));
    }

    //request update change application cua admin

    @PostMapping("/admin/pharmacist-applications/{id}/request-changes")
    public Map<String, String> requestChanges(@AuthenticationPrincipal Jwt jwt,
                                              @PathVariable String id,
                                              @RequestBody Map<String, String> body) {
        checkAdminRole(jwt);

        String notes = body.get("notes");
        String adminId = jwt.getSubject();

        return Collections.singletonMap("status", pharmacists.requestChangeApplication(adminId, id, notes));
    }

    // lay ra toan bo application cua duoc si
    @GetMapping("/admin/pharmacist-applications")
    public List<Map<String, Object>> getApplications(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false, defaultValue = "PENDING") String status
    ) {
        checkAdminRole(jwt);
        return pharmacists.getApplications(status);
    }

    @GetMapping("/admin/pharmacist-applications/{id}")
    public Map<String, Object> getApplication(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        checkAdminRole(jwt);
        return pharmacists.getApplication(id.toString());
    }

    // phan lay ra list pharmacist va suspend + activate
    @GetMapping("/admin/pharmacists")
    public Map<String, Object> getPharmacists(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String flagStatus,
            @RequestParam(name = "is_clinical_reviewer", required = false) Boolean isClinicalReviewer,
            @RequestParam(required = false) Boolean suspended) {
        checkAdminRole(jwt);
        return pharmacists.getPharmacistProfiles(flagStatus, isClinicalReviewer, suspended);
    }

    // xem chi tiet co canh bao khieu nai lap lai cua duoc si
    @GetMapping("/admin/pharmacists/{id}/flag")
    public Map<String, Object> getPharmacistFlag(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id) {
        checkAdminRole(jwt);
        return pharmacists.getPharmacistFlagDetail(id);
    }

    // bo qua co canh bao khieu nai lap lai (dismiss)
    @PostMapping("/admin/pharmacists/{id}/flag/dismiss")
    public Map<String, Object> dismissPharmacistFlag(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        checkAdminRole(jwt);
        String reason = null;
        if (body != null && body.get("reason") instanceof String s) {
            reason = s;
        } else if (body != null && body.get("reason") != null) {
            reason = body.get("reason").toString();
        }
        return pharmacists.dismissPharmacistFlag(jwt.getSubject(), id, reason);
    }

    // xem chi tiet ho so mot duoc si
    @GetMapping("/admin/pharmacists/{id}")
    public Map<String, Object> getPharmacistDetail(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        checkAdminRole(jwt);
        return pharmacists.getPharmacistDetail(id);
    }

    @PostMapping("/admin/pharmacists/{id}/suspend")
    public Map<String, String> suspendPharmacist(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        checkAdminRole(jwt);
        String reason = null;
        if (body != null) {
            Object r = body.get("reason");
            if (r == null) r = body.get("suspension_reason");
            if (r != null) reason = r.toString();
        }
        return pharmacists.suspendPharmacist(id, reason);
    }

    @PostMapping("/admin/pharmacists/{id}/activate")
    public Map<String, String> activatePharmacist(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        checkAdminRole(jwt);
        return pharmacists.activatePharmacist(id, body);
    }

    @PatchMapping("/admin/pharmacists/{id}/reviewer")
    public Map<String, Object> updateReviewer(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        checkAdminRole(jwt);
        Object flag = body != null ? body.get("is_clinical_reviewer") : null;
        if (!(flag instanceof Boolean isReviewer)) {
            throw HttpError.badRequest("is_clinical_reviewer must be a boolean");
        }
        return pharmacists.updateClinicalReviewer(id, isReviewer);
    }

    private void checkAdminRole(Jwt jwt) {
        String userId = jwt.getSubject();
        if (!pharmacists.isAdmin(userId)) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
        }
    }
}
