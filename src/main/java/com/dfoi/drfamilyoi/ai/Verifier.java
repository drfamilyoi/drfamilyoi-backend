package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.response.AiReply;
import tools.jackson.databind.JsonNode;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The half of the harness that does not trust the model. It gets the model's
 * {@code {text, risk}} and every {@code find_drugs} result from this turn, and
 * decides citations, unverified names, the final risk and the pharmacist chip.
 * Nothing here touches the network, so every rule is a unit test.
 */
public final class Verifier {

    static final List<String> RISKS = List.of("NONE", "CAUTION", "HIGH");
    static final String ASK_PHARMACIST = "ASK_PHARMACIST";
    private static final List<String> MONOGRAPH_TEXT =
            List.of("pharmacological_class", "indications", "contraindications", "side_effects", "interactions");

    private Verifier() {
    }

    /**
     * @param lookups    every item {@code find_drugs} returned this turn
     * @param recheck    what code looked up after the answer ({@link com.dfoi.drfamilyoi.service.AiService}); feeds
     *                   the allergy / interaction net only — never cited, never grounds a name
     * @param allergies  from the health profile, see {@link #allergies}
     * @param knownNames every monograph name ({@code monograph_names()})
     * @param trace      the loop's trace; the verifier's own lines go on a copy
     * @param addedMeds  current meds code added to the lookup unasked; one that finds
     *                   nothing is simply not in the DB, not a claim to flag
     */
    public static AiReply verify(String text, String risk, List<JsonNode> lookups, List<JsonNode> recheck,
                                 List<String> allergies, List<String> knownNames, List<String> trace,
                                 List<String> addedMeds) {
        // What the model saw: cited, grounds names, notes on registrations.
        Map<String, JsonNode> monographs = new LinkedHashMap<>();
        Map<String, JsonNode> products = new LinkedHashMap<>();
        // What the conflict net checks: the above plus the recheck.
        Map<String, JsonNode> netMonographs = new LinkedHashMap<>();
        Map<String, JsonNode> netProducts = new LinkedHashMap<>();
        // product id -> ids of the monographs its lookup came back with
        Map<String, Set<String>> productMonographs = new LinkedHashMap<>();
        Set<String> unmatched = new LinkedHashSet<>();
        List<JsonNode> all = new ArrayList<>(lookups);
        all.addAll(recheck);
        for (int i = 0; i < all.size(); i++) {
            JsonNode item = all.get(i);
            // The model wrote about a rechecked drug without seeing it: the recheck
            // may raise the risk, never make the answer look grounded.
            boolean seen = i < lookups.size();
            // A product with no monograph is a registration, not drug information:
            // nothing the answer says about it was checked against anything.
            String match = str(item, "match");
            if (seen && ("none".equals(match) || ("product".equals(match) && item.path("monographs").isEmpty()))) {
                String query = str(item, "query");
                if (!query.isBlank() && !addedMeds.contains(query)) unmatched.add(query);
            }
            Set<String> ids = new LinkedHashSet<>();
            for (JsonNode m : item.path("monographs")) {
                netMonographs.putIfAbsent(str(m, "id"), m);
                if (seen) monographs.putIfAbsent(str(m, "id"), m);
                ids.add(str(m, "id"));
            }
            JsonNode product = item.path("product");
            if (product.isObject()) {
                netProducts.putIfAbsent(str(product, "id"), product);
                if (seen) products.putIfAbsent(str(product, "id"), product);
                productMonographs.computeIfAbsent(str(product, "id"), k -> new LinkedHashSet<>()).addAll(ids);
            }
        }

        List<String> notes = new ArrayList<>();
        List<String> steps = new ArrayList<>(trace);
        String finalRisk = risk;

        // Substring, not whole-word: "penicilin" has to hit "aminopenicilin".
        for (String allergy : allergies) {
            String a = key(allergy);
            // ponytail: entries under 4 letters (sữa, cua) are skipped — they hit ordinary
            // words in contraindication text. The model still sees them in the prompt.
            if (a.length() < 4) continue;
            Set<String> hitMonographs = new LinkedHashSet<>();
            for (JsonNode m : netMonographs.values()) {
                String name = str(m, "active_ingredient_name");
                String n = key(name);
                boolean hit = (n.length() >= 4 && (n.contains(a) || a.contains(n)))
                        || key(str(m, "pharmacological_class")).contains(a)
                        || key(str(m, "contraindications")).contains(a);
                if (hit) {
                    hitMonographs.add(str(m, "id"));
                    notes.add("⚠ Hồ sơ của bạn ghi dị ứng " + allergy + "; chuyên luận " + name
                            + " có nhắc tới " + allergy + ". Hãy hỏi dược sĩ trước khi dùng.");
                    steps.add("check_allergy " + allergy + " ↔ " + name + " → HIGH");
                    finalRisk = max(finalRisk, "HIGH");
                }
            }
            // The product's own ingredient list, for when its monographs came back
            // partial (Augmentin → Acid clavulanic only). Skipped when one of the
            // product's monographs already warned about this allergy.
            for (JsonNode p : netProducts.values()) {
                String name = str(p, "ten_thuoc");
                if (!key(str(p, "hoat_chat_chinh")).contains(a)) continue;
                if (productMonographs.get(str(p, "id")).stream().anyMatch(hitMonographs::contains)) continue;
                notes.add("⚠ Hồ sơ của bạn ghi dị ứng " + allergy + "; thành phần của " + name
                        + " có nhắc tới " + allergy + ". Hãy hỏi dược sĩ trước khi dùng.");
                steps.add("check_allergy " + allergy + " ↔ " + name + " → HIGH");
                finalRisk = max(finalRisk, "HIGH");
            }
        }

        List<JsonNode> found = new ArrayList<>(netMonographs.values());
        for (int i = 0; i < found.size(); i++) {
            for (int j = i + 1; j < found.size(); j++) {
                String a = str(found.get(i), "active_ingredient_name");
                String b = str(found.get(j), "active_ingredient_name");
                if (interactionNames(found.get(i), b) || interactionNames(found.get(j), a)) {
                    notes.add("⚠ Chuyên luận " + a + " và " + b
                            + " có nhắc tương tác với nhau. Hãy hỏi dược sĩ trước khi dùng chung.");
                    steps.add("check_interaction " + a + " ↔ " + b + " → CAUTION");
                    finalRisk = max(finalRisk, "CAUTION");
                }
            }
        }

        for (JsonNode p : products.values()) {
            String reg = registration(p);
            String label = str(p, "ten_thuoc") + (reg.isEmpty() ? "" : " (SĐK " + reg + ")");
            if (p.path("is_da_rut_so_dang_ky").asBoolean(false)) notes.add("ⓘ " + label + " đã bị rút số đăng ký.");
            else if (p.path("is_het_han").asBoolean(false)) notes.add("ⓘ " + label + " đã hết hạn số đăng ký.");
        }

        // Everything that found nothing is unverified whether or not the answer
        // repeats the name: the model may have retyped it, or talked about it
        // without naming it. Named ones get their own line, the rest one shared line.
        Set<String> unverified = new LinkedHashSet<>(unmatched);
        Set<String> named = new LinkedHashSet<>();
        String plainAnswer = fold(text);
        for (String q : unmatched) {
            String f = fold(q);
            // "Hapacol 250mg" is named when the answer says "Hapacol".
            String brand = f.split("\\s+")[0];
            if (containsWord(plainAnswer, f) || (brand.length() >= 4 && containsWord(plainAnswer, brand))) named.add(q);
        }
        for (String name : notLookedUp(text, lookups, knownNames, allergies)) {
            unverified.add(name);
            named.add(name);
        }
        for (String u : named) {
            notes.add("Thông tin về " + u + " chưa được đối chiếu với dữ liệu thuốc của DrFamilyOi.");
        }
        if (!named.containsAll(unmatched)) {
            notes.add("Một số thuốc bạn hỏi chưa được đối chiếu với dữ liệu thuốc của DrFamilyOi"
                    + " — hãy hỏi dược sĩ trước khi dùng.");
        }

        String reply = notes.isEmpty() ? text : text + "\n\n" + String.join("\n", notes);
        String shown = key(reply);
        List<AiReply.Citation> citations = new ArrayList<>();
        for (JsonNode m : monographs.values()) {
            String name = str(m, "active_ingredient_name");
            if (!key(name).isBlank() && shown.contains(key(name))) {
                citations.add(new AiReply.Citation("monograph", str(m, "id"), "Chuyên luận " + name));
            }
        }
        for (JsonNode p : products.values()) {
            String name = str(p, "ten_thuoc");
            String reg = registration(p);
            // "Augmentin 625mg" is cited when the reply says "Augmentin".
            String brand = key(name).split("\\s+")[0];
            if (brand.length() >= 4 && shown.contains(brand)) {
                citations.add(new AiReply.Citation("drug", str(p, "id"), reg.isEmpty() ? name : name + " · SĐK " + reg));
            }
        }

        List<String> actions = "NONE".equals(finalRisk) && unverified.isEmpty() ? List.of() : List.of(ASK_PHARMACIST);
        steps.add("answer risk=" + finalRisk);
        return new AiReply(reply, finalRisk, citations, List.copyOf(unverified), actions, steps);
    }

