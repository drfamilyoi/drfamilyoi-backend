package com.dfoi.drfamilyoi.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class RevokedSessionFilterTest {

    private final Set<String> sessions = new HashSet<>(Set.of("live"));
    private final AtomicInteger lookups = new AtomicInteger();
    private final AtomicLong now = new AtomicLong(1_000);
    private final RevokedSessionFilter filter = new RevokedSessionFilter(jwt -> {
        lookups.incrementAndGet();
        return sessions.contains(jwt.getClaimAsString("session_id"));
    }, now::get);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletResponse call(String session) throws Exception {
        Jwt.Builder jwt = Jwt.withTokenValue("t").header("alg", "ES256").subject("u");
        if (session != null) jwt.claim("session_id", session);
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt.build()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/me"), response, new MockFilterChain());
        return response;
    }

    @Test
    void liveSessionPassesAndIsTrustedForAWhile() throws Exception {
        assertThat(call("live").getStatus()).isEqualTo(200);
        assertThat(call("live").getStatus()).isEqualTo(200);
        assertThat(lookups).hasValue(1);

        sessions.remove("live"); // password changed elsewhere
        now.addAndGet(RevokedSessionFilter.TRUST_MS + 1);
        MockHttpServletResponse revoked = call("live");
        assertThat(revoked.getStatus()).isEqualTo(401);
        assertThat(revoked.getHeader("X-Session-Revoked")).isEqualTo("1");
    }

    @Test
    void revokedSessionIsRefusedAndAskedAgainEveryTime() throws Exception {
        assertThat(call("gone").getStatus()).isEqualTo(401);
        assertThat(call("gone").getStatus()).isEqualTo(401);
        assertThat(lookups).hasValue(2);
    }

    @Test
    void tokenWithoutSessionAndLookupOutagePass() throws Exception {
        assertThat(call(null).getStatus()).isEqualTo(200);
        assertThat(lookups).hasValue(0);

        RevokedSessionFilter down = new RevokedSessionFilter(jwt -> { throw new IllegalStateException("gotrue down"); }, now::get);
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "ES256").subject("u").claim("session_id", "x").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        MockHttpServletResponse response = new MockHttpServletResponse();
        down.doFilter(new MockHttpServletRequest("GET", "/me"), response, new MockFilterChain());
        assertThat(response.getStatus()).isEqualTo(200);
    }
}
