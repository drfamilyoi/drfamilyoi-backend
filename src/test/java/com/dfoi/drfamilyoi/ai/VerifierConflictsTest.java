package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.response.MedicationCheck.Conflict;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.dfoi.drfamilyoi.ai.VerifierTest.AMOXICILIN;
import static com.dfoi.drfamilyoi.ai.VerifierTest.WARFARIN;
import static com.dfoi.drfamilyoi.ai.VerifierTest.items;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The conflict net on its own: what DFOI-42 and DFOI-60 show before a drug is saved. */
class VerifierConflictsTest {

    static String monograph(String id, String name, String cls, String contra, String side, String interactions) {
        return """
                {"query": "%s", "match": "ingredient", "product": null, "monographs": [
                  {"id": "%s", "active_ingredient_name": "%s", "pharmacological_class": "%s",
                   "contraindications": "%s", "side_effects": "%s", "interactions": "%s"}]}
                """.formatted(name, id, name, cls, contra, side, interactions);
    }

    @Test
    void eachConflictCarriesWhatMatched() {
        List<Conflict> c = Verifier.conflicts(items(AMOXICILIN, WARFARIN), List.of("Penicillin"), List.of());
        assertEquals(List.of(
                new Conflict("ALLERGY", "HIGH", List.of("Amoxicilin"), "Penicillin",
                        "Kháng sinh nhóm beta-lactam, aminopenicilin",
                        "⚠ Hồ sơ của bạn ghi dị ứng Penicillin; chuyên luận Amoxicilin có nhắc tới Penicillin."
                                + " Hãy hỏi dược sĩ trước khi dùng."),
                new Conflict("INTERACTION", "CAUTION", List.of("Amoxicilin", "Warfarin"), null,
                        "Dùng cùng warfarin có thể làm tăng INR.",
                        "⚠ Chuyên luận Amoxicilin và Warfarin có nhắc tương tác với nhau."
                                + " Hãy hỏi dược sĩ trước khi dùng chung.")), c);
    }

    @Test
    void anAllergyFoundInContraindicationsQuotesThatSentence() {
        String ibuprofen = monograph("m-ibu", "Ibuprofen", "Thuốc chống viêm không steroid",
                "Loét dạ dày tiến triển. Quá mẫn với aspirin hoặc thuốc chống viêm khác.", "", "");
        List<Conflict> c = Verifier.conflicts(items(ibuprofen), List.of("Aspirin"), List.of());
        assertEquals(1, c.size());
        assertEquals("Quá mẫn với aspirin hoặc thuốc chống viêm khác.", c.get(0).evidence());
    }

    @Test
    void aConditionCountsOnlyInContraindications() {
        String paracetamol = monograph("m-para", "Paracetamol", "Giảm đau, hạ sốt",
                "Người bệnh nhiều lần thiếu máu. Suy gan nặng.", "Hiếm gặp: suy thận khi dùng kéo dài.", "");
        List<Conflict> c = Verifier.conflicts(items(paracetamol), List.of(), List.of("Suy gan", "Suy thận"));
        assertEquals(List.of(new Conflict("CONDITION", "CAUTION", List.of("Paracetamol"), "Suy gan",
                "Suy gan nặng.",
                "⚠ Hồ sơ của bạn ghi Suy gan; phần chống chỉ định của chuyên luận Paracetamol có nhắc tới bệnh này."
                        + " Hãy hỏi dược sĩ trước khi dùng.")), c);
    }

    @Test
    void everydayConditionNamesReachMonographSpelling() {
        String pred = monograph("m-pred", "Prednisolon", "Corticosteroid",
                "Nhiễm nấm toàn thân. Bệnh gút. Thận trọng ở người bệnh đái tháo đường.", "", "");
        List<Conflict> c = Verifier.conflicts(items(pred), List.of(), List.of("Tiểu đường"));
        assertEquals(1, c.size());
        assertEquals("Thận trọng ở người bệnh đái tháo đường.", c.get(0).evidence());
        assertEquals(List.of(), Verifier.conflicts(items(pred), List.of(), List.of("Gút")));   // one word: not checked
    }

