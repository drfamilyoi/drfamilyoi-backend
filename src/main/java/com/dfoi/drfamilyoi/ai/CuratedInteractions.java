package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.response.AiReply;
import com.dfoi.drfamilyoi.dto.response.MedicationCheck;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Migration 044's curated pairs against what {@code find_drugs} returned. Shared by
 * {@code POST /ai/medication-check} (S23/S24) and the chat, like the rest of
 * {@link Verifier}'s conflict net. Pure: every rule is a unit test.
 */
public final class CuratedInteractions {

    static final String UNREVIEWED = " (Thông tin tham khảo, chưa được dược sĩ DrFamilyOi duyệt.)";

    private CuratedInteractions() {
    }

    /**
     * Drug–drug pairs among {@code items}, each side from a different item — two ingredients of one
     * product are meant to be taken together. {@code drugs} holds the names the app already knows:
     * the monograph's, or the product's when no monograph came back.
     */
    public static List<MedicationCheck.Conflict> drugPairs(List<JsonNode> items, List<CuratedPair> pairs) {
        List<MedicationCheck.Conflict> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (CuratedPair pair : pairs) {
            if (pair.foodTag() != null) continue;
            for (int i = 0; i < items.size(); i++) {
                String a = match(items.get(i), pair.drugsA());
                if (a == null) continue;
                for (int j = 0; j < items.size(); j++) {
                    String b = j == i ? null : match(items.get(j), pair.drugsB());
                    if (b == null || a.equals(b)) continue;
                    // Unordered: a row listing the same names on both sides must not warn twice.
                    if (!seen.add(pair.id() + "|" + (a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a))) continue;
                    out.add(new MedicationCheck.Conflict("INTERACTION", pair.severity(), List.of(a, b), null, "",
                            "⚠ " + a + " + " + b + ": " + text(pair), pair.source()));
                }
            }
        }
        return out;
    }

    /**
     * Food pairs for the drugs in {@code items}: every food pair when {@code tags} is null (S19 →
     * S23 lists what to watch with the new drug), else only the tags of foods the user asked about
     * (chat). {@code about} is the food tag. Never part of the risk of a medication check.
     */
    public static List<MedicationCheck.Conflict> foodNotes(List<JsonNode> items, Set<String> tags,
                                                           List<CuratedPair> pairs) {
        List<MedicationCheck.Conflict> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (CuratedPair pair : pairs) {
            if (pair.foodTag() == null || (tags != null && !tags.contains(pair.foodTag()))) continue;
            for (JsonNode item : items) {
                String drug = match(item, pair.drugsA());
                if (drug == null || !seen.add(pair.id() + "|" + drug)) continue;
                out.add(new MedicationCheck.Conflict("FOOD", pair.severity(), List.of(drug), pair.foodTag(), "",
                        "⚠ Đang dùng " + drug + ": " + text(pair), pair.source()));
            }
        }
        return out;
    }

    /** Every tag of every food {@code find_foods} matched this turn. */
    public static Set<String> foodTags(List<JsonNode> foods) {
        Set<String> tags = new LinkedHashSet<>();
        for (JsonNode item : foods) {
            if (!"food".equals(item.path("match").asString(""))) continue;
            for (JsonNode t : item.path("food").path("tags")) tags.add(t.asString(""));
        }
        tags.remove("");
        return tags;
    }

    /** Chat: one line per note under the answer, risk raised to the note's, pharmacist chip offered. */
    public static AiReply attachFoodNotes(AiReply reply, List<MedicationCheck.Conflict> notes) {
        if (notes.isEmpty()) return reply;
        List<String> lines = new ArrayList<>();
        List<String> trace = new ArrayList<>(reply.trace());
        String risk = reply.risk();
        for (MedicationCheck.Conflict n : notes) {
            lines.add(n.message());
            trace.add("check_food " + n.drugs().get(0) + " ↔ " + n.about() + " → " + n.risk());
            risk = Verifier.max(risk, n.risk());
        }
        return new AiReply(reply.reply() + "\n\n" + String.join("\n", lines), risk, reply.citations(),
                reply.unverified(), List.of(Verifier.ASK_PHARMACIST), trace, reply.schedule());
    }

    /**
     * The name {@code item} goes by when one of {@code terms} is among its ingredients: the matching
     * monograph's name, else the product's (Tadalafil, Nitroglycerin and some iron salts have no
     * monograph, only products). Null when none is.
     */
    static String match(JsonNode item, List<String> terms) {
        for (JsonNode m : item.path("monographs")) {
            String name = m.path("active_ingredient_name").asString("");
            if (hits(name, terms)) return name;
        }
        JsonNode p = item.path("product");
        if (p.isObject() && hits(p.path("hoat_chat_chinh").asString(""), terms)) return p.path("ten_thuoc").asString("");
        return null;
    }

    /**
     * Whole words after {@link Verifier#key}, so "Calci carbonat" never hits "Calcitriol"; an English
     * trailing "e" is allowed ("Fluconazole" in a product's ingredients). Terms under 5 letters never
     * match — 044 spells the salt out ("Sắt sulfat") instead.
     */
    static boolean hits(String text, List<String> terms) {
        String k = Verifier.key(text);
        for (String t : terms) {
            String term = Verifier.key(t).trim();
            if (term.length() >= 5
                    && Pattern.compile("(?<!\\p{L})" + Pattern.quote(term) + "e?(?!\\p{L})").matcher(k).find()) return true;
        }
        return false;
    }

    private static String text(CuratedPair p) {
        return p.effect() + " " + p.advice() + (p.reviewed() ? "" : UNREVIEWED);
    }
}
