package com.dfoi.drfamilyoi.config;

import io.sentry.Sentry;
import io.sentry.SentryEvent;
import io.sentry.SentryOptions;
import io.sentry.ISpan;
import io.sentry.protocol.Request;
import io.sentry.protocol.User;
import io.sentry.spring7.SentryUserProvider;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * DFOI-447 privacy (AC3): an event keeps the method and the path, never a body, header, query string or cookie;
 * the user is the auth uuid only. Bodies are also off at the source ({@code max-request-body-size: none}).
 */
@Configuration
public class SentryConfig {

    private static final double DEFAULT_SAMPLE_RATE = 1.0;
    private static final double PRODUCTION_SAMPLE_RATE = 0.2;

    /** Named distinctly from starter's sentryOptionsConfiguration so Spring keeps both beans. */
    @Bean
    Sentry.OptionsConfiguration<SentryOptions> sentryEnvironmentDefaults() {
        return options -> applyEnvironmentDefaults(options, System.getenv("SENTRY_TRACES_SAMPLE_RATE"));
    }

    static void applyEnvironmentDefaults(SentryOptions options, String explicitSampleRate) {
        if (explicitSampleRate != null && !explicitSampleRate.isBlank()) return;
        String env = options.getEnvironment();
        boolean isProd = "production".equalsIgnoreCase(env) || "prod".equalsIgnoreCase(env);
        options.setTracesSampleRate(isProd ? PRODUCTION_SAMPLE_RATE : DEFAULT_SAMPLE_RATE);
    }

    @Bean
    SentryOptions.BeforeSendCallback sentryScrubber() {
        return (event, hint) -> scrub(event);
    }

    @Bean
    SentryUserProvider sentryJwtUser() {
        return () -> {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth == null || !(auth.getPrincipal() instanceof Jwt jwt)) return null;
            User u = new User();
            u.setId(jwt.getSubject());
            return u;
        };
    }

    /** Puts the trace id in the MDC so every log line of a request can be found from its Sentry event. */
    @Bean
    OncePerRequestFilter sentryTraceIdInLogs() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                    throws ServletException, IOException {
                ISpan span = Sentry.getSpan();
                if (span != null) MDC.put("traceId", span.getSpanContext().getTraceId().toString());
                try {
                    chain.doFilter(req, res);
                } finally {
                    MDC.remove("traceId");
                }
            }
        };
    }

    static SentryEvent scrub(SentryEvent event) {
        Request r = event.getRequest();
        if (r != null) {
            r.setData(null);
            r.setHeaders(null);
            r.setCookies(null);
            r.setQueryString(null);
            r.setEnvs(null);
            r.setOthers(null);
        }
        return event;
    }
}
