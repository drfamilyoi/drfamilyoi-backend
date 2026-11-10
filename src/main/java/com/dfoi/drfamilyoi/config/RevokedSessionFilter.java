package com.dfoi.drfamilyoi.config;

import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * DFOI-388: a token whose session was revoked (password changed on another device, or signed out)
 * is refused at once instead of living out its hour. The JWT check above is stateless, so this asks
 * GoTrue — {@code GET /auth/v1/user} answers 403 {@code session_not_found} once the session row is gone.
 * PostgREST does the same check itself (migration 107). The app signs out when it sees the header.
 */
public class RevokedSessionFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RevokedSessionFilter.class);

    /** How long a session GoTrue confirmed is trusted without asking again. */
    static final long TRUST_MS = 30_000;

    private final Predicate<Jwt> sessionExists;
    private final LongSupplier clock;
    // ponytail: unbounded until it hits the cap, then cleared; an LRU if traffic ever makes that churn.
    private final Map<String, Long> trustedUntil = new ConcurrentHashMap<>();

    RevokedSessionFilter(Predicate<Jwt> sessionExists, LongSupplier clock) {
        this.sessionExists = sessionExists;
        this.clock = clock;
    }

    public static RevokedSessionFilter gotrue(ObjectProvider<SupabaseClients> supabase) {
        return new RevokedSessionFilter(jwt -> {
            SupabaseClients clients = supabase.getIfAvailable();
            if (clients == null) return true;
            try {
                clients.asUser(jwt).get().uri("/auth/v1/user").retrieve().toBodilessEntity();
                return true;
            } catch (PostgrestException e) {
                int status = e.getStatus().value();
                if (status == 401 || status == 403) return false;
                throw e;
            }
        }, System::currentTimeMillis);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Jwt jwt) {
            String session = jwt.getClaimAsString("session_id");
            if (session != null && !alive(session, jwt)) {
                response.setStatus(HttpStatus.UNAUTHORIZED.value());
                response.setHeader("X-Session-Revoked", "1");
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getWriter().write("{\"error\":\"session revoked\"}");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private boolean alive(String session, Jwt jwt) {
        long now = clock.getAsLong();
        Long until = trustedUntil.get(session);
        if (until != null && until > now) return true;
        boolean exists;
        try {
            exists = sessionExists.test(jwt);
        } catch (RuntimeException e) {
            // ponytail: fail open — a GoTrue outage must not take the whole API down; the token still expires.
            log.warn("[auth] could not check session: {}", e.getMessage());
            return true;
        }
        if (exists) {
            if (trustedUntil.size() > 10_000) trustedUntil.clear();
            trustedUntil.put(session, now + TRUST_MS);
        } else {
            trustedUntil.remove(session);
        }
        return exists;
    }
}
