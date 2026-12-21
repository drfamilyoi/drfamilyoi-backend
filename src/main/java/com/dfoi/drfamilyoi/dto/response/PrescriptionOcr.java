package com.dfoi.drfamilyoi.dto.response;

import java.util.List;

/**
 * What {@code POST /ai/prescription-ocr} answers (DFOI-41): the drugs Gemini read off the
 * photo. A draft only; the app reviews each one in S19 before saving.
 *
 * @param drugs in the order printed; empty when the photo is not a prescription
 */
public record PrescriptionOcr(List<Drug> drugs) {

    /**
     * @param strength     "" when none is printed
     * @param perTime      the amount per dose ("1 viên"); "" when not written
     * @param durationDays 1–365, or null when not written
     * @param quantity     the total amount to buy or dispense ("9 Viên" → 9), 0 < n ≤ 1000, or null when not written;
     *                     the app checks it against dose × times per day × days
     * @param quantityUnit the unit of {@code quantity} as printed ("viên", "gói", "chai"); "" when none
     * @param unclear      true when Gemini could not read every letter of the name for sure (blurred,
     *                     handwritten, cut off); the app counts it against its confidence score
     */
    public record Drug(String name, String strength, String perTime, String instructions, Integer durationDays,
                       Double quantity, String quantityUnit, boolean unclear) {
    }
}
