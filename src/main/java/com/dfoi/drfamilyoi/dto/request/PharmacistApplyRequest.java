package com.dfoi.drfamilyoi.dto.request;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * {@code POST /pharmacist/apply} — S54. The storage paths are claims, not facts:
 * the service checks each one belongs to the caller before it is recorded.
 *
 * {@code yearsExperience} is a {@link Number} rather than an int so that a
 * fractional value is refused instead of silently truncated.
 */
public record PharmacistApplyRequest(
        @JsonProperty("license_path") String licensePath,
        @JsonProperty("diploma_path") String diplomaPath,
        @JsonProperty("payout_qr_path") String payoutQrPath,
        String specialty,
        @JsonProperty("years_experience") Number yearsExperience,
        @JsonProperty("bank_name") String bankName,
        @JsonProperty("bank_account_number") String bankAccountNumber,
        @JsonProperty("bank_account_name") String bankAccountName) {
}
