package com.dfoi.drfamilyoi.supabase;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The Supabase project this service sits beside.
 *
 * @param url            project URL, e.g. https://xxxx.supabase.co. Same value the
 *                       Flutter app ships with.
 * @param publishableKey the {@code sb_publishable_…} key. An identifier, not a
 *                       credential — it is in the APK too.
 * @param secretKey Supabase {@code sb_secret_...} server key. It authorizes the
 *                  database {@code service_role} and bypasses RLS entirely.
 *                  Optional at boot so /health still works without it; only
 *                  system-acting operations may use it.
 */
@ConfigurationProperties(prefix = "supabase")
public record SupabaseProperties(String url, String publishableKey, String secretKey) {

    public String jwksUri() {
        return url + "/auth/v1/.well-known/jwks.json";
    }

    public String issuer() {
        return url + "/auth/v1";
    }
}
