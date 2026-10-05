package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.dto.response.AiReply;
import com.dfoi.drfamilyoi.dto.response.MedicationCheck;
import com.dfoi.drfamilyoi.service.AiService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * The assistant (S28). Needs GEMINI_API_KEY — without it this answers 503 and the
 * rest of the service still works — and migration 025's find_drugs in Supabase.
 */
@RestController
public class AiController {

    private final AiService ai;

    public AiController(AiService ai) {
        this.ai = ai;
    }

    @PostMapping("/ai/chat")
    public AiReply chat(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) JsonNode body) {
        return ai.chat(jwt, body);
    }

    /** DFOI-42 / DFOI-60: {@code {"name": "Augmentin"}} → conflicts with the profile and the active plans. */
    @PostMapping("/ai/medication-check")
    public MedicationCheck medicationCheck(@AuthenticationPrincipal Jwt jwt,
                                           @RequestBody(required = false) JsonNode body) {
        return ai.checkMedication(jwt, body);
    }
}
