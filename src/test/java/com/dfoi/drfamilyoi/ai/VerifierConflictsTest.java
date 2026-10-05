package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.response.MedicationCheck.Conflict;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.dfoi.drfamilyoi.ai.VerifierTest.AMOXICILIN;
import static com.dfoi.drfamilyoi.ai.VerifierTest.WARFARIN;
import static com.dfoi.drfamilyoi.ai.VerifierTest.items;
import static org.junit.jupiter.api.Assertions.assertEquals;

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
                "Nhiễm nấm toàn thân. Thận trọng ở người bệnh đái tháo đường.", "", "");
        List<Conflict> c = Verifier.conflicts(items(pred), List.of(), List.of("Tiểu đường"));
        assertEquals(1, c.size());
        assertEquals("Thận trọng ở người bệnh đái tháo đường.", c.get(0).evidence());
        assertEquals(List.of(), Verifier.conflicts(items(pred), List.of(), List.of("Gút")));   // under 4 letters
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
}
