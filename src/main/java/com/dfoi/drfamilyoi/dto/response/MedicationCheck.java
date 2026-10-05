package com.dfoi.drfamilyoi.dto.response;

import java.util.List;
import java.util.Map;

/**
 * What {@code POST /ai/medication-check} answers (DFOI-42, DFOI-60): the drug the
 * user is about to save (S19 → S23), or nothing for the plans alone (S24), checked
 * together with their active plans against their allergies, chronic conditions and
 * each other. No model call — every conflict is a text match in what
 * {@code find_drugs} returned, so each one carries its evidence.
 *
 * @param risk        the highest conflict risk; {@code NONE} when there is no conflict
 * @param conflicts   allergies first, then conditions, then drug pairs; with a name, only those involving
 *                    that drug, without one, every one
 * @param checked     the names sent to find_drugs: the new drug first, then the active plans
 * @param unverified  checked names with no monograph behind them — nothing could be checked for these
 * @param ingredients each checked name → the monograph ingredients it resolved to, so the app can
 *                    map a conflict's ingredient names back onto its own plans (S24's matrix)
 * @param uncheckedProfile profile allergies/conditions too short to match safely (e.g. "Gan", "Sữa") —
 *                    nothing was checked for them; the app asks the user to write them more specifically
 *                    ("Bệnh gan", "Sữa bò")
 */
public record MedicationCheck(String risk, List<Conflict> conflicts, List<String> checked, List<String> unverified,
                              Map<String, List<String>> ingredients, List<String> uncheckedProfile) {

    /**
     * @param type     {@code ALLERGY}, {@code CONDITION} or {@code INTERACTION}
     * @param risk     {@code HIGH} for an allergy, {@code CAUTION} for the others
     * @param drugs    the one drug for an allergy or condition, both drugs for an interaction
     * @param about    the allergy or condition as the profile spells it; null for an interaction
     * @param evidence the monograph sentence (or the product's ingredient list) that matched
     * @param message  the warning line — the same one the chat appends to an answer
     */
    public record Conflict(String type, String risk, List<String> drugs, String about, String evidence,
                           String message) {
    }
}