    /**
     * Monograph names the answer mentions with nothing behind them. A name is
     * grounded if it was looked up, or if retrieved monograph text names it (an
     * interaction the model is quoting), or if it is one of the user's own
     * allergy names — naming the allergen the user already told us about is not
     * a drug claim, so it never gets re-looked-up or flagged. {@link com.dfoi.drfamilyoi.service.AiService}
     * looks the rest up once more for the conflict net; they stay unverified
     * either way.
     */
    public static List<String> notLookedUp(String text, List<JsonNode> lookups, List<String> knownNames,
                                            List<String> allergies) {
        Set<String> lookedUp = new HashSet<>();
        StringBuilder retrieved = new StringBuilder();
        for (JsonNode item : lookups) {
            for (JsonNode m : item.path("monographs")) {
                lookedUp.add(key(str(m, "active_ingredient_name")));
                for (String field : MONOGRAPH_TEXT) retrieved.append(key(str(m, field))).append('\n');
            }
            if (item.path("product").isObject()) lookedUp.add(key(str(item.path("product"), "ten_thuoc")));
        }
        Set<String> allergyFolds = new HashSet<>();
        for (String allergy : allergies) allergyFolds.add(fold(allergy));
        String answer = key(text);
        List<String> out = new ArrayList<>();
        for (String name : knownNames) {
            String n = key(name);
            // ponytail: names under 5 letters (Sắt, Kẽm) are skipped — they collide
            // with everyday Vietnamese words.
            if (n.length() < 5 || lookedUp.contains(n) || retrieved.indexOf(n) >= 0) continue;
            if (allergyFolds.contains(fold(name))) continue;
            if (containsWord(answer, n)) out.add(name);
        }
        return out;
    }