    @Test
    void everyPairIsCheckedNotOnlyPairsWithTheNewDrug() {
        String para = monograph("m-para", "Paracetamol", "Giảm đau", "Suy gan nặng.", "", "");
        String clopi = monograph("m-clo", "Clopidogrel", "Chống kết tập tiểu cầu", "Chảy máu.", "",
                "Omeprazol làm giảm tác dụng của clopidogrel.");
        String omep = monograph("m-ome", "Omeprazol", "Ức chế bơm proton", "", "", "");
        List<Conflict> c = Verifier.conflicts(items(para, clopi, omep), List.of(), List.of());
        assertEquals(1, c.size());
        assertEquals(List.of("Clopidogrel", "Omeprazol"), c.get(0).drugs());
        assertEquals("Omeprazol làm giảm tác dụng của clopidogrel.", c.get(0).evidence());
    }

    @Test
    void conditionsComeFromChronicConditionsOrTheOldChronicKey() {
        HealthProfile now = new HealthProfile(null, null, null, null, Map.of(
                "chronic_conditions", List.of("Suy gan", Map.of("name", "Hen suyễn")), "chronic", List.of("cũ")));
        assertEquals(List.of("Suy gan", "Hen suyễn"), Verifier.conditions(now));
        HealthProfile old = new HealthProfile(null, null, null, null, Map.of("chronic", List.of("Tăng huyết áp")));
        assertEquals(List.of("Tăng huyết áp"), Verifier.conditions(old));
        assertEquals(List.of(), Verifier.conditions(null));
    }

    @Test
    void evidenceIsCutAt300Characters() {
        String s = Verifier.sentence("Dùng cùng warfarin " + "a".repeat(400) + ".", Verifier.key("warfarin"));
        assertEquals(300, s.length());
        assertEquals("…", s.substring(299));
    }

    @Test
    void qualifiedConditionsStillMatch() {
        String dm = monograph("m-dm", "Prednisolon", "Corticosteroid", "Thận trọng ở người bệnh đái tháo đường.", "", "");
        List<Conflict> c = Verifier.conflicts(items(dm), List.of(), List.of("Đái tháo đường type 2"));
        assertEquals(1, c.size());
        assertEquals("CONDITION", c.get(0).type());
        assertEquals("Đái tháo đường type 2", c.get(0).about());
        String renal = monograph("m-r", "Ibuprofen", "NSAID", "Suy thận nặng.", "", "");
        assertEquals(1, Verifier.conflicts(items(renal), List.of(), List.of("Suy thận mạn")).size());
        String careful = monograph("m-c", "Ibuprofen", "NSAID", "Thận trọng khi dùng cho người cao tuổi.", "", "");
        assertEquals(List.of(), Verifier.conflicts(items(careful), List.of(), List.of("Thận")));
    }

    @Test
    void evidenceFarFromTheStartStillContainsTheTerm() {
        String s = Verifier.sentence("ab ".repeat(140) + "warfarin " + "cd ".repeat(40) + ".", Verifier.key("warfarin"));
        assertTrue(s.contains("warfarin"));
        assertTrue(s.startsWith("…"));
        assertTrue(s.length() <= 301);
    }

    @Test
    void conflictsComeAllergyThenConditionThenInteraction() {
        String a = monograph("m-a", "Clopidogrel", "Chống kết tập tiểu cầu", "Suy gan nặng.", "",
                "Omeprazol làm giảm tác dụng của clopidogrel.");
        String b = monograph("m-b", "Omeprazol", "Ức chế bơm proton", "", "", "");
        List<Conflict> c = Verifier.conflicts(items(a, b), List.of("Omeprazol"), List.of("Suy gan nặng"));
        assertEquals(List.of("ALLERGY", "CONDITION", "INTERACTION"), c.stream().map(Conflict::type).toList());
        assertEquals("check_condition Suy gan nặng ↔ Clopidogrel → CAUTION", Verifier.step(c.get(1)));
    }

    @Test
    void conditionTermsTable() {
        Map<String, List<String>> expected = new java.util.LinkedHashMap<>();
        expected.put("Suy thận mạn", List.of("suy thận mạn", "suy thận"));
        expected.put("Đái tháo đường type 2", List.of("đái tháo đường type 2", "đái tháo đường"));
        expected.put("Tăng huyết áp độ 2", List.of("tăng huyết áp độ 2", "tăng huyết áp"));
        expected.put("Rối loạn lipid máu", List.of("rối loạn lipid máu"));
        expected.put("Bệnh gan", List.of("bệnh gan"));
        expected.put("Bệnh Parkinson", List.of("bệnh parkinson", "parkinson"));
        expected.put("Glôcôm", List.of("glôcôm"));
        expected.put("Thận", List.of());
        expected.put("Gút", List.of());
        expected.put("Tiểu đường", List.of("tiểu đường", "đái tháo đường"));
        expected.forEach((in, out) -> assertEquals(out, Verifier.conditionTerms(in), in));
    }

