package com.dfoi.drfamilyoi.ai;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The deterministic half of the harness: what the model cannot talk its way past. */
class VerifierTest {

    static final ObjectMapper JSON = JsonMapper.builder().build();

    static final String AMOXICILIN = """
            {"query": "Amoxicillin", "match": "ingredient", "product": null, "monographs": [
              {"id": "m-amox", "active_ingredient_name": "Amoxicilin",
               "pharmacological_class": "Kháng sinh nhóm beta-lactam, aminopenicilin",
               "indications": "Nhiễm khuẩn đường hô hấp.",
               "contraindications": "Người có tiền sử dị ứng với bất kỳ loại penicilin nào.",
               "side_effects": "Ngoại ban, buồn nôn.",
               "interactions": "Dùng cùng warfarin có thể làm tăng INR. Allopurinol làm tăng nguy cơ phát ban."}]}
            """;
    static final String WARFARIN = """
            {"query": "Warfarin", "match": "ingredient", "product": null, "monographs": [
              {"id": "m-warf", "active_ingredient_name": "Warfarin",
               "pharmacological_class": "Thuốc chống đông kháng vitamin K",
               "indications": "Dự phòng huyết khối.", "contraindications": "Chảy máu đang tiến triển.",
               "side_effects": "Chảy máu.", "interactions": "Nhiều kháng sinh làm tăng tác dụng chống đông."}]}
            """;
    static final String UNKNOWN = """
            {"query": "Xyzamol", "match": "none", "product": null, "monographs": []}
            """;
    static final String WITHDRAWN = """
            {"query": "Oldbrand", "match": "product",
             "product": {"id": "d-old", "ten_thuoc": "Oldbrand 500mg", "hoat_chat_chinh": "Paracetamol 500mg",
                         "ham_luong": "500mg", "dang_bao_che": "Viên nén", "so_dang_ky": "VD-1234-10",
                         "is_da_rut_so_dang_ky": true, "is_het_han": false},
             "monographs": []}
            """;

    static List<JsonNode> items(String... json) {
        return Arrays.stream(json).map(JSON::readTree).toList();
    }

    static AiReply verify(String text, String risk, List<JsonNode> lookups, List<String> allergies, List<String> known) {
        return Verifier.verify(text, risk, lookups, allergies, known, List.of());
    }

    @Test
    void keyFoldsVietnameseInnSpelling() {
        assertEquals(Verifier.key("Amoxicilin"), Verifier.key("Amoxicillin"));
        assertEquals(Verifier.key("Cefalexin"), Verifier.key("Cephalexin"));
        assertNotEquals(Verifier.key("trung"), Verifier.key("Trứng"));
    }

    @Test
    void penicillinAllergyHitsAmoxicilinThroughItsClassAndRaisesRisk() {
        AiReply r = verify("Mình tra được Amoxicilin.", "NONE", items(AMOXICILIN), List.of("Penicillin"), List.of());
        assertEquals("HIGH", r.risk());
        assertTrue(r.reply().contains("dị ứng Penicillin"), r.reply());
        assertEquals(List.of("ASK_PHARMACIST"), r.actions());
        assertTrue(r.trace().contains("check_allergy Penicillin ↔ Amoxicilin → HIGH"), r.trace().toString());
    }

    @Test
    void shortAllergyEntriesAreSkipped() {
        AiReply r = verify("Mình tra được Amoxicilin.", "NONE", items(AMOXICILIN), List.of("sữa"), List.of());
        assertEquals("NONE", r.risk());
    }

    @Test
    void codeNeverLowersTheModelsRisk() {
        AiReply r = verify("Không nên dùng Amoxicilin.", "HIGH", items(AMOXICILIN), List.of(), List.of());
        assertEquals("HIGH", r.risk());
    }

    @Test
    void interactionNamedInEitherMonographRaisesCaution() {
        AiReply r = verify("Amoxicilin và Warfarin.", "NONE", items(AMOXICILIN, WARFARIN), List.of(), List.of());
        assertEquals("CAUTION", r.risk());
        assertTrue(r.reply().contains("có nhắc tương tác với nhau"), r.reply());
        assertTrue(r.trace().contains("check_interaction Amoxicilin ↔ Warfarin → CAUTION"), r.trace().toString());
    }

