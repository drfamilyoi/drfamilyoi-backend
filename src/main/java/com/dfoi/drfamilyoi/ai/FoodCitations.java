package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.response.AiReply;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Migration 032's one rule for food numbers: whoever uses a food's numbers quotes
 * that food's {@code citation} word for word. Code does the quoting, not the
 * model — every food looked up this turn that the reply names gets its citation
 * line and a citation chip; a named food that found nothing gets a line saying
 * its numbers were not checked.
 */
public final class FoodCitations {

    private FoodCitations() {
    }

    /** @param foods every item find_foods returned this turn */
    public static AiReply attach(AiReply reply, List<JsonNode> foods) {
        if (foods.isEmpty()) return reply;
        String shown = Verifier.fold(reply.reply());
        List<String> lines = new ArrayList<>();
        List<AiReply.Citation> citations = new ArrayList<>(reply.citations());
        List<String> trace = new ArrayList<>(reply.trace());
        Map<String, JsonNode> found = new LinkedHashMap<>();
        for (JsonNode item : foods) {
            String query = item.path("query").asString("");
            if (!"food".equals(item.path("match").asString(""))) {
                if (named(shown, query)) {
                    lines.add("Số liệu về " + query + " chưa được đối chiếu với dữ liệu thực phẩm của DrFamilyOi.");
                }
                continue;
            }
            JsonNode food = item.path("food");
            // "Chuối tiêu, chín" is named when the reply says "chuối tiêu" — or says what the user typed.
            String head = food.path("name_vi").asString("").split(",")[0].trim();
            if (named(shown, head) || named(shown, query)) found.putIfAbsent(food.path("code").asString(""), food);
        }
        for (JsonNode food : found.values()) {
            String citation = food.path("citation").asString("");
            if (citation.isBlank()) continue;
            if (!reply.reply().contains(citation)) lines.add("Nguồn số liệu: " + citation);
            citations.add(new AiReply.Citation("food", food.path("code").asString(""), citation));
            trace.add("cite_food " + food.path("name_vi").asString(""));
        }
        if (lines.isEmpty() && citations.size() == reply.citations().size()) return reply;
        String text = lines.isEmpty() ? reply.reply() : reply.reply() + "\n\n" + String.join("\n", lines);
        return new AiReply(text, reply.risk(), citations, reply.unverified(), reply.actions(), trace, reply.schedule());
    }

    private static boolean named(String shownFolded, String name) {
        String n = Verifier.fold(name).trim();
        return n.length() >= 3 && Verifier.containsWord(shownFolded, n);
    }
}
