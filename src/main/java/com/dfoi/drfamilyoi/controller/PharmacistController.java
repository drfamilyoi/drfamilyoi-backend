package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.dto.request.PharmacistApplyRequest;
import com.dfoi.drfamilyoi.dto.request.ReviewApplicationRequest;
import com.dfoi.drfamilyoi.pharmacist.PharmacistService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collections;
import java.util.Map;

/**
 * UC-15. The review endpoint is the only thing in the system that can change a
 * user's role; the ADMIN check for it lives in the SQL function, next to the
 * power it guards. Applicants read their own application status straight from
 * Postgres under RLS, so there is no GET here.
 */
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

    @PostMapping("/pharmacist/applications/{id}/review")
    public Map<String, String> review(@AuthenticationPrincipal Jwt jwt,
                                      @PathVariable String id,
                                      @RequestBody(required = false) ReviewApplicationRequest body) {
        // singletonMap rather than Map.of: the function can answer null and the client should see it.
        return Collections.singletonMap("status", pharmacists.review(jwt.getSubject(), id, body));
    }
}
