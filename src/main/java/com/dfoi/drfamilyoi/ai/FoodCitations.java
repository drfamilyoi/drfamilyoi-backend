package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.response.AiReply;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Migration 032's one rule for food numbers: whoever uses a food's numbers quotes
 * that food's {@code citation} word for word. Code does the quoting, not the
 * model — every food looked up this turn that the reply names gets its citation
 * line and a citation chip; a named food that found nothing gets a line saying
 * its numbers were not checked. A reply that quotes nutrient numbers without any
 * food lookup this turn says so too.
 */
public final class FoodCitations {

    private static final String UNCHECKED =
            "Số liệu dinh dưỡng trong câu trả lời chưa được đối chiếu với dữ liệu thực phẩm của DrFamilyOi.";
    private static final Pattern PAREN = Pattern.compile("\\([^()]*\\)");
    private static final Pattern SENTENCE = Pattern.compile("[.!?\\n]");
    private static final Pattern DIGIT = Pattern.compile("\\d");
    private static final Pattern PER_100G = Pattern.compile("100\\s*g(?!\\p{L})");
    // ponytail: a quantity must sit right before the nutrient ("358 mg kali"), or the sentence says per 100 g or kcal;
    // "kali 358 mg", a number and nutrient split across sentences, and nutrients not listed (selen, folate) are missed.
    // Bare "kali"/"natri" is a drug salt (Losartan kali), so a nutrient word alone proves nothing.
    private static final List<String> NUTRIENTS = List.of("kali", "natri", "calci", "canxi", "vitamin k",
            "chất béo", "chất xơ", "lipid").stream().map(Verifier::key).toList();
    private static final Pattern QUANTITY_NUTRIENT = Pattern.compile("\\d[\\d.,]*\\s*(?:mg|µg|μg|ug|mcg|g|kcal)\\s+(?:"
            + String.join("|", NUTRIENTS) + ")(?!\\p{L})");
    // First words so common in a reply ("uống thuốc với nước") that they would cite "Nước cam" by accident.
    private static final Set<String> COMMON_FIRST = Set.of("nước", "thịt", "bánh", "rau", "quả");

    private FoodCitations() {
    }

    /** "Calci", "Vitamin K": names that are both a monograph and a nutrient a food answer talks about. */
    public static boolean isNutrient(String name) {
        return NUTRIENTS.contains(Verifier.key(name.trim()));
    }

    /** @param foods every item find_foods returned this turn */
    public static AiReply attach(AiReply reply, List<JsonNode> foods) {
        String shown = Verifier.key(reply.reply());
        Set<String> lines = new LinkedHashSet<>();
        Set<String> unchecked = new LinkedHashSet<>(); // by key, so "Chuối"/"chuối" give one line
        List<AiReply.Citation> citations = new ArrayList<>(reply.citations());
        List<String> trace = new ArrayList<>(reply.trace());
        Map<String, JsonNode> found = new LinkedHashMap<>();
        Map<String, JsonNode> all = new LinkedHashMap<>();
        for (JsonNode item : foods) {
            String query = item.path("query").asString("");
            JsonNode food = item.path("food");
            if (!"food".equals(item.path("match").asString(""))) {
                if (named(shown, query) && unchecked.add(Verifier.key(query))) lines.add(notChecked(query));
                continue;
            }
            String id = id(food);
            all.putIfAbsent(id, food);
            // "Chuối tiêu, chín" is named by "chuối tiêu", "chuối", its English name, or what the user typed.
            String vi = head(food.path("name_vi").asString(""));
            String first = vi.split("\\s+")[0];
            if (named(shown, vi) || named(shown, head(food.path("name_en").asString(""))) || named(shown, query)
                    || (Verifier.key(first).length() >= 4 && !COMMON_FIRST.contains(Verifier.key(first)) && named(shown, first))) found.putIfAbsent(id, food);
        }
        if (usesNutrientNumbers(reply.reply())) {
            // Numbers without a named food: over-citing a food looked up this turn is harmless, under-citing breaks 032.
            all.forEach(found::putIfAbsent);
            if (all.isEmpty()) lines.add(UNCHECKED);
        }
        for (JsonNode food : found.values()) {
            String citation = food.path("citation").asString("");
            String name = food.path("name_vi").asString("");
            if (citation.isBlank()) {
                if (unchecked.add(Verifier.key(name))) lines.add(notChecked(name));
                continue;
            }
            if (!reply.reply().contains(citation)) lines.add("Nguồn số liệu: " + citation);
            citations.add(new AiReply.Citation("food", food.path("code").asString(""), citation));
            trace.add("cite_food " + name);
        }
        if (lines.isEmpty() && citations.size() == reply.citations().size()) return reply;
        String text = lines.isEmpty() ? reply.reply() : reply.reply() + "\n\n" + String.join("\n", lines);
        return new AiReply(text, reply.risk(), citations, reply.unverified(), reply.actions(), trace, reply.schedule());
    }

    private static String notChecked(String what) {
        return "Số liệu về " + what + " chưa được đối chiếu với dữ liệu thực phẩm của DrFamilyOi.";
    }

    private static String id(JsonNode food) {
        String code = food.path("code").asString("").trim();
        return code.isEmpty() ? Verifier.key(food.path("name_vi").asString("")) : code;
    }

    /** Name without its parenthetical, cut at the first comma. */
    private static String head(String name) {
        return PAREN.matcher(name).replaceAll("").split(",")[0].trim();
    }

    private static boolean usesNutrientNumbers(String text) {
        for (String sentence : SENTENCE.split(text)) {
            String k = Verifier.key(sentence);
            if (QUANTITY_NUTRIENT.matcher(k).find()) return true;
            if (!DIGIT.matcher(k).find()) continue;
            if (Verifier.containsWord(k, "kcal")) return true;
            if (PER_100G.matcher(k).find()) {
                for (String n : NUTRIENTS) if (Verifier.containsWord(k, n)) return true;
            }
        }
        return false;
    }

    /** Keys keep diacritics: "bưởi" must not match "buổi", "sữa" not "sửa". */
    private static boolean named(String shownKey, String name) {
        String n = Verifier.key(name).trim();
        return n.length() >= 3 && Verifier.containsWord(shownKey, n);
    }
}
