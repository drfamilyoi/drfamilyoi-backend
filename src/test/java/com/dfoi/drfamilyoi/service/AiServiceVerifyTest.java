package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.ai.AgentLoop;
import com.dfoi.drfamilyoi.ai.CuratedPair;
import com.dfoi.drfamilyoi.dto.response.AiReply;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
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
        return new AgentLoop.Result(REPLY, "CAUTION", List.of(WARFARIN), List.of(), List.of(), null, foods, List.of());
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

    static final JsonNode SPINACH = JSON.readTree("""
            {"query": "rau muống", "match": "food", "food": {"code": "1", "name_vi": "Rau muống, tươi",
              "tags": ["giau_kali", "giau_vitamin_k"], "citation": "Viện Dinh dưỡng"}}
            """);
    static final CuratedPair VKA_VITAMIN_K = new CuratedPair("vka-vitamin-k", List.of("Warfarin"), List.of(),
            "giau_vitamin_k", "CAUTION", "Rau giàu vitamin K làm giảm tác dụng.", "Ăn đều mỗi ngày.", "Coumadin, FDA", false);

    @Test
    void aTaggedFoodAgainstAnActivePlanGetsItsLineFromCode() {
        List<List<String>> looked = new ArrayList<>();
        AiReply reply = new AiReply("Rau muống tốt cho sức khoẻ.", "NONE", List.of(), List.of(), List.of(), List.of());
        AiReply r = AiService.foodNotes(reply, List.of(SPINACH), Set.of(), List.of("Warfarin"), List.of(),
                List.of(VKA_VITAMIN_K), names -> {
                    looked.add(names);
                    return JSON.createArrayNode().add(WARFARIN);
                });
        assertEquals(List.of(List.of("Warfarin")), looked);
        assertTrue(r.reply().contains("⚠ Đang dùng Warfarin: Rau giàu vitamin K"), r.reply());
        assertEquals("CAUTION", r.risk());
    }

    @Test
    void noTaggedFoodOrNoPlanCostsNoLookup() {
        AiReply reply = new AiReply("Ổn.", "NONE", List.of(), List.of(), List.of(), List.of());
        Function<List<String>, JsonNode> never = names -> {
            throw new AssertionError("find_drugs called for " + names);
        };
        assertEquals(reply, AiService.foodNotes(reply, List.of(BROCCOLI), Set.of(), List.of("Warfarin"), List.of(), List.of(VKA_VITAMIN_K), never));
        assertEquals(reply, AiService.foodNotes(reply, List.of(SPINACH), Set.of(), List.of(), List.of(), List.of(VKA_VITAMIN_K), never));
        assertEquals(reply, AiService.foodNotes(reply, List.of(SPINACH), Set.of(), List.of("Warfarin"), List.of(), List.of(), never));
    }

    @Test
    void lifestyleTagOnALookedUpDrugWithoutAPlan() {
        JsonNode doxy = JSON.readTree("""
                {"monographs": [{"active_ingredient_name": "Doxycyclin"}]}
                """);
        List<CuratedPair> pairs = List.of(new CuratedPair("1", List.of("Doxycyclin"), List.of(), "nang", "CAUTION",
                "Tăng nhạy cảm ánh nắng.", "Che chắn.", "DQG", false));
        AiReply in = new AiReply("ok", "NONE", List.of(), List.of(), List.of(), List.of());
        AiReply out = AiService.foodNotes(in, List.of(), Set.of("nang"), List.of(), List.of(doxy), pairs,
                names -> { throw new AssertionError("no lookup needed"); });
        assertTrue(out.reply().contains("Doxycyclin"));
        assertTrue(out.reply().contains("ánh nắng"));
    }

    @Test
    void nothingWhenNoTagMatches() {
        AiReply in = new AiReply("ok", "NONE", List.of(), List.of(), List.of(), List.of());
        assertSame(in, AiService.foodNotes(in, List.of(), Set.of(), List.of("Warfarin"), List.of(), List.of(), n -> null));
    }

    @Test
    void withoutAFoodLookupTheSameNamesAreStillChecked() {
        AiReply r = AiService.verify(result(List.of()), List.of(), KNOWN, names -> JSON.createArrayNode());
        assertTrue(r.unverified().contains("Vitamin K"), r.unverified().toString());
    }
}
