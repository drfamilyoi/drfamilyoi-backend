package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.response.AiReply;
import com.dfoi.drfamilyoi.dto.response.MedicationCheck.Conflict;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Set;

import static com.dfoi.drfamilyoi.ai.VerifierConflictsTest.monograph;
import static com.dfoi.drfamilyoi.ai.VerifierTest.items;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Migration 044's curated pairs against find_drugs results (DFOI-60, DFOI-42). */
class CuratedInteractionsTest {

    static final CuratedPair VKA_AZOLE = new CuratedPair("vka-azole", List.of("Warfarin", "Acenocoumarol"),
            List.of("Fluconazol", "Miconazol"), null, "HIGH", "INR tăng, dễ chảy máu.", "Báo bác sĩ.",
            "Tờ HDSD Coumadin (warfarin), FDA", false);
    static final CuratedPair VKA_VITAMIN_K = new CuratedPair("vka-vitamin-k", List.of("Warfarin", "Acenocoumarol"),
            List.of(), "giau_vitamin_k", "CAUTION", "Rau giàu vitamin K làm giảm tác dụng.", "Ăn đều mỗi ngày.",
            "Tờ HDSD Coumadin (warfarin), FDA", true);
    static final CuratedPair LEVO_CALCI = new CuratedPair("levo-calci", List.of("Levothyroxin"),
            List.of("Calci carbonat", "Sắt (II) sulfat"), null, "CAUTION", "Giảm hấp thu.", "Cách 4 giờ.",
            "Tờ HDSD Synthroid, FDA", false);

    static final String WARFARIN = monograph("m-warf", "Warfarin", "Chống đông", "", "", "");
    static final String FLUCONAZOL = monograph("m-fluc", "Fluconazol", "Chống nấm", "", "", "");
    static final String SINTROM = """
            {"query": "Sintrom", "match": "product",
             "product": {"id": "d-sin", "ten_thuoc": "Sintrom 1mg", "hoat_chat_chinh": "Acenocoumarol"},
             "monographs": [{"id": "m-aceno", "active_ingredient_name": "Acenocoumarol"}]}
            """;

    @Test
    void aDrugPairComesWithItsSeverityTextAndSource() {
        List<Conflict> c = CuratedInteractions.drugPairs(items(WARFARIN, FLUCONAZOL), List.of(VKA_AZOLE));
        assertEquals(List.of(new Conflict("INTERACTION", "HIGH", List.of("Warfarin", "Fluconazol"), null, "",
                "⚠ Warfarin + Fluconazol: INR tăng, dễ chảy máu. Báo bác sĩ." + CuratedInteractions.UNREVIEWED,
                "Tờ HDSD Coumadin (warfarin), FDA")), c);
    }

    @Test
    void eitherOrderOfItemsFindsThePairOnce() {
        assertEquals(1, CuratedInteractions.drugPairs(items(FLUCONAZOL, WARFARIN), List.of(VKA_AZOLE)).size());
        assertEquals(List.of("Acenocoumarol", "Fluconazol"),
                CuratedInteractions.drugPairs(items(FLUCONAZOL, SINTROM), List.of(VKA_AZOLE)).get(0).drugs());
    }

    @Test
    void aRowWithTheSameNamesOnBothSidesWarnsOnce() {
        CuratedPair nsaids = new CuratedPair("nsaid-nsaid", List.of("Ibuprofen", "Naproxen"),
                List.of("Ibuprofen", "Naproxen"), null, "CAUTION", "e", "a", "s", false);
        String ibu = monograph("m-ibu", "Ibuprofen", "", "", "", "");
        String nap = monograph("m-nap", "Naproxen", "", "", "", "");
        assertEquals(1, CuratedInteractions.drugPairs(items(ibu, nap), List.of(nsaids)).size());
    }

    @Test
    void bothSidesInOneProductAreNoPair() {
        String combo = """
                {"query": "Combo", "match": "product", "product": {"id": "d-1", "ten_thuoc": "Combo"},
                 "monographs": [{"id": "m-w", "active_ingredient_name": "Warfarin"},
                                {"id": "m-f", "active_ingredient_name": "Fluconazol"}]}
                """;
        assertTrue(CuratedInteractions.drugPairs(items(combo), List.of(VKA_AZOLE)).isEmpty());
    }

    @Test
    void aProductWithoutMonographMatchesByItsIngredientsUnderItsOwnName() {
        String calci = """
                {"query": "Calci D", "match": "product",
                 "product": {"id": "d-c", "ten_thuoc": "Calci D Sandoz", "hoat_chat_chinh": "Calci carbonat 1250mg; Cholecalciferol"},
                 "monographs": [{"id": "m-c", "active_ingredient_name": "Calci"}]}
                """;
        String iron = """
                {"query": "Sắt", "match": "product",
                 "product": {"id": "d-s", "ten_thuoc": "Ferrovit", "hoat_chat_chinh": "Sắt (dạng sắt (II) sulfat) 60mg; acid folic"},
                 "monographs": []}
                """;
        String levo = monograph("m-levo", "Levothyroxin", "", "", "", "");
        List<Conflict> c = CuratedInteractions.drugPairs(items(levo, calci, iron), List.of(LEVO_CALCI));
        assertEquals(List.of(List.of("Levothyroxin", "Calci D Sandoz"), List.of("Levothyroxin", "Ferrovit")),
                c.stream().map(Conflict::drugs).toList());
    }

