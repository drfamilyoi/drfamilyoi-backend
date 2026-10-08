package com.dfoi.drfamilyoi.ai;


import com.dfoi.drfamilyoi.dto.response.AiReply;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    static final String NO_MONOGRAPH = """
            {"query": "Hapacol", "match": "product",
             "product": {"id": "d-hap", "ten_thuoc": "Hapacol 250", "hoat_chat_chinh": "Paracetamol 250mg",
                         "so_dang_ky": "VD-2222-12", "is_da_rut_so_dang_ky": false, "is_het_han": false},
             "monographs": []}
            """;
    static final String CLAVULANIC = """
            {"id": "m-clav", "active_ingredient_name": "Acid clavulanic",
             "pharmacological_class": "Chất ức chế beta-lactamase",
             "contraindications": "Tiền sử vàng da.", "interactions": ""}
            """;
    /** Augmentin, with the monographs given. */
    static String augmentin(String monographs) {
        return """
                {"query": "Augmentin", "match": "product",
                 "product": {"id": "d-aug", "ten_thuoc": "Augmentin 625mg",
                             "hoat_chat_chinh": "Amoxicilin 500mg; Acid clavulanic 125mg", "so_dang_ky": "VN-1111-11",
                             "is_da_rut_so_dang_ky": false, "is_het_han": false},
                 "monographs": [%s]}
                """.formatted(monographs);
    }

    static List<JsonNode> items(String... json) {
        return Arrays.stream(json).map(JSON::readTree).toList();
    }

    static AiReply verify(String text, String risk, List<JsonNode> lookups, List<String> allergies, List<String> known) {
        return Verifier.verify(text, risk, lookups, List.of(), allergies, known, List.of(), List.of());
    }

    /** The user's own meds, added by code and never asked about: a greeting must not re-warn about them. */
    @Test
    void conflictsOnlyAmongAddedMedsStayOutOfAnAnswerAboutSomethingElse() {
        List<String> both = List.of("Warfarin", "Amoxicillin");
        AiReply hello = Verifier.verify("Chào bạn, mình là trợ lý DrFamilyOi.", "NONE",
                items(WARFARIN, AMOXICILIN), List.of(), List.of(), List.of(), List.of(), both);
        assertEquals("NONE", hello.risk());
        assertFalse(hello.reply().contains("⚠"), hello.reply());

        // Asked about one of them: the pair is about the question.
        AiReply asked = Verifier.verify("Amoxicilin là kháng sinh.", "NONE",
                items(WARFARIN, AMOXICILIN), List.of(), List.of(), List.of(), List.of(), List.of("Warfarin"));
        assertTrue(asked.reply().contains("⚠"), asked.reply());

        // Not asked, but the answer talks about it.
        AiReply named = Verifier.verify("Warfarin là thuốc chống đông.", "NONE",
                items(WARFARIN, AMOXICILIN), List.of(), List.of(), List.of(), List.of(), both);
        assertTrue(named.reply().contains("⚠"), named.reply());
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
    void namingTheUsersOwnAllergenIsNotAnUnverifiedDrugClaim() {
        List<String> known = List.of("Amoxicilin", "Penicilin");
        AiReply r = verify("Amoxicilin thuộc nhóm Penicillin.", "NONE", items(AMOXICILIN), List.of("Penicillin"), known);
        // The allergy hit through Amoxicilin's pharmacological_class still fires...
        assertEquals("HIGH", r.risk());
        assertTrue(r.reply().contains("dị ứng Penicillin"), r.reply());
        // ...but "penicilin" itself is not treated as an unverified drug claim.
        assertFalse(r.unverified().contains("Penicilin"), r.unverified().toString());
        assertFalse(r.reply().contains("Thông tin về Penicilin chưa được đối chiếu"), r.reply());
        assertEquals(1, r.reply().split("dị ứng Penicillin", -1).length - 1, r.reply());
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
    void unmatchedDrugSpelledWithoutDiacriticsIsStillLabelled() {
        String bao = """
                {"query": "Bảo Thanh", "match": "none", "product": null, "monographs": []}
                """;
        AiReply r = verify("Bao Thanh là siro ho.", "NONE", items(bao), List.of(), List.of());
        assertEquals(List.of("Bảo Thanh"), r.unverified());
        assertTrue(r.reply().contains("Thông tin về Bảo Thanh chưa được đối chiếu"), r.reply());
        assertEquals(List.of("ASK_PHARMACIST"), r.actions());
    }

    @Test
    void unmatchedDrugTheAnswerDoesNotNameStillGetsTheChipAndOneGenericLine() {
        String hap = """
                {"query": "Hapacol 250mg", "match": "none", "product": null, "monographs": []}
                """;
        AiReply r = verify("Mình chưa tìm thấy thuốc này.", "NONE", items(UNKNOWN, hap), List.of(), List.of());
        assertEquals(List.of("Xyzamol", "Hapacol 250mg"), r.unverified());
        assertEquals(List.of("ASK_PHARMACIST"), r.actions());
        assertFalse(r.reply().contains("Thông tin về"), r.reply());
        assertEquals(1, r.reply().split("chưa được đối chiếu", -1).length - 1, r.reply());
        // "Hapacol 250mg" is named when the answer says "Hapacol".
        AiReply q = verify("Hapacol là thuốc hạ sốt.", "NONE", items(hap), List.of(), List.of());
        assertTrue(q.reply().contains("Thông tin về Hapacol 250mg chưa được đối chiếu"), q.reply());
    }

    @Test
    void productWithoutMonographsIsTreatedAsUnverified() {
        AiReply r = verify("Hapacol 250 chứa paracetamol.", "NONE", items(NO_MONOGRAPH), List.of(), List.of());
        assertEquals(List.of("Hapacol"), r.unverified());
        assertTrue(r.reply().contains("Thông tin về Hapacol chưa được đối chiếu"), r.reply());
        assertEquals(List.of("ASK_PHARMACIST"), r.actions());
        assertEquals("NONE", r.risk());
        // Still a registered product: cited.
        assertEquals(List.of("d-hap"), r.citations().stream().map(AiReply.Citation::id).toList());
    }

    @Test
    void allergenNamedOnlyInTheProductsActiveIngredientsStillHits() {
        AiReply r = verify("Augmentin là kháng sinh.", "NONE", items(augmentin(CLAVULANIC)),
                List.of("Amoxicillin"), List.of());
        assertEquals("HIGH", r.risk());
        assertTrue(r.reply().contains("dị ứng Amoxicillin"), r.reply());
        assertEquals(List.of("ASK_PHARMACIST"), r.actions());
        assertTrue(r.trace().contains("check_allergy Amoxicillin ↔ Augmentin 625mg → HIGH"), r.trace().toString());
    }

    @Test
    void allergenInBothAMonographAndTheActiveIngredientsWarnsOnce() {
        String amox = JSON.readTree(AMOXICILIN).path("monographs").path(0).toString();
        AiReply r = verify("Augmentin là kháng sinh.", "NONE", items(augmentin(CLAVULANIC + "," + amox)),
                List.of("Amoxicillin"), List.of());
        assertEquals("HIGH", r.risk());
        assertEquals(1, r.reply().split("dị ứng Amoxicillin", -1).length - 1, r.reply());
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
    void notLookedUpIsTheKnownNameScanOnItsOwn() {
        List<String> known = List.of("Amoxicilin", "Ibuprofen", "Allopurinol");
        assertEquals(List.of("Ibuprofen"),
                Verifier.notLookedUp("Amoxicilin, Allopurinol, còn Ibuprofen thì...", items(AMOXICILIN), known, List.of()));
        assertEquals(List.of(), Verifier.notLookedUp("Amoxicilin là kháng sinh.", items(AMOXICILIN), known, List.of()));
    }

    @Test
    void notLookedUpSkipsAMonographNameThatIsTheUsersOwnAllergen() {
        // "Amoxicillin thuộc nhóm Penicillin" is the model naming the user's own
        // allergen, not an unverified drug claim about "penicilin".
        List<String> known = List.of("Amoxicilin", "Penicilin");
        assertEquals(List.of(), Verifier.notLookedUp("Amoxicilin thuộc nhóm Penicillin.", items(AMOXICILIN), known,
                List.of("Penicillin")));
        // "Pênicilin" folds the same way, diacritics and all.
        assertEquals(List.of(), Verifier.notLookedUp("Amoxicilin thuộc nhóm Pênicilin.", items(AMOXICILIN), known,
                List.of("Penicillin")));
    }

    @Test
    void notLookedUpStillFlagsAMonographNameThatIsNotAnAllergen() {
        // Guard: the allergy skip must not swallow unrelated known names.
        List<String> known = List.of("Amoxicilin", "Ibuprofen");
        assertEquals(List.of("Ibuprofen"), Verifier.notLookedUp("Amoxicilin, Ibuprofen thì...", items(AMOXICILIN),
                known, List.of("Penicillin")));
    }

    @Test
    void notLookedUpSkipsACombinationNameMadeOfLookedUpIngredients() {
        // DFOI-226: "Augmentin chứa Amoxicilin và Acid clavulanic" lists the product's own ingredients,
        // and a combined monograph happens to carry exactly that name. Re-looking it up made a second
        // item, so the net warned Amoxicilin ↔ its own combination and repeated the allergy line.
        String amox = JSON.readTree(AMOXICILIN).path("monographs").path(0).toString();
        List<JsonNode> aug = items(augmentin(CLAVULANIC + "," + amox));
        List<String> known = List.of("Amoxicilin", "Acid clavulanic", "Amoxicilin và acid clavulanic",
                "Amoxicilin + acid clavulanic", "Amoxicilin và ibuprofen", "Ibuprofen");
        assertEquals(List.of(), Verifier.notLookedUp(
                "Augmentin chứa Amoxicilin và Acid clavulanic.", aug, known, List.of()));
        assertEquals(List.of(), Verifier.notLookedUp(
                "Augmentin chứa Amoxicilin + acid clavulanic.", aug, known, List.of()));
        // Guard: a combination with an ingredient nobody looked up is still a claim to check.
        assertEquals(List.of("Amoxicilin và ibuprofen", "Ibuprofen"), Verifier.notLookedUp(
                "Có thể dùng Amoxicilin và ibuprofen.", aug, known, List.of()));
    }

    static final String IBUPROFEN = """
            {"query": "Ibuprofen", "match": "ingredient", "product": null, "monographs": [
              {"id": "m-ibu", "active_ingredient_name": "Ibuprofen", "pharmacological_class": "Thuốc chống viêm không steroid",
               "contraindications": "Loét dạ dày tá tràng tiến triển.", "interactions": "Làm tăng nồng độ lithi."}]}
            """;

    @Test
    void aRecheckedDrugWithoutAConflictIsStillUnverified() {
        // The model wrote about Ibuprofen without seeing its monograph: code's
        // lookup afterwards only feeds the conflict net, it grounds nothing.
        AiReply r = Verifier.verify("Ibuprofen dùng được cho người đau dạ dày.", "NONE", List.of(), items(IBUPROFEN),
                List.of(), List.of("Ibuprofen"), List.of(), List.of());
        assertEquals(List.of("Ibuprofen"), r.unverified());
        assertTrue(r.reply().contains("Thông tin về Ibuprofen chưa được đối chiếu"), r.reply());
        assertEquals(List.of("ASK_PHARMACIST"), r.actions());
        assertEquals(List.of(), r.citations());
        assertEquals("NONE", r.risk());
    }

    @Test
    void aRecheckedMonographGroundsNoOtherName() {
        // Amoxicilin's interactions name Allopurinol, but the model never saw that text.
        AiReply r = Verifier.verify("Amoxicilin có tương tác với Allopurinol.", "NONE", List.of(), items(AMOXICILIN),
                List.of(), List.of("Amoxicilin", "Allopurinol"), List.of(), List.of());
        assertEquals(List.of("Amoxicilin", "Allopurinol"), r.unverified());
    }

    @Test
    void aCurrentMedMissingFromTheDbIsNotFlagged() {
        // Code added these to the lookup, the model never asked: a miss means the
        // DB lacks them, not that the answer claims anything unchecked.
        String tonic = """
                {"query": "Thuốc bổ gan X", "match": "none", "product": null, "monographs": []}
                """;
        AiReply r = Verifier.verify("Amoxicilin là kháng sinh.", "NONE", items(AMOXICILIN, tonic, NO_MONOGRAPH), List.of(),
                List.of(), List.of(), List.of(), List.of("Thuốc bổ gan X", "Hapacol"));
        assertEquals(List.of(), r.unverified());
        assertEquals(List.of(), r.actions());
        assertEquals("Amoxicilin là kháng sinh.", r.reply());
        // A current med that is found still meets the interaction net.
        AiReply q = Verifier.verify("Amoxicilin là kháng sinh.", "NONE", items(AMOXICILIN, WARFARIN), List.of(),
                List.of(), List.of(), List.of(), List.of("Warfarin"));
        assertEquals("CAUTION", q.risk());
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