    /**
     * Allergy names from {@code medical_data.allergies}: plain strings or
     * {@code {name | agent, severity}} objects — the same shapes S09 reads.
     */
    public static List<String> allergies(HealthProfile profile) {
        if (profile == null || !(profile.medicalData() instanceof Map<?, ?> data)) return List.of();
        if (!(data.get("allergies") instanceof List<?> entries)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object entry : entries) {
            Object name = entry instanceof Map<?, ?> m ? (m.get("name") != null ? m.get("name") : m.get("agent")) : entry;
            if (name != null && !name.toString().isBlank()) out.add(name.toString().trim());
        }
        return out;
    }

    /**
     * Folds Vietnamese INN spelling onto how people type drug names: lower case,
     * "ph" → "f", repeated letters collapsed — so "Penicillin" and "Cephalexin"
     * match "penicilin" and "cefalexin". Diacritics are kept on purpose: without
     * them "trứng" becomes "trung" and hits "trung bình".
     */
    static String key(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)
                .replace("ph", "f").replaceAll("(\\p{L})\\1+", "$1");
    }

    /**
     * {@link #key} without diacritics, for matching a name the model may have
     * retyped ("Bao Thanh" for "Bảo Thanh"). Names only, never allergy or
     * monograph text — see {@link #key} for why.
     */
    static String fold(String s) {
        if (s == null) return "";
        String plain = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .replace('đ', 'd').replace('Đ', 'D');
        return key(plain);
    }

    static String max(String a, String b) {
        return RISKS.indexOf(a) >= RISKS.indexOf(b) ? a : b;
    }

    /** The field as text; "" when missing or JSON null (Jackson 3's asString() throws on a missing node). */
    private static String str(JsonNode node, String field) {
        return node.path(field).asString("");
    }

    /** Excel turned ~45% of so_dang_ky into "8.9311E+11"; the digits are gone, so show none. */
    private static final Pattern MANGLED_REG = Pattern.compile("\\d(\\.\\d+)?[eE]\\+\\d+");

    // ponytail: hides the damage until commercial_drugs is re-imported with so_dang_ky as text.
    static String registration(JsonNode product) {
        String reg = str(product, "so_dang_ky").trim();
        return MANGLED_REG.matcher(reg).matches() ? "" : reg;
    }

    /** Does monograph {@code m}'s interactions section name {@code other}? */
    private static boolean interactionNames(JsonNode m, String other) {
        String o = key(other);
        return o.length() >= 5 && key(str(m, "interactions")).contains(o);
    }

    private static boolean containsWord(String haystack, String word) {
        return haystack.contains(word)
                && Pattern.compile("(?<!\\p{L})" + Pattern.quote(word) + "(?!\\p{L})").matcher(haystack).find();
    }
}
