package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.ai.AiService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

import java.util.Map;

/** The assistant (S28). Needs GEMINI_API_KEY; without it this answers 503 and the rest of the service still works. */
@RestController
public class AiController {

    private final AiService ai;

    public AiController(AiService ai) {
        this.ai = ai;
    }

    @PostMapping("/ai/chat")
    public Map<String, String> chat(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) JsonNode body) {
        return Map.of("reply", ai.chat(jwt, body));
    }
}
