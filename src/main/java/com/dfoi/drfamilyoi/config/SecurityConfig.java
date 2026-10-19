package com.dfoi.drfamilyoi.config;

import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.http.HttpMethod;

import java.io.IOException;
import java.util.List;

/**
 * JWT verification, JWKS-based.
 *
 * Incoming tokens are checked against the Supabase project's public key set at
 * {@code /auth/v1/.well-known/jwks.json}. Asymmetric keys, so this server holds
 * only public material and cannot mint a token — there is no
 * {@code SUPABASE_JWT_SECRET} here and there must never be one.
 *
 * Prerequisite, verify before debugging any 401: the Supabase project must be on
 * JWT signing keys, not the legacy shared HS256 secret (Dashboard → Auth → JWT Keys).
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           org.springframework.beans.factory.ObjectProvider<BannedUserFilter> bannedFilterProvider) throws Exception {
        AuthenticationEntryPoint unauthorized = SecurityConfig::unauthorized;
        http
                .csrf(csrf -> csrf.disable())
                .cors(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // Render's ping. No auth, no database.
                        .requestMatchers("/health").permitAll()
                        .requestMatchers(HttpMethod.GET, "/health-reports/download/**").permitAll()
                        .requestMatchers("/swagger-ui/**", "/swagger-ui.html", "/v3/api-docs/**").permitAll()
                        // Not user endpoints: the gateway webhook is authenticated by
                        // its HMAC, the cron by X-Cron-Secret. Each handler checks
                        // its own credential before doing anything.
                        .requestMatchers("/payments/webhook/**", "/jobs/**").permitAll()
                        // ZegoCloud's room callbacks (DFOI-255): signed with ZEGO_CALLBACK_SECRET.
                        .requestMatchers(HttpMethod.POST, "/zego/callback").permitAll()
                        // Where gateways send the user back: a static "go back to the app" page.
                        .requestMatchers(HttpMethod.GET, "/payments/return").permitAll()
                        .anyRequest().authenticated()
                )
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(Customizer.withDefaults())
                        .authenticationEntryPoint(unauthorized)
                )
                .exceptionHandling(e -> e.authenticationEntryPoint(unauthorized));

        BannedUserFilter bannedFilter = bannedFilterProvider.getIfAvailable();
        if (bannedFilter != null) {
            http.addFilterAfter(bannedFilter, org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.class);
        }

        return http.build();
    }

    /**
     * Ngăn Spring Boot tự động đăng ký BannedUserFilter vào root servlet filter chain
     * (để filter chỉ chạy bên trong Spring Security sau BearerTokenAuthenticationFilter).
     */
    @Bean
    public org.springframework.boot.web.servlet.FilterRegistrationBean<BannedUserFilter> bannedUserFilterRegistration(
            org.springframework.beans.factory.ObjectProvider<BannedUserFilter> filterProvider) {
        BannedUserFilter filter = filterProvider.getIfAvailable();
        if (filter == null) {
            return null;
        }
        org.springframework.boot.web.servlet.FilterRegistrationBean<BannedUserFilter> registration =
                new org.springframework.boot.web.servlet.FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    /**
     * Fetched on first use, cached, and re-fetched when a token arrives signed by
     * a key that is not in the cached set — which is what makes key rotation a
     * non-event. Supabase signs with RS256 or ES256 depending on the key the
     * project generated, so both are accepted.
     */
    @Bean
    public JwtDecoder jwtDecoder(SupabaseProperties supabase) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(supabase.jwksUri())
                .jwsAlgorithms(algs -> {
                    algs.add(SignatureAlgorithm.RS256);
                    algs.add(SignatureAlgorithm.ES256);
                })
                .build();

        // Supabase stamps every signed-in user's token with aud=authenticated.
        // Without the check, a token minted for another audience on the same
        // issuer would sail through.
        OAuth2TokenValidator<Jwt> audience = new JwtClaimValidator<List<String>>(
                JwtClaimNames.AUD, aud -> aud != null && aud.contains("authenticated"));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(supabase.issuer()), audience));
        return decoder;
    }

    /**
     * Deliberately not echoing why the token failed: expired vs malformed vs bad
     * signature is free reconnaissance. Two messages only, matching what the
     * clients already handle.
     */
    private static void unauthorized(HttpServletRequest request, HttpServletResponse response,
                                     AuthenticationException e) throws IOException {
        String error = e instanceof InvalidBearerTokenException ? "invalid token" : "missing bearer token";
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"" + error + "\"}");
    }
}
