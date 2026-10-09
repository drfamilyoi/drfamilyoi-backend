package com.dfoi.drfamilyoi.ai;

import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/**
 * One row of {@code drug_interactions} (migration 044): ingredients on one side, and on the other
 * either ingredients ({@code drugsB}) or a {@code food_tags} tag ({@code foodTag}). Hand-written
 * from drug labels and checked next to the monographs, whose interaction sections are often empty —
 * without it DFOI-60 caught 8 of 25 classic pairs.
 *
 * @param foodTag  null for a drug–drug pair
 * @param severity {@code HIGH} or {@code CAUTION}
 * @param reviewed false until a pharmacist signs the row off; the warning then says so
 */
public record CuratedPair(String id, List<String> drugsA, List<String> drugsB, String foodTag, String severity,
                          String effect, String advice, String source, boolean reviewed) {

    public static final String SELECT = "id,drugs_a,drugs_b,food_tag,severity,effect,advice,source,reviewed_at";

    /** PostgREST rows → pairs. Anything but {@code HIGH} reads as {@code CAUTION}, as AiReply does. */
    public static List<CuratedPair> parse(JsonNode rows) {
        List<CuratedPair> out = new ArrayList<>();
        if (rows == null) return out;
        for (JsonNode r : rows) {
            String tag = r.path("food_tag").asString("");
            out.add(new CuratedPair(r.path("id").asString(""), strings(r.path("drugs_a")), strings(r.path("drugs_b")),
                    tag.isBlank() ? null : tag,
                    "HIGH".equals(r.path("severity").asString("")) ? "HIGH" : "CAUTION",
                    r.path("effect").asString(""), r.path("advice").asString(""), r.path("source").asString(""),
                    !r.path("reviewed_at").asString("").isBlank()));
        }
        return out;
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        for (JsonNode s : array) {
            String v = s.asString("");
            if (!v.isBlank()) out.add(v);
        }
        return List.copyOf(out);
    }
}
