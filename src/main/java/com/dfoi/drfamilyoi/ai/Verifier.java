package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.response.AiReply;
import com.dfoi.drfamilyoi.dto.response.MedicationCheck;
import tools.jackson.databind.JsonNode;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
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
        return verify(text, risk, lookups, recheck, allergies, knownNames, trace, addedMeds, List.of());
    }

    /** {@link #verify} with migration 044's curated pairs in the conflict net. */
    public static AiReply verify(String text, String risk, List<JsonNode> lookups, List<JsonNode> recheck,
                                 List<String> allergies, List<String> knownNames, List<String> trace,
                                 List<String> addedMeds, List<CuratedPair> curated) {
        // What the model saw: cited, grounds names, notes on registrations.
        Map<String, JsonNode> monographs = new LinkedHashMap<>();
        Map<String, JsonNode> products = new LinkedHashMap<>();
        Set<String> unmatched = new LinkedHashSet<>();
        for (JsonNode item : lookups) {
            // A product with no monograph is a registration, not drug information:
            // nothing the answer says about it was checked against anything.
            String match = str(item, "match");
            if ("none".equals(match) || ("product".equals(match) && item.path("monographs").isEmpty())) {
                String query = str(item, "query");
                if (!query.isBlank() && !addedMeds.contains(query)) unmatched.add(query);
            }
            for (JsonNode m : item.path("monographs")) monographs.putIfAbsent(str(m, "id"), m);
            JsonNode product = item.path("product");
            if (product.isObject()) products.putIfAbsent(str(product, "id"), product);
        }

        List<String> notes = new ArrayList<>();
        List<String> steps = new ArrayList<>(trace);
        String finalRisk = risk;

        // The conflict net also covers the recheck: the model wrote about those drugs
        // without seeing them, so they may raise the risk, never make the answer look grounded.
        List<JsonNode> all = new ArrayList<>(lookups);
        all.addAll(recheck);
        // A conflict has to touch what this turn is about: a drug the model asked for, one the
        // answer names, or the recheck. The user's own meds that code added unasked are there to
        // pair with those, not with each other — otherwise "xin chào" re-warns Warfarin + Aspirin
        // every turn. S24 and the save check show the plans' own pairs.
        String plain = fold(text);
        Set<String> about = new HashSet<>();
        for (JsonNode item : all) {
            String query = str(item, "query");
            boolean addedUnasked = !recheck.contains(item) && addedMeds.contains(query);
            if (addedUnasked && !containsWord(plain, fold(query))) continue;
            for (JsonNode m : item.path("monographs")) about.add(str(m, "active_ingredient_name"));
            about.add(str(item.path("product"), "ten_thuoc"));
        }
        about.remove("");
        for (MedicationCheck.Conflict c : conflicts(all, allergies, List.of(), curated)) {
            if (c.drugs().stream().noneMatch(about::contains)) continue;
            notes.add(c.message());
            steps.add(step(c));
            finalRisk = max(finalRisk, c.risk());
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
     * Allergy, chronic-condition and drug–drug hits among {@code items} (find_drugs
     * results), in that order. The chat's net ({@link #verify}) and
     * {@code POST /ai/medication-check} share this net, but chat passes allergies only:
     * chronic conditions are for the medication check.
     */
    public static List<MedicationCheck.Conflict> conflicts(List<JsonNode> items, List<String> allergies,
                                                           List<String> conditions) {
        return conflicts(items, allergies, conditions, List.of());
    }

    /**
     * {@link #conflicts} with migration 044's curated pairs: they come first among the drug pairs, and a
     * pair they cover is not repeated from the monograph text — the curated line says more.
     */
    public static List<MedicationCheck.Conflict> conflicts(List<JsonNode> items, List<String> allergies,
                                                           List<String> conditions, List<CuratedPair> curated) {
        Map<String, JsonNode> monographs = new LinkedHashMap<>();
        Map<String, JsonNode> products = new LinkedHashMap<>();
        // product id -> ids of the monographs its lookup came back with
        Map<String, Set<String>> productMonographs = new LinkedHashMap<>();
        // monograph id -> indexes of the lookup items it came back in
        Map<String, Set<Integer>> itemsOf = new HashMap<>();
        int index = -1;
        for (JsonNode item : items) {
            index++;
            Set<String> ids = new LinkedHashSet<>();
            for (JsonNode m : item.path("monographs")) {
                monographs.putIfAbsent(str(m, "id"), m);
                ids.add(str(m, "id"));
                itemsOf.computeIfAbsent(str(m, "id"), k -> new HashSet<>()).add(index);
            }
            JsonNode product = item.path("product");
            if (product.isObject()) {
                products.putIfAbsent(str(product, "id"), product);
                productMonographs.computeIfAbsent(str(product, "id"), k -> new LinkedHashSet<>()).addAll(ids);
            }
        }
        List<MedicationCheck.Conflict> out = new ArrayList<>();

        // Substring, not whole-word: "penicilin" has to hit "aminopenicilin".
        for (String allergy : allergies) {
            String a = key(allergy);
            if (tooShort(a)) continue;   // reported by unchecked()
            Set<String> hitMonographs = new LinkedHashSet<>();
            for (JsonNode m : monographs.values()) {
                String name = str(m, "active_ingredient_name");
                String n = key(name);
                String cls = str(m, "pharmacological_class");
                String evidence;
                if (n.length() >= 4 && (n.contains(a) || a.contains(n))) evidence = cap(name);
                else if (key(cls).contains(a)) evidence = cap(cls);
                else if (key(str(m, "contraindications")).contains(a)) evidence = sentence(str(m, "contraindications"), a);
                else continue;
                hitMonographs.add(str(m, "id"));
                out.add(new MedicationCheck.Conflict("ALLERGY", "HIGH", List.of(name), allergy, evidence,
                        "⚠ Hồ sơ của bạn ghi dị ứng " + allergy + "; chuyên luận " + name
                                + " có nhắc tới " + allergy + ". Hãy hỏi dược sĩ trước khi dùng."));
            }
            // The product's own ingredient list, for when its monographs came back
            // partial (Augmentin → Acid clavulanic only). Skipped when one of the
            // product's monographs already warned about this allergy.
            for (JsonNode p : products.values()) {
                String name = str(p, "ten_thuoc");
                String ingredients = str(p, "hoat_chat_chinh");
                if (!key(ingredients).contains(a)) continue;
                if (productMonographs.get(str(p, "id")).stream().anyMatch(hitMonographs::contains)) continue;
                out.add(new MedicationCheck.Conflict("ALLERGY", "HIGH", List.of(name), allergy, cap(ingredients),
                        "⚠ Hồ sơ của bạn ghi dị ứng " + allergy + "; thành phần của " + name
                                + " có nhắc tới " + allergy + ". Hãy hỏi dược sĩ trước khi dùng."));
            }
        }

        // Only the contraindications section: a condition named under side effects or
        // indications is not a reason to stop.
        for (String condition : conditions) {
            List<String> terms = conditionTerms(condition);
            for (JsonNode m : monographs.values()) {
                String contra = str(m, "contraindications");
                String k = key(contra);
                String term = terms.stream().filter(k::contains).findFirst().orElse(null);
                if (term == null) continue;
                String name = str(m, "active_ingredient_name");
                out.add(new MedicationCheck.Conflict("CONDITION", "CAUTION", List.of(name), condition,
                        sentence(contra, term),
                        "⚠ Hồ sơ của bạn ghi " + condition + "; phần chống chỉ định của chuyên luận " + name
                                + " có nhắc tới bệnh này. Hãy hỏi dược sĩ trước khi dùng."));
            }
        }

        List<MedicationCheck.Conflict> pairs = CuratedInteractions.drugPairs(items, curated);
        out.addAll(pairs);
        Set<Set<String>> covered = new HashSet<>();
        for (MedicationCheck.Conflict c : pairs) covered.add(Set.copyOf(c.drugs()));

        // Every pair, not just pairs with the newest drug (DFOI-60's DoD).
        List<JsonNode> found = new ArrayList<>(monographs.values());
        for (int i = 0; i < found.size(); i++) {
            for (int j = i + 1; j < found.size(); j++) {
                // Ingredients of one product (Augmentin = Amoxicilin + Acid clavulanic,
                // co-trimoxazol) are meant to be taken together; their monographs naming
                // each other is no warning.
                if (!Collections.disjoint(itemsOf.get(str(found.get(i), "id")), itemsOf.get(str(found.get(j), "id")))) continue;
                String a = str(found.get(i), "active_ingredient_name");
                String b = str(found.get(j), "active_ingredient_name");
                if (!a.equals(b) && covered.contains(Set.of(a, b))) continue;
                String evidence;
                if (interactionNames(found.get(i), b)) evidence = sentence(str(found.get(i), "interactions"), key(b));
                else if (interactionNames(found.get(j), a)) evidence = sentence(str(found.get(j), "interactions"), key(a));
                else continue;
                out.add(new MedicationCheck.Conflict("INTERACTION", "CAUTION", List.of(a, b), null, evidence,
                        "⚠ Chuyên luận " + a + " và " + b
                                + " có nhắc tương tác với nhau. Hãy hỏi dược sĩ trước khi dùng chung."));
            }
        }
        return out;
    }

    /**
     * DFOI-343: one ingredient in two looked-up drugs (Hapacol and Panadol are both paracetamol) — taking
     * both doubles the dose. {@code drugs} is the ingredient, {@code evidence} the drugs as asked. CAUTION,
     * not HIGH: a new prescription often replaces the old product on purpose. Medication check only — the
     * chat's net does not include it.
     */
    public static List<MedicationCheck.Conflict> duplicates(List<JsonNode> items) {
        // ingredient key -> (its name, the queries that resolved to it)
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, Set<String>> queries = new LinkedHashMap<>();
        for (JsonNode item : items) {
            for (JsonNode m : item.path("monographs")) {
                String name = str(m, "active_ingredient_name");
                if (key(name).isEmpty()) continue;
                names.putIfAbsent(key(name), name);
                queries.computeIfAbsent(key(name), k -> new LinkedHashSet<>()).add(str(item, "query").trim());
            }
        }
        List<MedicationCheck.Conflict> out = new ArrayList<>();
        queries.forEach((k, qs) -> {
            if (qs.size() < 2) return;
            String name = names.get(k);
            String drugs = String.join(", ", qs);
            out.add(new MedicationCheck.Conflict("DUPLICATE", "CAUTION", List.of(name), null, drugs,
                    "⚠ " + drugs + " cùng chứa " + name + " — uống cùng lúc dễ quá liều. "
                            + "Nếu đơn mới thay thuốc cũ, hãy ngừng thuốc cũ trước."));
        });
        return out;
    }

    /**
     * ponytail: allergy keys under 4 letters (sữa, cua) are never matched — they hit ordinary
     * words in contraindication text. The model still sees them in the prompt.
     */
    private static boolean tooShort(String allergyKey) {
        return allergyKey.length() < 4;
    }

    /**
     * Profile entries {@link #conflicts} cannot match, as the profile spells them: allergies that
     * are too short, then conditions with no usable term ("Gan", "Gút"). Silence there would read
     * as "no conflict", so the caller says it.
     */
    public static List<String> unchecked(List<String> allergies, List<String> conditions) {
        Set<String> out = new LinkedHashSet<>();
        for (String a : allergies) if (tooShort(key(a))) out.add(a);
        for (String c : conditions) if (conditionTerms(c).isEmpty()) out.add(c);
        return List.copyOf(out);
    }

    /** The trace line for a conflict: {@code check_allergy Penicillin ↔ Amoxicilin → HIGH}. */
    static String step(MedicationCheck.Conflict c) {
        String pair = switch (c.type()) {
            case "INTERACTION" -> "check_interaction " + c.drugs().get(0) + " ↔ " + c.drugs().get(1);
            case "CONDITION" -> "check_condition " + c.about() + " ↔ " + c.drugs().get(0);
            default -> "check_allergy " + c.about() + " ↔ " + c.drugs().get(0);
        };
        return pair + " → " + c.risk();
    }

    // ponytail: three synonyms, the ones people and monographs spell differently most often.
    // Add a row when a real profile misses.
    private static final Map<String, String> CONDITION_SYNONYMS = Map.of(
            "tiểu đường", "đái tháo đường",
            "cao huyết áp", "tăng huyết áp",
            "huyết áp cao", "tăng huyết áp");

    private static final Set<String> QUALIFIERS =
            Set.of("type", "típ", "tip", "tuýp", "độ", "mạn", "cấp", "nặng", "nhẹ", "giai");

    /**
     * What to look for in contraindications for a free-text condition: the text as written, and
     * the part before its first qualifier ("type 2", "độ 2", "mạn"... — profiles add them,
     * monographs name the bare disease), each also without a leading "bệnh"; plus how monographs
     * spell the everyday name. Candidates under 5 letters give nothing: "thận", "gan", "gút" hit
     * "thận trọng" and the like. No prefixes — they over-matched ("đái tháo" → "đái tháo nhạt").
     * ponytail: generic two-word entries like "Huyết áp" can still over-match ("hạ huyết áp");
     * only CAUTION.
     */
    static List<String> conditionTerms(String condition) {
        String c = key(condition).trim();
        List<String> base = new ArrayList<>();
        for (String w : c.split("\\s+")) {
            if (w.matches("\\d+") || QUALIFIERS.contains(w)) break;
            base.add(w);
        }
        Set<String> terms = new LinkedHashSet<>();
        for (String t : List.of(c, String.join(" ", base))) {
            terms.add(t);
            terms.add(t.replaceFirst("^bệnh\\s+", ""));
        }
        terms.removeIf(t -> t.length() < 5);
        CONDITION_SYNONYMS.forEach((said, written) -> {
            if (c.contains(key(said)) || c.contains(key(written))) terms.add(key(written));
        });
        return new ArrayList<>(terms);
    }

    /**
     * The sentence of {@code text} whose {@link #key} contains {@code term}; past 300 characters,
     * a window around the term so the evidence still shows what matched.
     */
    static String sentence(String text, String term) {
        for (String s : text.split("(?<=[.;!?])\\s+|\\n+")) {
            if (key(s).contains(term)) {
                // NFC first so a cut never splits a letter from its combining mark.
                String t = Normalizer.normalize(s.trim(), Normalizer.Form.NFC);
                if (t.length() <= 300) return t;
                int at = Math.max(0, key(t).indexOf(term));   // key-space index: approximate, fine
                int start = Math.max(0, Math.min(at - 100, t.length() - 299));
                if (start == 0) return cap(t);
                return "…" + t.substring(start, Math.min(t.length(), start + 299))
                        + (start + 299 < t.length() ? "…" : "");
            }
        }
        return "";
    }

    private static String cap(String s) {
        return s.length() <= 300 ? s : s.substring(0, 299) + "…";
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
            // A combined monograph ("Amoxicilin và kali clavulanat") whose every part was looked up is the
            // model listing a product's ingredients, not a new drug (DFOI-226).
            List<String> parts = Arrays.stream(n.split("\\s+và\\s+|\\s*[+/,;]\\s*")).map(String::trim).toList();
            if (parts.size() > 1 && lookedUp.containsAll(parts)) continue;
            if (containsWord(answer, n)) out.add(name);
        }
        return out;
    }

    /**
     * Allergy names from {@code medical_data.allergies}: plain strings or
     * {@code {name | agent, severity}} objects — the same shapes S09 reads.
     */
    public static List<String> allergies(HealthProfile profile) {
        return entries(profile, "allergies");
    }

    /** {@code medical_data.chronic_conditions}, or {@code chronic} from before S09 renamed it — as S09 reads it. */
    public static List<String> conditions(HealthProfile profile) {
        return entries(profile, "chronic_conditions", "chronic");
    }

    /** Names under the first of {@code keys} that is present, in the shapes {@link #allergies} describes. */
    private static List<String> entries(HealthProfile profile, String... keys) {
        if (profile == null || !(profile.medicalData() instanceof Map<?, ?> data)) return List.of();
        Object raw = null;
        for (String k : keys) {
            if (data.containsKey(k)) {
                raw = data.get(k);
                break;
            }
        }
        if (!(raw instanceof List<?> list)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object entry : list) {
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

    public static String max(String a, String b) {
        return RISKS.indexOf(a) >= RISKS.indexOf(b) ? a : b;
    }

    /** The field as text; "" when missing or JSON null (Jackson 3's asString() throws on a missing node). */
    private static String str(JsonNode node, String field) {
        return node.path(field).asString("");
    }

    static String registration(JsonNode product) {
        return str(product, "so_dang_ky").trim();
    }

    /** Does monograph {@code m}'s interactions section name {@code other}? */
    private static boolean interactionNames(JsonNode m, String other) {
        String o = key(other);
        return o.length() >= 5 && key(str(m, "interactions")).contains(o);
    }

    static boolean containsWord(String haystack, String word) {
        return haystack.contains(word)
                && Pattern.compile("(?<!\\p{L})" + Pattern.quote(word) + "(?!\\p{L})").matcher(haystack).find();
    }
}
