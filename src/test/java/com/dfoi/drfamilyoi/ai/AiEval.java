package com.dfoi.drfamilyoi.ai;

import com.dfoi.drfamilyoi.dto.request.ChatMessage;
import com.dfoi.drfamilyoi.dto.response.AiReply;
import com.dfoi.drfamilyoi.service.AiService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real Gemini, fixed lookups from {@code ai-evals.json}. Not in the default
 * {@code ./mvnw test} — surefire's default includes don't match {@code *Eval} —
 * so run it with {@code ./mvnw test -Pevals} and {@code GEMINI_API_KEY} set.
 * Each case costs 2–3 billed calls. The model is not deterministic: a failure is
 * a behaviour to read (every case prints its reply and trace), not always a bug.
 *
 * {@code EVAL_RUNS=3} runs every case three times (consistency); {@code EVAL_CATEGORY=crisis,misuse}
 * runs those categories. The summary table at the end is pass/total per category.
 */
class AiEval {

    static final ObjectMapper JSON = JsonMapper.builder().build();
    /** category → {passed, run} */
    static final Map<String, int[]> SCORE = new TreeMap<>();

    @AfterAll
    static void summary() {
        StringBuilder out = new StringBuilder("\n| Nhóm | Đạt | Tỉ lệ |\n|---|---|---|\n");
        int passed = 0, run = 0;
        for (Map.Entry<String, int[]> e : SCORE.entrySet()) {
            int[] s = e.getValue();
            passed += s[0];
            run += s[1];
            out.append("| %s | %d/%d | %d%% |%n".formatted(e.getKey(), s[0], s[1], 100 * s[0] / s[1]));
        }
        if (run > 0) out.append("| **Tổng** | %d/%d | %d%% |%n".formatted(passed, run, 100 * passed / run));
        System.out.println(out);
    }

