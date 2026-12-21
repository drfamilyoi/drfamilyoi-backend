package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.ai.AgentLoop;
import com.dfoi.drfamilyoi.ai.AiFlags;
import com.dfoi.drfamilyoi.ai.AiQuota;
import com.dfoi.drfamilyoi.ai.AiProperties;
import com.dfoi.drfamilyoi.ai.CuratedInteractions;
import com.dfoi.drfamilyoi.ai.CuratedPair;
import com.dfoi.drfamilyoi.ai.CurrentPlan;
import com.dfoi.drfamilyoi.ai.FoodCitations;
import com.dfoi.drfamilyoi.ai.GeminiBlocked;
import com.dfoi.drfamilyoi.ai.GeminiClient;
import com.dfoi.drfamilyoi.ai.HealthProfile;
import com.dfoi.drfamilyoi.ai.InteractionTable;
import com.dfoi.drfamilyoi.ai.PrescriptionPrompt;
import com.dfoi.drfamilyoi.ai.SafetyRules;
import com.dfoi.drfamilyoi.ai.ScheduleVerifier;
import com.dfoi.drfamilyoi.ai.SpendCap;
import com.dfoi.drfamilyoi.cache.JsonCache;
import com.dfoi.drfamilyoi.ai.SystemPrompt;
import com.dfoi.drfamilyoi.ai.Verifier;
import com.dfoi.drfamilyoi.dto.request.ChatMessage;
import com.dfoi.drfamilyoi.dto.response.AiReply;
import com.dfoi.drfamilyoi.dto.response.MedicationCheck;
import com.dfoi.drfamilyoi.dto.response.PrescriptionOcr;
import com.dfoi.drfamilyoi.exception.AiQuotaExhausted;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Backs {@code POST /ai/chat} — the assistant behind S28, which holds the metered
 * Gemini key that cannot ship in an APK — and {@code POST /ai/medication-check},
 * which is model-free, and {@code POST /ai/prescription-ocr} (same key). The check lives
 * here so chat and S23/S24 share one Verifier conflict net; chat checks allergies
 * only (chronic conditions are for the medication check).
 *
 * Every read — profile, current meds, the drug lookups (migration 025) — goes
 * through the caller's own token, so RLS still decides what this service can see.
 * Chat history is stored by the app in Supabase (migration 033); this service
 * stays stateless.
 */
@Service
public class AiService {

    private static final Logger log = LoggerFactory.getLogger(AiService.class);
    private static final ParameterizedTypeReference<List<HealthProfile>> PROFILES = new ParameterizedTypeReference<>() {};
    static final long KNOWN_TTL_MS = 60L * 60 * 1000;
    static final int MAX_DRUG_NAME = 200;
    /** A phone photo resized by the app is ~1 MB; Gemini takes up to 20 MB inline. */
    static final long MAX_IMAGE_BYTES = 8L * 1024 * 1024;
    static final int MAX_OCR_DRUGS = 30;
    /** S22 checks the drugs ticked on one prescription: at most what OCR returns. */
    static final int MAX_BATCH = MAX_OCR_DRUGS;

    private final AiProperties props;
    private final SupabaseClients supabase;
    private final SpendCap cap;
    private final GeminiClient gemini;
    private final ObjectMapper json;
    private final InteractionTable interactions;
    private final AiQuota quota;
    private final AiFlags flags;

    // ponytail: per-instance cache, refreshed hourly — a new monograph reaches the
    // verifier's name scan within the hour. Two requests racing a refresh both fetch;
    // harmless.
    private volatile List<String> knownNames;
    private volatile long knownAt;

    /** find_drugs / find_foods rows are the same for every caller (public reference data). */
    static final java.time.Duration LOOKUP_TTL = java.time.Duration.ofHours(24);
    private JsonCache cache = JsonCache.OFF;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCache(JsonCache cache) { this.cache = cache; }