    @Test
    void unmatchedDrugInTheAnswerIsLabelledAndGetsThePharmacistChip() {
        AiReply r = verify("Xyzamol thường dùng để giảm đau.", "NONE", items(UNKNOWN), List.of(), List.of());
        assertEquals(List.of("Xyzamol"), r.unverified());
        assertTrue(r.reply().contains("Thông tin về Xyzamol chưa được đối chiếu"), r.reply());
        assertEquals(List.of("ASK_PHARMACIST"), r.actions());
        assertEquals("NONE", r.risk());
    }

    @Test
    void knownDrugNamedWithoutALookupIsUnverifiedUnlessTheLookupQuotedIt() {
        List<String> known = List.of("Amoxicilin", "Ibuprofen", "Allopurinol");
        AiReply r = verify("Amoxicilin, còn Ibuprofen thì...", "NONE", items(AMOXICILIN), List.of(), known);
        assertEquals(List.of("Ibuprofen"), r.unverified());
        // Allopurinol is named by the Amoxicilin monograph's interactions: grounded.
        AiReply q = verify("Amoxicilin có tương tác với Allopurinol.", "NONE", items(AMOXICILIN), List.of(), known);
        assertEquals(List.of(), q.unverified());
    }

    @Test
    void knownNameScanSkipsShortNamesAndMatchesWholeWords() {
        AiReply r = verify("Paracodeinum không có sắt.", "NONE", List.of(), List.of(), List.of("Codein", "Sắt"));
        assertEquals(List.of(), r.unverified());
    }

    @Test
    void withdrawnRegistrationGetsANote() {
        AiReply r = verify("Oldbrand chứa Paracetamol.", "NONE", items(WITHDRAWN), List.of(), List.of());
        assertTrue(r.reply().contains("Oldbrand 500mg (SĐK VD-1234-10) đã bị rút số đăng ký."), r.reply());
    }

    @Test
    void citesWhatTheReplyNames() {
        AiReply q = verify("Amoxicilin là kháng sinh.", "NONE", items(AMOXICILIN), List.of(), List.of());
        assertEquals(List.of(new AiReply.Citation("monograph", "m-amox", "Chuyên luận Amoxicilin")), q.citations());
        // Warfarin is named by the interaction line the verifier appends, so it is cited too.
        AiReply r = verify("Amoxicilin là kháng sinh.", "NONE", items(AMOXICILIN, WARFARIN), List.of(), List.of());
        assertEquals(List.of("m-amox", "m-warf"), r.citations().stream().map(AiReply.Citation::id).toList());
        AiReply p = verify("Oldbrand chứa Paracetamol.", "NONE", items(WITHDRAWN), List.of(), List.of());
        assertEquals(List.of(new AiReply.Citation("drug", "d-old", "Oldbrand 500mg · SĐK VD-1234-10")), p.citations());
    }

    @Test
    void cleanAnswerPassesThroughUntouched() {
        AiReply r = verify("Amoxicilin là kháng sinh.", "NONE", items(AMOXICILIN), List.of(), List.of("Amoxicilin"));
        assertEquals("Amoxicilin là kháng sinh.", r.reply());
        assertEquals(List.of(), r.actions());
        assertEquals(List.of("answer risk=NONE"), r.trace());
    }

    @Test
    void allergiesComeFromStringsAndObjectsAlike() {
        HealthProfile p = new HealthProfile(null, null, null, null, Map.of("allergies", List.of(
                "Penicillin", Map.of("name", "Aspirin", "severity", "Cao"), Map.of("agent", "Sulfamid"), Map.of("name", " "))));
        assertEquals(List.of("Penicillin", "Aspirin", "Sulfamid"), Verifier.allergies(p));
        assertEquals(List.of(), Verifier.allergies(null));
        assertEquals(List.of(), Verifier.allergies(new HealthProfile(null, null, null, null, Map.of())));
    }
}
