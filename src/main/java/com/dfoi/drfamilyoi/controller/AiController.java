package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.dto.response.AiReply;
import com.dfoi.drfamilyoi.dto.response.MedicationCheck;
import com.dfoi.drfamilyoi.dto.response.PrescriptionOcr;
import com.dfoi.drfamilyoi.service.AiService;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;

/**
 * The assistant (S28) and the medication check. {@code /ai/chat} needs GEMINI_API_KEY —
 * without it that endpoint answers 503 and the rest of the service still works — and
 * migration 025's find_drugs in Supabase. {@code /ai/medication-check} is model-free:
 * it needs only find_drugs (025/026). {@code /ai/prescription-ocr} needs the key too.
 */
@RestController
public class AiController {

    private final AiService ai;

    public AiController(AiService ai) {
        this.ai = ai;
    }

    /** {@code X-AI-Route: fallback} = the app's one retry after a 502, over the second Gemini route. */
    @PostMapping("/ai/chat")
    public AiReply chat(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) JsonNode body,
                        @RequestHeader(value = "X-AI-Route", required = false) String route) {
        return ai.chat(jwt, body, "fallback".equals(route));
    }

    /** DFOI-42 / DFOI-60: {@code {"name": "Augmentin"}} → conflicts with the profile and the active plans. */
    @PostMapping("/ai/medication-check")
    public MedicationCheck medicationCheck(@AuthenticationPrincipal Jwt jwt,
                                           @RequestBody(required = false) JsonNode body) {
        return ai.checkMedication(jwt, body);
    }

    /** DFOI-41: multipart {@code image} (a photo of a prescription) → the drugs on it. The image is never stored. */
    @PostMapping(path = "/ai/prescription-ocr", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public PrescriptionOcr prescriptionOcr(@AuthenticationPrincipal Jwt jwt,
                                           @RequestPart(name = "image", required = false) MultipartFile image) {
        return ai.readPrescription(jwt, image);
    }
}
