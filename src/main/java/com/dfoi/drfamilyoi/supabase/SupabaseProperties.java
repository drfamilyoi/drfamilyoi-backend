package com.dfoi.drfamilyoi.supabase;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The Supabase project this service sits beside.
 *
 * @param url            project URL, e.g. https://xxxx.supabase.co. Same value the
 *                       Flutter app ships with.
 * @param publishableKey the {@code sb_publishable_…} key. An identifier, not a
 *                       credential — it is in the APK too.
 * @param serviceRoleKey bypasses RLS entirely. Optional at boot on purpose: the
 *                       service must still answer /health without it, and only
 *                       system-acting operations (payment webhooks, reminder
 *                       cron, pharmacist review, temporary-report storage and
 *                       cleanup) may touch it.
 */
@ConfigurationProperties(prefix = "supabase")
public record SupabaseProperties(String url, String publishableKey, String serviceRoleKey) {

    public String jwksUri() {
        return url + "/auth/v1/.well-known/jwks.json";
    }

    public String issuer() {
        return url + "/auth/v1";
    }
}
