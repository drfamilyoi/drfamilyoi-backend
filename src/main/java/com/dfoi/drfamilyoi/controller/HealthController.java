package com.dfoi.drfamilyoi.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Render pings this. Must not require auth and must not touch Supabase, or a
 * Supabase blip reads as the service being down.
 */
@RestController
public class HealthController {

    @GetMapping("/health")
    public Map<String, Boolean> health() {
        return Map.of("ok", true);
    }
}