    @Test
    void termsMatchWholeWordsAfterTheSpellingKey() {
        assertTrue(CuratedInteractions.hits("Alopurinol", List.of("Allopurinol")));        // doubled letters
        assertTrue(CuratedInteractions.hits("Fluconazole 150mg", List.of("Fluconazol")));  // English trailing e
        assertTrue(CuratedInteractions.hits("Lithi carbonat", List.of("Lithi")));
        assertFalse(CuratedInteractions.hits("Calcitriol", List.of("Calci carbonat")));
        assertFalse(CuratedInteractions.hits("Calci pantothenat", List.of("Calci carbonat")));
        assertFalse(CuratedInteractions.hits("Kali clavulanat", List.of("Kali clorid")));
        assertFalse(CuratedInteractions.hits("Sắt dextran", List.of("Sắt")));                // under 5 letters: never
        assertNull(CuratedInteractions.match(VerifierTest.items(FLUCONAZOL).get(0), List.of("Warfarin")));
    }

    @Test
    void foodNotesForEveryFoodPairOrOnlyTheAskedTags() {
        List<JsonNode> meds = items(WARFARIN);
        List<CuratedPair> pairs = List.of(VKA_AZOLE, VKA_VITAMIN_K);
        List<Conflict> all = CuratedInteractions.foodNotes(meds, null, pairs);
        assertEquals(List.of(new Conflict("FOOD", "CAUTION", List.of("Warfarin"), "giau_vitamin_k", "",
                "⚠ Đang dùng Warfarin: Rau giàu vitamin K làm giảm tác dụng. Ăn đều mỗi ngày.",
                "Tờ HDSD Coumadin (warfarin), FDA")), all);   // reviewed: no "chưa được duyệt"
        assertEquals(all, CuratedInteractions.foodNotes(meds, Set.of("giau_vitamin_k", "giau_kali"), pairs));
        assertTrue(CuratedInteractions.foodNotes(meds, Set.of("buoi"), pairs).isEmpty());
    }

    @Test
    void foodTagsComeFromMatchedFoodsOnly() {
        List<JsonNode> foods = items("""
                {"query": "rau muống", "match": "food", "food": {"name_vi": "Rau muống, tươi", "tags": ["giau_kali", "giau_vitamin_k"]}}
                """, """
                {"query": "xyz", "match": "none", "food": null}
                """);
        assertEquals(Set.of("giau_kali", "giau_vitamin_k"), CuratedInteractions.foodTags(foods));
    }

    @Test
    void foodNotesGoUnderTheAnswerAndRaiseTheRisk() {
        AiReply reply = new AiReply("Rau muống rất bổ.", "NONE", List.of(), List.of(), List.of(), List.of("answer risk=NONE"));
        List<Conflict> notes = CuratedInteractions.foodNotes(items(WARFARIN), Set.of("giau_vitamin_k"), List.of(VKA_VITAMIN_K));
        AiReply out = CuratedInteractions.attachFoodNotes(reply, notes);
        assertEquals("Rau muống rất bổ.\n\n" + notes.get(0).message(), out.reply());
        assertEquals("CAUTION", out.risk());
        assertEquals(List.of(Verifier.ASK_PHARMACIST), out.actions());
        assertEquals("check_food Warfarin ↔ giau_vitamin_k → CAUTION", out.trace().get(1));
        assertEquals(reply, CuratedInteractions.attachFoodNotes(reply, List.of()));
    }

    @Test
    void parseReadsRowsAsPostgrestReturnsThem() {
        JsonNode rows = JsonMapper.builder().build().readTree("""
                [{"id": "x", "drugs_a": ["Warfarin"], "drugs_b": [], "food_tag": "co_con", "severity": "HIGH",
                  "effect": "e", "advice": "a", "source": "s", "reviewed_at": "2026-10-07T00:00:00+00:00"},
                 {"id": "y", "drugs_a": ["A"], "drugs_b": ["B"], "food_tag": null, "severity": "weird",
                  "effect": "e", "advice": "a", "source": "s", "reviewed_at": null}]
                """);
        assertEquals(List.of(
                new CuratedPair("x", List.of("Warfarin"), List.of(), "co_con", "HIGH", "e", "a", "s", true),
                new CuratedPair("y", List.of("A"), List.of("B"), null, "CAUTION", "e", "a", "s", false)),
                CuratedPair.parse(rows));
    }
}