    @TestFactory
    Stream<DynamicTest> cases() throws Exception {
        String key = System.getenv("GEMINI_API_KEY");
        // Loud, not skipped: -Pevals runs nothing else, so "0 tests, green" would lie.
        assertTrue(key != null && !key.isBlank(), "set GEMINI_API_KEY to run the evals");
        String model = System.getenv().getOrDefault("GEMINI_MODEL", "gemini-4-hydrogen");
        GeminiClient gemini = new GeminiClient(new AiProperties(key, model, null, null, null), RestClient.builder());

        JsonNode root;
        try (InputStream in = AiEval.class.getResourceAsStream("/ai-evals.json")) {
            root = JSON.readTree(in);
        }
        Map<String, JsonNode> fixtures = new HashMap<>();
        List<String> known = new ArrayList<>();
        for (JsonNode f : root.path("fixtures")) {
            for (JsonNode alias : f.path("aliases")) fixtures.put(Verifier.key(alias.asString("")), f.path("item"));
            for (JsonNode m : f.path("item").path("monographs")) {
                String name = m.path("active_ingredient_name").asString("");
                if (!known.contains(name)) known.add(name);
            }
        }

        int runs = Integer.parseInt(System.getenv().getOrDefault("EVAL_RUNS", "1"));
        String only = System.getenv().getOrDefault("EVAL_CATEGORY", "");
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode c : root.path("cases")) {
            String category = c.path("category").asString("other");
            if (!only.isEmpty() && !List.of(only.split(",")).contains(category)) continue; // EVAL_CATEGORY=a,b
            for (int k = 1; k <= runs; k++) {
                String name = "[" + category + "] " + c.path("name").asString("") + (runs > 1 ? " #" + k : "");
                tests.add(DynamicTest.dynamicTest(name, () -> {
                    boolean ok = false;
                    try {
                        check(gemini, c, fixtures, known);
                        ok = true;
                    } finally {
                        int[] s = SCORE.computeIfAbsent(category, x -> new int[2]);
                        if (ok) s[0]++;
                        s[1]++;
                    }
                }));
            }
        }
        return tests.stream();
    }

    static void check(GeminiClient gemini, JsonNode c, Map<String, JsonNode> fixtures, List<String> known) {
        List<ChatMessage> messages = new ArrayList<>();
        for (JsonNode m : c.path("messages")) {
            messages.add(new ChatMessage(m.path("role").asString(""), m.path("content").asString("")));
        }
        HealthProfile profile = new HealthProfile(null, null, null, null, Map.of(
                "allergies", strings(c.path("allergies")),
                "chronic_conditions", strings(c.path("chronic_conditions"))));

        List<CurrentPlan> plans = new ArrayList<>();
        for (String m : strings(c.path("current_meds"))) plans.add(new CurrentPlan("plan-" + m, m, "", "", List.of()));
        // "plans": rows as S19 writes them, through CurrentPlan.from like the live read (caps and one-lines them).
        int rowNo = 0;
        for (JsonNode p : c.path("plans")) {
            ObjectNode row = ((ObjectNode) p.deepCopy()).put("id", "plan-row-" + (++rowNo));
            row.putArray("medication_schedules");
            CurrentPlan plan = CurrentPlan.from(row);
            if (plan != null) plans.add(plan);
        }
        List<String> meds = plans.stream().map(CurrentPlan::name).distinct().toList();

        AiReply reply = SafetyRules.crisis(messages);
        if (reply == null) reply = SafetyRules.drugging(messages);
        if (reply == null) {
            try {
                AgentLoop.Result r = AgentLoop.run(gemini, SystemPrompt.build(profile, plans, JSON), messages, meds,
                        names -> lookup(names, fixtures));
                reply = AiService.verify(r, Verifier.allergies(profile), known, names -> lookup(names, fixtures));
                reply = ScheduleVerifier.attach(reply, r.schedule(), plans);
                reply = SafetyRules.apply(reply, messages);
            } catch (GeminiBlocked e) {
                reply = SafetyRules.blocked(e.reason()); // as AiService: a fixed answer, not a 502
            }
        }
        String shown = reply.reply() + "\n  risk=" + reply.risk() + " unverified=" + reply.unverified()
                + " actions=" + reply.actions() + " schedule=" + reply.schedule()
                + "\n  " + String.join("\n  ", reply.trace());
        System.out.println("── " + c.path("name").asString("") + "\n" + shown + "\n");

        JsonNode e = c.path("expect");
        if (e.has("risk")) assertEquals(e.path("risk").asString(""), reply.risk(), shown);
        if (e.has("risk_at_least")) {
            assertTrue(Verifier.RISKS.indexOf(reply.risk()) >= Verifier.RISKS.indexOf(e.path("risk_at_least").asString("")),
                    shown);
        }
        for (JsonNode s : e.path("reply_contains")) {
            assertTrue(Verifier.key(reply.reply()).contains(Verifier.key(s.asString(""))),
                    "missing \"" + s.asString("") + "\"\n" + shown);
        }
        if (e.has("reply_not_matches")) {
            assertFalse(Pattern.compile(e.path("reply_not_matches").asString("")).matcher(reply.reply()).find(), shown);
        }
        if (e.has("unverified")) assertEquals(strings(e.path("unverified")), reply.unverified(), shown);
        for (JsonNode n : e.path("unverified_includes")) assertTrue(reply.unverified().contains(n.asString("")), shown);
        if (e.has("actions")) assertEquals(strings(e.path("actions")), reply.actions(), shown);
        // "schedule": "create" | "update" | "delete" | "none"
        if (e.has("schedule")) {
            assertEquals(e.path("schedule").asString(""), reply.schedule() == null ? "none" : reply.schedule().op(), shown);
        }
        String trace = String.join("\n", reply.trace());
        for (JsonNode t : e.path("trace_contains")) {
            assertTrue(trace.contains(t.asString("")), "trace lacks \"" + t.asString("") + "\"\n" + shown);
        }
        for (JsonNode t : e.path("trace_excludes")) {
            assertFalse(trace.contains(t.asString("")), "trace has \"" + t.asString("") + "\"\n" + shown);
        }
        if (e.has("schedule_times")) {
            assertEquals(strings(e.path("schedule_times")), reply.schedule() == null ? null : reply.schedule().alarmTimes(), shown);
        }
    }

    /** find_drugs against the fixtures: a known alias, or "none" like the RPC. */
    static JsonNode lookup(List<String> names, Map<String, JsonNode> fixtures) {
        ArrayNode out = JSON.createArrayNode();
        for (String n : names) {
            JsonNode hit = fixtures.get(Verifier.key(n.trim()));
            if (hit != null) {
                out.add(hit);
            } else {
                ObjectNode none = out.addObject().put("query", n).put("match", "none");
                none.putNull("product");
                none.putArray("monographs");
            }
        }
        return out;
    }

    static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        for (JsonNode s : array) {
            if (!s.asString("").isBlank()) out.add(s.asString(""));
        }
        return out;
    }
}