    @Test
    void conditionsMatchWholeNamesNotNeighbours() {
        assertEquals(1, Verifier.conflicts(items(monograph("m1", "X", "c", "Bệnh gan nặng.", "", "")),
                List.of(), List.of("Bệnh gan")).size());
        assertEquals(1, Verifier.conflicts(items(monograph("m2", "X", "c", "Glôcôm góc đóng.", "", "")),
                List.of(), List.of("Glôcôm")).size());
        assertEquals(List.of(), Verifier.conflicts(items(monograph("m3", "X", "c", "Rối loạn đông máu.", "", "")),
                List.of(), List.of("Rối loạn lipid máu")));
        assertEquals(List.of(), Verifier.conflicts(items(monograph("m4", "X", "c", "Đái tháo nhạt.", "", "")),
                List.of(), List.of("Đái tháo đường")));
    }

    @Test
    void aCuratedPairReplacesTheMonographLineForTheSamePair() {
        CuratedPair pair = new CuratedPair("vka-antibiotic", List.of("Warfarin"), List.of("Amoxicilin"), null,
                "CAUTION", "INR có thể tăng.", "Báo bác sĩ.", "Coumadin, FDA", false);
        List<Conflict> c = Verifier.conflicts(items(AMOXICILIN, WARFARIN), List.of(), List.of(), List.of(pair));
        assertEquals(1, c.size());
        assertEquals(List.of("Warfarin", "Amoxicilin"), c.get(0).drugs());
        assertEquals("Coumadin, FDA", c.get(0).source());
        // Without it, Amoxicilin's monograph sentence is the line.
        Conflict fromMonograph = Verifier.conflicts(items(AMOXICILIN, WARFARIN), List.of(), List.of()).get(0);
        assertEquals("Dùng cùng warfarin có thể làm tăng INR.", fromMonograph.evidence());
        assertNull(fromMonograph.source());
    }

    @Test
    void sentenceSplitsOnATabAfterAFullStop() {
        assertEquals("Câu hai warfarin.", Verifier.sentence("Câu một.\tCâu hai warfarin.", Verifier.key("warfarin")));
    }

    @Test
    void uncheckedListsWhatConflictsSkips() {
        assertEquals(List.of("Sữa", "Gan", "Gút"), Verifier.unchecked(List.of("Penicillin", "Sữa"),
                List.of("Suy thận mạn", "Gan", "Gút", "Bệnh gan")));
        assertEquals(List.of(), Verifier.unchecked(List.of(), List.of()));
    }

    @Test
    void ingredientsOfOneProductDoNotInteractWithEachOther() {
        String combo = """
                {"query": "Combo", "match": "product", "product": {"id": "d-1", "ten_thuoc": "Combo 625"},
                 "monographs": [
                  {"id": "m-a", "active_ingredient_name": "Alphacillin", "interactions": "Betaclavan làm tăng tác dụng."},
                  {"id": "m-b", "active_ingredient_name": "Betaclavan", "interactions": "Alphacillin."}]}
                """;
        assertTrue(Verifier.conflicts(items(combo), List.of(), List.of()).isEmpty());
    }

    @Test
    void theSameTwoIngredientsFromSeparateItemsDoInteract() {
        String a = """
                {"query": "Alphacillin", "match": "ingredient", "product": null, "monographs": [
                  {"id": "m-a", "active_ingredient_name": "Alphacillin", "interactions": "Betaclavan làm tăng tác dụng."}]}
                """;
        String b = """
                {"query": "Betaclavan", "match": "ingredient", "product": null, "monographs": [
                  {"id": "m-b", "active_ingredient_name": "Betaclavan", "interactions": ""}]}
                """;
        List<Conflict> c = Verifier.conflicts(items(a, b), List.of(), List.of());
        assertEquals(1, c.size());
        assertEquals("INTERACTION", c.get(0).type());
    }
}
