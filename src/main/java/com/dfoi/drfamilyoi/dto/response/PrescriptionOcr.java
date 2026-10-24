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
     */
    public record Drug(String name, String strength, String perTime, String instructions, Integer durationDays) {
    }
}
