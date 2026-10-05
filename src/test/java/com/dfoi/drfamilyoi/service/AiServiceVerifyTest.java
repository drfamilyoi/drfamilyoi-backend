package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.ai.AgentLoop;
import com.dfoi.drfamilyoi.dto.response.AiReply;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live data has monographs literally named "Calci" and "Vitamin K" (checked 2026-10-05), so a
 * food answer that talks about nutrients used to flag them as unverified drugs.
 */
class AiServiceVerifyTest {

    static final ObjectMapper JSON = JsonMapper.builder().build();
    static final List<String> KNOWN = List.of("Warfarin", "Vitamin K", "Calci");
    static final JsonNode WARFARIN = JSON.readTree("""
            {"query": "Warfarin", "match": "ingredient", "product": null, "monographs": [
              {"id": "m-warf", "active_ingredient_name": "Warfarin", "interactions": ""}]}
            """);
    static final JsonNode BROCCOLI = JSON.readTree("""
            {"query": "bông cải xanh", "match": "food", "food": {"code": "US1", "name_vi": "Bông cải xanh",
              "citation": "USDA FoodData Central, SR Legacy 2018-04 (CC0)"}}
            """);
    static final String REPLY = "Bông cải xanh giàu vitamin K và calci; khi dùng Warfarin nên ăn đều đặn.";

    static AgentLoop.Result result(List<JsonNode> foods) {
        return new AgentLoop.Result(REPLY, "CAUTION", List.of(WARFARIN), List.of(), List.of(), null, foods);
    }

    @Test
    void nutrientNamesInAFoodAnswerAreNotUnverifiedDrugs() {
        List<List<String>> rechecked = new ArrayList<>();
        AiReply r = AiService.verify(result(List.of(BROCCOLI)), List.of(), KNOWN, names -> {
            rechecked.add(names);
            return JSON.createArrayNode();
        });
        assertEquals(List.of(), r.unverified());
        assertEquals(List.of(), rechecked);
    }

    @Test
    void withoutAFoodLookupTheSameNamesAreStillChecked() {
        AiReply r = AiService.verify(result(List.of()), List.of(), KNOWN, names -> JSON.createArrayNode());
        assertTrue(r.unverified().contains("Vitamin K"), r.unverified().toString());
    }
}
