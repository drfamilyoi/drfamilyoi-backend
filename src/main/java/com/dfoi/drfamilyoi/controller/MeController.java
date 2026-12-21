package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * The whole chain in one endpoint: JWKS verify → forwarded token → RLS.
 * If this returns your own row and nothing else, the architecture works.
 * Keep it — it is the fastest way to tell a broken deploy from a broken policy.
 */
@RestController
public class MeController {

    private static final ParameterizedTypeReference<Map<String, Object>> ROW = new ParameterizedTypeReference<>() {};

    private final SupabaseClients supabase;

    public MeController(SupabaseClients supabase) {
        this.supabase = supabase;
    }

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal Jwt jwt) {
        return supabase.asUser(jwt).get()
                .uri(uri -> uri.path("/rest/v1/users")
                        .queryParam("select", "id,full_name,role")
                        .queryParam("id", "eq." + jwt.getSubject())
                        .build())
                .accept(SupabaseClients.SINGLE_OBJECT)
                .retrieve()
                .body(ROW);
    }
}