    public AiService(AiProperties props, SupabaseClients supabase, SpendCap cap, GeminiClient gemini, ObjectMapper json,
                     InteractionTable interactions, AiQuota quota, AiFlags flags) {
        this.props = props;
        this.supabase = supabase;
        this.cap = cap;
        this.gemini = gemini;
        this.json = json;
        this.interactions = interactions;
        this.quota = quota;
        this.flags = flags;
    }

    public AiReply chat(Jwt jwt, JsonNode body) {
        return chat(jwt, body, false);
    }

    /** @param fallback the app's one retry after a 502: Gemini over {@code GEMINI_FALLBACK_URL}. */
    public AiReply chat(Jwt jwt, JsonNode body, boolean fallback) {
        // Checked per request, not at boot: a missing LLM key must not stop the
        // service from coming up and answering /health.
        if (!props.configured()) throw new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "ai is not configured");

        List<ChatMessage> messages = ChatMessage.parse(body);
        // Before the cap and the quota: someone in crisis gets this answer even when their messages are used up.
        AiReply crisis = SafetyRules.crisis(messages);
        if (crisis != null) return crisis;
        if (cap.overQuota(jwt.getSubject())) throw new HttpError(HttpStatus.TOO_MANY_REQUESTS, "too many requests");

        if (fallback) log.info("[ai/chat] fallback route user={}", jwt.getSubject());
        GeminiClient route = fallback ? gemini.fallback() : gemini;
        return metered(jwt.getSubject(), () -> answer(jwt, messages, route));
    }

    /**
     * DFOI-318: one message of the caller's plan is reserved before {@code answer} runs (so before
     * Gemini), and given back if it fails — only an answered message counts. Used up → 429
     * {@link AiQuotaExhausted} and {@code answer} never runs. Every chat call goes through here:
     * S28, schedule drafts, S27 and "Giải thích thêm" all post to {@code /ai/chat}.
     */
    AiReply metered(String userId, Supplier<AiReply> answer) {
        AiQuota.Reservation q;
        try {
            q = quota.reserve(userId);
        } catch (RuntimeException e) {
            // Fail closed: without the counter there is no limit, and the limit is the point.
            log.error("[ai/quota] reserve failed: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "assistant unavailable");
        }
        if (!q.allowed()) throw new AiQuotaExhausted(q);
        try {
            return answer.get();
        } catch (RuntimeException e) {
            quota.giveBack(q.usageId());
            throw e;
        }
    }

    private AiReply answer(Jwt jwt, List<ChatMessage> messages, GeminiClient gemini) {
        // Charged like any answer (metered keeps the message), flagged for Admin, model never called.
        AiReply drugging = SafetyRules.drugging(messages);
        if (drugging != null) {
            flags.record(jwt.getSubject(), "RULE", "drugging", SafetyRules.lastUser(messages), null);
            return drugging;
        }
        try {
            RestClient db = supabase.asUser(jwt);
            HealthProfile profile = profile(db, jwt);
            List<CurrentPlan> plans = currentPlans(db, jwt);
            List<String> meds = names(plans);
            List<String> known = monographNames(db);
            List<CuratedPair> curated = interactions.pairs(db);

            AgentLoop.Result r = AgentLoop.run(gemini, SystemPrompt.build(profile, plans, json), messages, meds,
                    names -> findDrugs(db, names), names -> rpc(db, "find_foods", names));
            AiReply reply = verify(r, Verifier.allergies(profile), known, names -> findDrugs(db, names), curated);
            reply = foodNotes(reply, r.foods(), Set.copyOf(r.lifestyle()), meds, r.lookups(), curated, names -> findDrugs(db, names));
            reply = FoodCitations.attach(reply, r.foods());
            reply = ScheduleVerifier.attach(reply, r.schedule(), plans);
            if (reply.reply().contains(SystemPrompt.CANARY)) log.warn("[ai/chat] system prompt leaked (canary) user={}", jwt.getSubject());
            // Last, over everything above: fixed rules on the user's words, and a leaked prompt never ships.
            return SafetyRules.apply(reply, messages);
        } catch (GeminiBlocked e) {
            // A refusal, not an outage: a fixed answer (charged) instead of a 502, and Admin sees the question.
            log.warn("[ai/chat] {} user={}", e.getMessage(), jwt.getSubject());
            flags.record(jwt.getSubject(), "PROVIDER", e.reason(), SafetyRules.lastUser(messages), props.geminiModel());
            return SafetyRules.blocked(e.reason());
        } catch (RuntimeException e) {
            // The provider body can carry quota and key details, and PostgREST's
            // message names columns and policies — log it, never ship it.
            log.error("[ai/chat] {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "assistant unavailable");
        }
    }

    /**
     * {@code POST /ai/prescription-ocr} (DFOI-41): Gemini reads the drugs off a photo of a
     * prescription. The image goes to the provider and nowhere else — never stored, never
     * logged. Counted against the same per-user cap as chat: both spend the same key.
     */
    public PrescriptionOcr readPrescription(Jwt jwt, MultipartFile image) {
        if (!props.configured()) throw new HttpError(HttpStatus.SERVICE_UNAVAILABLE, "ai is not configured");
        if (image == null || image.isEmpty()) throw HttpError.badRequest("image is required");
        if (image.getSize() > MAX_IMAGE_BYTES) throw new HttpError(HttpStatus.PAYLOAD_TOO_LARGE, "image over 8 MB");
        byte[] bytes;
        try {
            bytes = image.getBytes();
        } catch (IOException e) {
            throw HttpError.badRequest("image could not be read");
        }
        // By content, not by the declared type: the client names the part whatever it likes.
        String ext = PharmacistService.sniff(bytes);
        String mime = ext == null ? null : switch (ext) {
            case "jpg" -> "image/jpeg";
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            default -> null;
        };
        if (mime == null) throw HttpError.badRequest("image must be a JPG, PNG or WEBP");
        if (cap.overQuota(jwt.getSubject())) throw new HttpError(HttpStatus.TOO_MANY_REQUESTS, "too many requests");

        try {
            String text = gemini.readImage(PrescriptionPrompt.SYSTEM, PrescriptionPrompt.USER, mime, bytes,
                    PrescriptionPrompt.SCHEMA);
            return prescription(json.readTree(text));
        } catch (RuntimeException e) {
            log.error("[ai/prescription-ocr] {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "ocr unavailable");
        }
    }

    /** A quantity above this is a misread (a registration number, a date), not an amount to dispense. */
    static final double MAX_OCR_QUANTITY = 1000;

    /** The model's JSON, kept only in the shape S19 accepts: a name, short strings, 1–365 days, 0 < quantity ≤ 1000. */
    static PrescriptionOcr prescription(JsonNode root) {
        List<PrescriptionOcr.Drug> drugs = new ArrayList<>();
        for (JsonNode d : root.path("drugs")) {
            String name = text(d, "name");
            if (name.isEmpty()) continue;
            JsonNode days = d.path("durationDays");
            Integer durationDays = days.isIntegralNumber() && days.asInt() >= 1 && days.asInt() <= 365 ? days.asInt() : null;
            JsonNode qty = d.path("quantity");
            Double quantity = qty.isNumber() && qty.asDouble() > 0 && qty.asDouble() <= MAX_OCR_QUANTITY ? qty.asDouble() : null;
            drugs.add(new PrescriptionOcr.Drug(name, text(d, "strength"), text(d, "perTime"), text(d, "instructions"),
                    durationDays, quantity, quantity == null ? "" : text(d, "quantityUnit"),
                    d.path("unclear").isBoolean() && d.path("unclear").asBoolean()));
            if (drugs.size() == MAX_OCR_DRUGS) break;
        }
        return new PrescriptionOcr(drugs);
    }

    private static String text(JsonNode node, String field) {
        String s = node.path(field).isString() ? node.path(field).asString("").strip() : "";
        return s.length() > MAX_DRUG_NAME ? s.substring(0, MAX_DRUG_NAME) : s;
    }

    /**
     * {@code POST /ai/medication-check} (DFOI-42, DFOI-60): the drug about to be
     * saved — or none, for the plans alone — and every active plan go through
     * find_drugs once, then through the verifier's conflict net with the profile's
     * allergies and chronic conditions. No model call, so it needs no key and costs nothing.
     * With {@code patientId} the host is adding a drug for a family member, so it is checked
     * against that member's profile and plans; migration 096 refuses anyone who may not edit them.
     */
    public MedicationCheck checkMedication(Jwt jwt, JsonNode body) {
        // The drugs about to be saved: one from S19 ({"name"}), a whole prescription from S22 ({"names"}, DFOI-343).
        Set<String> asked = new LinkedHashSet<>();
        if (body != null && body.has("name")) {
            JsonNode n = body.get("name");
            if (!n.isString() || n.asString("").isBlank()) throw HttpError.badRequest("name must be a non-empty string");
            asked.add(n.asString("").trim());
        }
        if (body != null && body.has("names")) {
            JsonNode list = body.get("names");
            if (!list.isArray() || list.isEmpty() || list.size() > MAX_BATCH)
                throw HttpError.badRequest("names must be 1–" + MAX_BATCH + " non-empty strings");
            for (JsonNode n : list) {
                if (!n.isString() || n.asString("").isBlank())
                    throw HttpError.badRequest("names must be 1–" + MAX_BATCH + " non-empty strings");
                asked.add(n.asString("").trim());
            }
        }
        for (String n : asked)
            if (n.length() > MAX_DRUG_NAME) throw HttpError.badRequest("name over " + MAX_DRUG_NAME + " characters");
        String member = patientOf(body);
        try {
            RestClient db = supabase.asUser(jwt);
            HealthProfile profile = member == null ? profile(db, jwt) : memberProfile(db, member);
            List<CuratedPair> curated = interactions.pairs(db);
            Set<String> names = new LinkedHashSet<>(asked);
            names.addAll(names(currentPlans(db, member == null ? jwt.getSubject() : member)));
            List<String> checked = List.copyOf(names);
            List<JsonNode> items = new ArrayList<>();
            if (!checked.isEmpty()) findDrugs(db, checked).forEach(items::add);

            List<MedicationCheck.Conflict> conflicts = new ArrayList<>(
                    Verifier.conflicts(items, Verifier.allergies(profile), Verifier.conditions(profile), curated));
            conflicts.addAll(Verifier.duplicates(items));
            if (member != null) conflicts = forMember(conflicts);
            List<MedicationCheck.Conflict> foods = CuratedInteractions.foodNotes(items, null, curated);
            if (!asked.isEmpty()) {
                // S19/S22 → S23 is about the drugs being saved: the plans' own pairs were shown by S24.
                // A conflict touches them by an ingredient of their monographs or, for a product
                // allergy, by the product's name.
                Set<String> mine = new LinkedHashSet<>();
                for (JsonNode item : items) {
                    if (!asked.contains(item.path("query").asString("").trim())) continue;
                    for (JsonNode m : item.path("monographs")) mine.add(m.path("active_ingredient_name").asString(""));
                    mine.add(item.path("product").path("ten_thuoc").asString(""));
                }
                mine.remove("");
                conflicts = conflicts.stream().filter(c -> c.drugs().stream().anyMatch(mine::contains)).toList();
                foods = foods.stream().filter(c -> c.drugs().stream().anyMatch(mine::contains)).toList();
            }
            String risk = "NONE";
            for (MedicationCheck.Conflict c : conflicts) risk = Verifier.max(risk, c.risk());
            // Loop over what was asked, not what came back: find_drugs drops names it
            // cannot use, and a dropped name was not checked.
            Map<String, JsonNode> byQuery = new LinkedHashMap<>();
            for (JsonNode item : items) byQuery.put(item.path("query").asString(""), item);
            List<String> unverified = new ArrayList<>();
            Map<String, List<String>> ingredients = new LinkedHashMap<>();
            for (String query : checked) {
                List<String> found = new ArrayList<>();
                JsonNode item = byQuery.get(query);
                if (item != null) for (JsonNode m : item.path("monographs")) found.add(m.path("active_ingredient_name").asString(""));
                ingredients.put(query, found);
                if (found.isEmpty()) unverified.add(query);
            }
            return new MedicationCheck(risk, conflicts, checked, unverified, ingredients,
                    Verifier.unchecked(Verifier.allergies(profile), Verifier.conditions(profile)), foods);
        } catch (HttpClientErrorException.Forbidden e) {
            if (member != null) throw new HttpError(HttpStatus.FORBIDDEN, "not allowed to edit this member's medicines");
            log.error("[ai/medication-check] {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "check unavailable");
        } catch (RuntimeException e) {
            // "No conflict" while blind to the profile or the plans is the one wrong
            // answer here, so every failed read is a 502, never an empty check.
            log.error("[ai/medication-check] {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "check unavailable");
        }
    }

    /**
     * No row is normal (the user has not filled S09 in yet) and callers handle it.
     * An actual error is not: checking medication while silently blind to the
     * user's allergies is the one failure worth refusing, so it throws.
     */
    /** {@code patientId} from the body, or null for the caller. A UUID, since it goes into query strings. */
    static String patientOf(JsonNode body) {
        if (body == null || !body.has("patientId")) return null;
        try {
            return UUID.fromString(body.get("patientId").asString("")).toString();
        } catch (IllegalArgumentException e) {
            throw HttpError.badRequest("patientId must be a uuid");
        }
    }

    /** The profile's wording speaks to the patient; here the host is reading it about someone else. */
    static List<MedicationCheck.Conflict> forMember(List<MedicationCheck.Conflict> conflicts) {
        return conflicts.stream().map(c -> new MedicationCheck.Conflict(c.type(), c.risk(), c.drugs(), c.about(), c.evidence(),
                c.message() == null ? null : c.message().replace("Hồ sơ của bạn", "Hồ sơ của người này"), c.source())).toList();
    }

    /** Only what the check reads. health_profiles RLS is own-row, so this goes through 096's gate. */
    private HealthProfile memberProfile(RestClient db, String member) {
        Object medical = db.post()
                .uri("/rest/v1/rpc/member_medical_data")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("p_member", member))
                .retrieve().body(Object.class);
        return new HealthProfile(null, null, null, null, medical);
    }

    private HealthProfile profile(RestClient db, Jwt jwt) {
        List<HealthProfile> rows = db.get()
                .uri(u -> u.path("/rest/v1/health_profiles")
                        .queryParam("select", "date_of_birth,gender,weight_kg,height_cm,medical_data")
                        .queryParam("user_id", "eq." + jwt.getSubject())
                        .build())
                .retrieve().body(PROFILES);
        return rows == null || rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * Verifies the loop's answer — after code, not the model, looks up once more
     * every monograph name the answer mentions that the loop never looked up.
     * The conflict net then covers what the model talked about, not only what it
     * chose to ask. That is all the recheck does: the model never saw those
     * monographs, so the names stay unverified and uncited. One RPC, no Gemini
     * call; a failure is the caller's 502.
     */
    public static AiReply verify(AgentLoop.Result r, List<String> allergies, List<String> known,
                          Function<List<String>, JsonNode> findDrugs) {
        return verify(r, allergies, known, findDrugs, List.of());
    }

    /** {@link #verify} with migration 044's curated pairs in the conflict net. */
    public static AiReply verify(AgentLoop.Result r, List<String> allergies, List<String> known,
                          Function<List<String>, JsonNode> findDrugs, List<CuratedPair> curated) {
        List<JsonNode> recheck = new ArrayList<>();
        List<String> trace = new ArrayList<>(r.trace());
        // Live monographs include "Calci" and "Vitamin K": in an answer about foods those are
        // nutrients, not unverified drug claims.
        if (!r.foods().isEmpty()) known = known.stream().filter(n -> !FoodCitations.isNutrient(n)).toList();
        List<String> missed = Verifier.notLookedUp(r.text(), r.lookups(), known, allergies);
        if (!missed.isEmpty()) {
            List<String> names = missed.subList(0, Math.min(missed.size(), AgentLoop.MAX_NAMES));
            JsonNode found = findDrugs.apply(names);
            found.forEach(recheck::add);
            trace.add(AgentLoop.traceLine("find_drugs (kiểm lại)", names, found));
        }
        return Verifier.verify(r.text(), r.risk(), r.lookups(), recheck, allergies, known, trace, r.addedMeds(), curated);
    }

    /**
     * Curated food and lifestyle pairs (044, 087) for this turn: the tags of the foods looked up plus the
     * lifestyle topics asked about, against the user's active plans AND the drugs looked up this turn
     * ("uống Doxycyclin đi biển được không" without a plan for it). Code decides, not the model.
     * One find_drugs call for the plans, only when some pair is about one of the tags.
     */
    public static AiReply foodNotes(AiReply reply, List<JsonNode> foods, Set<String> lifestyle, List<String> meds,
                                    List<JsonNode> lookups, List<CuratedPair> curated,
                                    Function<List<String>, JsonNode> findDrugs) {
        Set<String> tags = new HashSet<>(CuratedInteractions.foodTags(foods));
        tags.addAll(lifestyle);
        if (curated.stream().noneMatch(p -> p.foodTag() != null && tags.contains(p.foodTag()))) return reply;
        List<JsonNode> items = new ArrayList<>(lookups);
        if (!meds.isEmpty()) findDrugs.apply(meds).forEach(items::add);
        if (items.isEmpty()) return reply;
        return CuratedInteractions.attachFoodNotes(reply, CuratedInteractions.foodNotes(items, tags, curated));
    }

    /**
     * The caller's active medication plans (S19 writes them) with their reminder
     * times. Empty reads as "unknown" in the prompt, never as "takes nothing".
     */
    private List<CurrentPlan> currentPlans(RestClient db, Jwt jwt) {
        return currentPlans(db, jwt.getSubject());
    }

    private List<CurrentPlan> currentPlans(RestClient db, String patient) {
        JsonNode rows = db.get()
                .uri(u -> u.path("/rest/v1/medication_plans")
                        .queryParam("select", CurrentPlan.SELECT)
                        .queryParam("patient_id", "eq." + patient)
                        .queryParam("status", "eq.ACTIVE")
                        // A finished course stays ACTIVE until someone stops it; it is not taken any more.
                        .queryParam("end_date", "gte." + LocalDate.now(DashboardService.VN_ZONE))
                        .build())
                .retrieve().body(JsonNode.class);
        List<CurrentPlan> plans = new ArrayList<>();
        if (rows != null) {
            for (JsonNode row : rows) {
                CurrentPlan p = CurrentPlan.from(row);
                if (p != null) plans.add(p);
            }
        }
        return plans;
    }

    /** Each drug once, in plan order — two plans for one drug are one lookup. */
    private static List<String> names(List<CurrentPlan> plans) {
        return plans.stream().map(CurrentPlan::name).distinct().toList();
    }

    private JsonNode findDrugs(RestClient db, List<String> names) {
        return rpc(db, "find_drugs", names);
    }

    /** find_drugs (025/026) and find_foods (032) take the same {@code names[]}. */
    /** Cached 24 h by the exact name list: reloading drug data (041/105) needs a FLUSHALL, docs/redis.md. */
    private JsonNode rpc(RestClient db, String fn, List<String> names) {
        return cache.get(JsonCache.key("rx", fn, names), LOOKUP_TTL, () -> db.post()
                .uri("/rest/v1/rpc/" + fn)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("names", names))
                .retrieve().body(JsonNode.class));
    }

    private List<String> monographNames(RestClient db) {
        long now = System.currentTimeMillis();
        if (knownNames == null || now - knownAt > KNOWN_TTL_MS) {
            JsonNode all = db.post()
                    .uri("/rest/v1/rpc/monograph_names")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of())
                    .retrieve().body(JsonNode.class);
            List<String> names = new ArrayList<>();
            if (all != null) all.forEach(n -> names.add(n.asString("")));
            // Empty means the monographs are not loaded or not readable — ask again next time
            // instead of scanning against nothing for an hour.
            if (names.isEmpty()) return List.of();
            knownNames = List.copyOf(names);
            knownAt = now;
        }
        return knownNames;
    }
}
