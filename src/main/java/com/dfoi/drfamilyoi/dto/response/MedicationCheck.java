package com.dfoi.drfamilyoi.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * What {@code POST /ai/medication-check} answers (DFOI-42, DFOI-60): the drug the
 * user is about to save (S19 → S23), or nothing for the plans alone (S24), checked
 * together with their active plans against their allergies, chronic conditions and
 * each other. No model call — every conflict is a text match in what
 * {@code find_drugs} returned, or a curated pair (migration 044), so each one carries
 * its evidence or its source.
 *
 * @param risk        the highest conflict risk; {@code NONE} when there is no conflict. Foods never count
 * @param conflicts   allergies first, then conditions, then drug pairs (curated first); with a name, only
 *                    those involving that drug, without one, every one
 * @param checked     the names sent to find_drugs: the new drug first, then the active plans
 * @param unverified  checked names with no monograph behind them — nothing could be checked for these
 * @param ingredients each checked name → the monograph ingredients it resolved to, so the app can
 *                    map a conflict's ingredient names back onto its own plans (S24's matrix)
 * @param uncheckedProfile profile allergies/conditions too short to match safely (e.g. "Gan", "Sữa") —
 *                    nothing was checked for them; the app asks the user to write them more specifically
 *                    ("Bệnh gan", "Sữa bò")
 * @param foods       {@code FOOD} notes from 044 (Warfarin ↔ foods rich in vitamin K): information shown
 *                    with the save, never a reason to stop it; filtered like {@code conflicts}
 */
public record MedicationCheck(String risk, List<Conflict> conflicts, List<String> checked, List<String> unverified,
                              Map<String, List<String>> ingredients, List<String> uncheckedProfile,
                              List<Conflict> foods) {

    /**
     * @param type     {@code ALLERGY}, {@code CONDITION}, {@code INTERACTION} or {@code FOOD}
     * @param risk     {@code HIGH} for an allergy, {@code CAUTION} for the others — a curated pair
     *                 (044) carries its own severity
     * @param drugs    the one drug for an allergy, condition or food, both drugs for an interaction
     * @param about    the allergy or condition as the profile spells it; the {@code food_tags} tag for a
     *                 food; null for an interaction
     * @param evidence the monograph sentence (or the product's ingredient list) that matched; empty for a
     *                 curated pair
     * @param message  the warning line — the same one the chat appends to an answer
     * @param source   where a curated pair comes from (a drug label); absent for monograph matches
     */
    public record Conflict(String type, String risk, List<String> drugs, String about, String evidence,
                           String message, @JsonInclude(JsonInclude.Include.NON_NULL) String source) {
        public Conflict(String type, String risk, List<String> drugs, String about, String evidence, String message) {
            this(type, risk, drugs, about, evidence, message, null);
        }
    }
}
