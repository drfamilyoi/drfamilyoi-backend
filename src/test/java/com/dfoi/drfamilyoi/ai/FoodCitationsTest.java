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

    static JsonNode food(String query, String code, String nameVi, String nameEn, String citation) {
        return JSON.readTree("""
                {"query": "%s", "match": "food", "food": {"code": "%s", "name_vi": "%s", "name_en": "%s", "citation": "%s"}}
                """.formatted(query, code, nameVi, nameEn, citation));
    }

    @Test
    void diacriticsDecideTheMatch() {
        AiReply before = reply("Bạn nên uống thuốc vào buổi sáng.");
        assertSame(before, FoodCitations.attach(before, List.of(food("bưởi", "1", "Bưởi", "Pomelo", "C1"))));
    }

    @Test
    void aParentheticalIsNotPartOfTheName() {
        AiReply r = FoodCitations.attach(reply("Bia nên tránh khi dùng thuốc."),
                List.of(food("rượu", "2", "Bia (cồn: 4,5 g)", "Beer", "C2")));
        assertEquals(List.of(new AiReply.Citation("food", "2", "C2")), r.citations());
    }

    @Test
    void theEnglishNameCounts() {
        AiReply r = FoodCitations.attach(reply("Coffee làm giảm hấp thu."),
                List.of(food("cà phê", "3", "Cà phê pha", "Coffee, brewed", "C3")));
        assertEquals(1, r.citations().size());
    }

    @Test
    void numbersWithAnUnnamedFoodCiteTheFoundFood() {
        AiReply r = FoodCitations.attach(reply("Loại quả này có 358 mg kali."), List.of(BANANA));
        assertEquals(1, r.citations().size());
        assertEquals("Loại quả này có 358 mg kali.\n\nNguồn số liệu: " + BANANA_CITATION, r.reply());
    }

    @Test
    void numbersWithNoLookupSaySo() {
        AiReply r = FoodCitations.attach(reply("Chuối có khoảng 358 mg kali."), List.of());
        assertEquals("Chuối có khoảng 358 mg kali.\n\nSố liệu dinh dưỡng trong câu trả lời chưa được đối chiếu với dữ liệu thực phẩm của DrFamilyOi.",
                r.reply());
    }

    @Test
    void aDrugDoseIsNotFoodNumbers() {
        AiReply before = reply("Uống 1 viên Paracetamol 500 mg sau ăn");
        assertSame(before, FoodCitations.attach(before, List.of()));
    }

    @Test
    void repeatedNotFoundQueriesGiveOneLine() {
        AiReply r = FoodCitations.attach(reply("Sầu riêng nhiều kali."), List.of(DURIAN, DURIAN));
        assertEquals(1, r.reply().split("Số liệu về").length - 1);
    }

    @Test
    void aBlankCitationIsNotChecked() {
        AiReply r = FoodCitations.attach(reply("Chuối tiêu nhiều kali."),
                List.of(food("chuối", "6001", "Chuối tiêu, chín", "Banana", "")));
        assertEquals(List.of(), r.citations());
        assertEquals("Chuối tiêu nhiều kali.\n\nSố liệu về Chuối tiêu, chín chưa được đối chiếu với dữ liệu thực phẩm của DrFamilyOi.",
                r.reply());
    }

    @Test
    void aDrugSaltIsNotANutrientNumber() {
        for (String text : List.of("Bạn đang dùng Losartan kali 50 mg mỗi sáng.", "Diclofenac natri 50 mg uống sau ăn.",
                "Calci carbonat 500 mg sau ăn.")) {
            AiReply before = reply(text);
            assertSame(before, FoodCitations.attach(before, List.of()));
        }
    }

    @Test
    void aQuantityTiedToTheNutrientIsCaught() {
        for (String text : List.of("Chuối có khoảng 358 mg kali.", "Chuối tiêu giàu kali (358 mg trong 100 g).")) {
            assertEquals(text + "\n\nSố liệu dinh dưỡng trong câu trả lời chưa được đối chiếu với dữ liệu thực phẩm của DrFamilyOi.",
                    FoodCitations.attach(reply(text), List.of()).reply());
        }
    }

    @Test
    void microgramSpellingsAreAllCaught() {
        for (String unit : List.of("µg", "μg", "ug")) {   // U+00B5, Greek U+03BC, ascii
            String text = "Rau cải có 250 " + unit + " vitamin K.";
            assertEquals(text + "\n\nSố liệu dinh dưỡng trong câu trả lời chưa được đối chiếu với dữ liệu thực phẩm của DrFamilyOi.",
                    FoodCitations.attach(reply(text), List.of()).reply());
        }
    }

    @Test
    void aCommonFirstWordDoesNotNameTheFood() {
        AiReply before = reply("Uống thuốc với nước lọc.");
        assertSame(before, FoodCitations.attach(before, List.of(food("cam", "4", "Nước cam", "Orange juice", "C4"))));
    }
}
