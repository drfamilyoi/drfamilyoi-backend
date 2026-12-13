package com.dfoi.drfamilyoi.dto.response;

/**
 * What the pharmacist app routes on after Supabase sign-in (DFOI-169, SDD 3.1.6).
 *
 * @param pharmacistStatus {@code NONE}, {@code PENDING}, {@code REJECTED}, {@code APPROVED} or {@code SUSPENDED}
 * @param reason           the rejection reason when REJECTED, the suspension reason when SUSPENDED, else null
 */
public record PharmacistSession(String id, String role, String pharmacistStatus,
                                String fullName, String email, String avatarUrl, String reason) {

    /** The response body: {@code {"user": {...}}}, as specified in DFOI-169. */
    public record Response(PharmacistSession user) {
    }
}
