package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.dto.request.PharmacistApplyRequest;
import com.dfoi.drfamilyoi.dto.request.ReviewApplicationRequest;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.PharmacistService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.List;
import java.util.Map;

@RestController
public class PharmacistController {

    private final PharmacistService pharmacists;

    public PharmacistController(PharmacistService pharmacists) {
        this.pharmacists = pharmacists;
    }

    @PostMapping("/pharmacist/apply")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> apply(@AuthenticationPrincipal Jwt jwt,
                                     @RequestBody(required = false) PharmacistApplyRequest body) {
        return pharmacists.apply(jwt.getSubject(), body);
    }

    @PostMapping("/admin/pharmacist-applications/{id}/review")
    public Map<String, String> review(@AuthenticationPrincipal Jwt jwt,
                                      @PathVariable String id,
                                      @RequestBody(required = false) ReviewApplicationRequest body) {
        
        // 1. Kiểm tra quyền trực tiếp từ JWT (Auth Hook)
        Map<String, Object> appMetadata = jwt.getClaim("app_metadata");
        String role = appMetadata != null ? (String) appMetadata.get("role") : null;
        if (!"ADMIN".equals(role)) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
        }

        // 2. Lấy adminId để lưu vào cột reviewed_by (Audit Trail)
        String adminId = jwt.getSubject();

        // 3. Gọi Service
        return Collections.singletonMap("status", pharmacists.review(adminId, id, body));
    }

    @GetMapping("/admin/pharmacist-applications")
    public List<Map<String, Object>> getApplications(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false, defaultValue = "PENDING") String status
    ) {
        Map<String, Object> appMetadata = jwt.getClaim("app_metadata");
        String role = appMetadata != null ? (String) appMetadata.get("role") : null;
        if (!"ADMIN".equals(role)) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
        }

        return  pharmacists.getApplications(status);
    }
}
