package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.response.AiReply;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Migration 032's rule: whoever uses a food's numbers quotes its citation verbatim — code does the quoting. */
class FoodCitationsTest {

    static final ObjectMapper JSON = JsonMapper.builder().build();
    static final String BANANA_CITATION = "Viện Dinh dưỡng Quốc gia — Chuối tiêu (mã 6001)";
    static final JsonNode BANANA = JSON.readTree("""
            {"query": "chuối", "match": "food", "food": {"code": "6001", "name_vi": "Chuối tiêu, chín",
              "potassium_mg": 358, "citation": "%s"}}
            """.formatted(BANANA_CITATION));
    static final JsonNode DURIAN = JSON.readTree("""
            {"query": "sầu riêng", "match": "none", "food": null}
            """);

    static AiReply reply(String text) {
        return new AiReply(text, "NONE", List.of(), List.of(), List.of(), List.of("answer risk=NONE"));
    }

    @Test
    void aNamedFoodGetsItsCitationLineAndChip() {
        AiReply r = FoodCitations.attach(reply("Chuối tiêu có khoảng 358 mg kali trong 100 g."), List.of(BANANA));
        assertEquals("Chuối tiêu có khoảng 358 mg kali trong 100 g.\n\nNguồn số liệu: " + BANANA_CITATION, r.reply());
        assertEquals(List.of(new AiReply.Citation("food", "6001", BANANA_CITATION)), r.citations());
        assertEquals(List.of("answer risk=NONE", "cite_food Chuối tiêu, chín"), r.trace());
    }

    @Test
    void aCitationTheModelAlreadyQuotedIsNotRepeated() {
        String text = "Chuối có 358 mg kali/100 g (" + BANANA_CITATION + ").";
        AiReply r = FoodCitations.attach(reply(text), List.of(BANANA));
        assertEquals(text, r.reply());
        assertEquals(1, r.citations().size());
    }

    @Test
    void aFoodTheReplyNeverNamesIsNotCited() {
        AiReply before = reply("Bạn nên hỏi dược sĩ về chế độ ăn.");
        assertSame(before, FoodCitations.attach(before, List.of(BANANA)));
    }

    @Test
    void aNamedFoodThatFoundNothingSaysItsNumbersWereNotChecked() {
        AiReply r = FoodCitations.attach(reply("Sầu riêng nhiều kali."), List.of(DURIAN));
        assertEquals("Sầu riêng nhiều kali.\n\nSố liệu về sầu riêng chưa được đối chiếu với dữ liệu thực phẩm của DrFamilyOi.",
                r.reply());
        assertEquals(List.of(), r.citations());
    }
}
