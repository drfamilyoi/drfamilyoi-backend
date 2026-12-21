package com.dfoi.drfamilyoi.ai;


import com.dfoi.drfamilyoi.dto.request.ChatMessage;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The controlling half of the harness, driven by a Gemini that plays back a script. */
class AgentLoopTest {

    static final ObjectMapper JSON = JsonMapper.builder().build();
    static final List<ChatMessage> ASK = List.of(new ChatMessage("user", "Amoxicillin có dùng được không?"));
    static final JsonNode AMOX = JSON.readTree("""
            [{"query": "Amoxicillin", "match": "ingredient", "product": null,
              "monographs": [{"id": "m-amox", "active_ingredient_name": "Amoxicilin"}]}]
            """);

    static JsonNode call(String name, String args) {
        return JSON.readTree("""
                {"role": "model", "parts": [
                  {"functionCall": {"name": "%s", "args": %s}, "thoughtSignature": "sig-%s"}]}
                """.formatted(name, args, name));
    }

    static final JsonNode FIND = call("find_drugs", "{\"names\": [\"Amoxicillin\"]}");
    static final JsonNode ANSWER = call("answer", "{\"text\": \"Mình tra được Amoxicilin.\", \"risk\": \"CAUTION\"}");

    /** Plays back a script and remembers what each call was allowed and sent. */
    static class ScriptedGemini extends GeminiClient {
        final List<JsonNode> script;
        final List<List<String>> allowed = new ArrayList<>();
        final List<List<JsonNode>> sent = new ArrayList<>();

        ScriptedGemini(JsonNode... script) {
            super(new AiProperties("test-key", "test-model", null, null, null), RestClient.builder());
            this.script = new ArrayList<>(List.of(script));
        }

        @Override
        public JsonNode generate(String system, List<JsonNode> contents, JsonNode tools, List<String> allowed) {
            this.allowed.add(allowed);
            this.sent.add(List.copyOf(contents));
            return script.remove(0);
        }
    }

    /** The RPC, remembering every names list it was asked for. */
    static class FakeLookup implements Function<List<String>, JsonNode> {
        final List<List<String>> asked = new ArrayList<>();

        @Override
        public JsonNode apply(List<String> names) {
            asked.add(names);
            return AMOX;
        }
    }

    @Test
    void looksUpFirstThenAnswers() {
        ScriptedGemini gemini = new ScriptedGemini(FIND, ANSWER);
        FakeLookup lookup = new FakeLookup();

        AgentLoop.Result r = AgentLoop.run(gemini, "sys", ASK, List.of(), lookup);

        assertEquals("Mình tra được Amoxicilin.", r.text());
        assertEquals("CAUTION", r.risk());
        assertEquals(List.of(List.of("Amoxicillin")), lookup.asked);
        assertEquals(1, r.lookups().size());
        assertEquals(List.of("find_drugs [\"Amoxicillin\"] → Amoxicilin"), r.trace());
        assertEquals(List.of(List.of("find_drugs"), List.of("find_drugs", "find_foods", "find_lifestyle", "answer")), gemini.allowed);
    }

    @Test
    void codeAddsCurrentMedsToTheFirstLookup() {
        FakeLookup lookup = new FakeLookup();
        AgentLoop.run(new ScriptedGemini(FIND, ANSWER), "sys", ASK, List.of("Warfarin"), lookup);
        assertEquals(List.of(List.of("Amoxicillin", "Warfarin")), lookup.asked);
    }

    @Test
    void modelTurnGoesBackVerbatimAndTheLookupAsAUserTurn() {
        ScriptedGemini gemini = new ScriptedGemini(FIND, ANSWER);
        AgentLoop.run(gemini, "sys", ASK, List.of(), new FakeLookup());

        List<JsonNode> second = gemini.sent.get(1);
        assertEquals(3, second.size());
        assertSame(FIND, second.get(1));   // thoughtSignature and all
        assertEquals("user", second.get(2).path("role").asString(""));
        JsonNode response = second.get(2).path("parts").path(0).path("functionResponse");
        assertEquals("find_drugs", response.path("name").asString(""));
        assertEquals(AMOX, response.path("response").path("result"));
    }

    @Test
    void lastCallCanOnlyAnswer() {
        ScriptedGemini gemini = new ScriptedGemini(FIND, FIND, ANSWER);
        FakeLookup lookup = new FakeLookup();
        AgentLoop.run(gemini, "sys", ASK, List.of(), lookup);
        assertEquals(List.of(List.of("find_drugs"), List.of("find_drugs", "find_foods", "find_lifestyle", "answer"), List.of("answer")),
                gemini.allowed);
        assertEquals(2, lookup.asked.size());
    }

    @Test
    void emptyLookupSkipsTheRpc() {
        FakeLookup lookup = new FakeLookup();
        AgentLoop.Result r = AgentLoop.run(new ScriptedGemini(call("find_drugs", "{\"names\": []}"), ANSWER),
                "sys", List.of(new ChatMessage("user", "Cảm ơn em")), List.of(), lookup);
        assertTrue(lookup.asked.isEmpty());
        assertEquals(List.of("find_drugs [] → ∅"), r.trace());
    }

    @Test
    void noFunctionCallIsAFailure() {
        JsonNode chat = JSON.readTree("{\"role\": \"model\", \"parts\": [{\"text\": \"Chào bạn\"}]}");
        assertThrows(IllegalStateException.class,
                () -> AgentLoop.run(new ScriptedGemini(chat), "sys", ASK, List.of(), new FakeLookup()));
    }

    @Test
    void answerWithoutTextIsAFailure() {
        JsonNode blank = call("answer", "{\"text\": \"  \", \"risk\": \"NONE\"}");
        assertThrows(IllegalStateException.class,
                () -> AgentLoop.run(new ScriptedGemini(FIND, blank), "sys", ASK, List.of(), new FakeLookup()));
    }

    @Test
    void answeringBeforeAnyLookupIsRefused() {
        ScriptedGemini gemini = new ScriptedGemini(ANSWER, ANSWER);
        assertThrows(IllegalStateException.class,
                () -> AgentLoop.run(gemini, "sys", ASK, List.of(), new FakeLookup()));
        assertEquals(1, gemini.allowed.size());
    }

    @Test
    void lookingUpOnTheLastCallIsRefused() {
        FakeLookup lookup = new FakeLookup();
        assertThrows(IllegalStateException.class,
                () -> AgentLoop.run(new ScriptedGemini(FIND, FIND, FIND), "sys", ASK, List.of(), lookup));
        assertEquals(2, lookup.asked.size());
    }

    @Test
    void oneLookupTakesAtMostTenNames() {
        FakeLookup lookup = new FakeLookup();
        String twelve = IntStream.rangeClosed(1, 12).mapToObj(i -> "\"Thuoc" + i + "\"").collect(Collectors.joining(","));
        AgentLoop.run(new ScriptedGemini(call("find_drugs", "{\"names\": [" + twelve + "]}"), ANSWER),
                "sys", ASK, List.of("Warfarin"), lookup);
        List<String> asked = lookup.asked.get(0);
        assertEquals(11, asked.size());
        assertEquals("Thuoc10", asked.get(9));
        assertEquals("Warfarin", asked.get(10));   // current meds are code's, not the model's — never cut
    }

    @Test
    void namesThatAreNotAListAreAFailure() {
        JsonNode bad = call("find_drugs", "{\"names\": \"Amoxicillin\"}");
        assertThrows(IllegalStateException.class,
                () -> AgentLoop.run(new ScriptedGemini(bad, ANSWER), "sys", ASK, List.of(), new FakeLookup()));
        JsonNode nul = call("find_drugs", "{\"names\": null}");
        assertThrows(IllegalStateException.class,
                () -> AgentLoop.run(new ScriptedGemini(nul, ANSWER), "sys", ASK, List.of(), new FakeLookup()));
    }

    @Test
    void missingNamesIsAnEmptyLookup() {
        // A greeting ("cảm ơn") can come back without the argument at all.
        FakeLookup lookup = new FakeLookup();
        AgentLoop.Result r = AgentLoop.run(new ScriptedGemini(call("find_drugs", "{}"), ANSWER),
                "sys", List.of(new ChatMessage("user", "Cảm ơn em")), List.of(), lookup);
        assertTrue(lookup.asked.isEmpty());
        assertEquals(List.of("find_drugs [] → ∅"), r.trace());
    }

    @Test
    void reportsTheCurrentMedsTheModelDidNotAskFor() {
        AgentLoop.Result r = AgentLoop.run(new ScriptedGemini(FIND, ANSWER), "sys", ASK,
                List.of("Warfarin", "Amoxicillin"), new FakeLookup());
        assertEquals(List.of("Warfarin"), r.addedMeds());
    }

    @Test
    void riskIsReadCaseInsensitively() {
        JsonNode lower = call("answer", "{\"text\": \"x\", \"risk\": \"high\"}");
        assertEquals("HIGH",
                AgentLoop.run(new ScriptedGemini(FIND, lower), "sys", ASK, List.of(), new FakeLookup()).risk());
    }

    @Test
    void unknownRiskReadsAsCaution() {
        JsonNode odd = call("answer", "{\"text\": \"x\", \"risk\": \"MAYBE\"}");
        assertEquals("CAUTION",
                AgentLoop.run(new ScriptedGemini(FIND, odd), "sys", ASK, List.of(), new FakeLookup()).risk());
    }

    @Test
    void theAnswersScheduleDraftComesBackUnchecked() {
        JsonNode answer = call("answer", """
                {"text": "Mình đã soạn sẵn lịch.", "risk": "NONE",
                 "schedule": {"op": "create", "name": "Amoxicillin", "alarm_times": ["08:00"]}}
                """);
        AgentLoop.Result r = AgentLoop.run(new ScriptedGemini(FIND, answer), "sys", ASK, List.of(), new FakeLookup());
        assertEquals("create", r.schedule().path("op").asString(""));
        assertEquals(null, AgentLoop.run(new ScriptedGemini(FIND, ANSWER), "sys", ASK, List.of(), new FakeLookup())
                .schedule());
    }

    @Test
    void foodsAreLookedUpFromTheSecondCallAndKeptApartFromDrugs() {
        JsonNode findFoods = call("find_foods", "{\"names\": [\"chuối\"]}");
        JsonNode banana = JSON.readTree("""
                [{"query": "chuối", "match": "food", "food": {"code": "6001", "name_vi": "Chuối tiêu",
                  "citation": "Viện Dinh dưỡng Quốc gia — Chuối tiêu (mã 6001)"}}]
                """);
        List<List<String>> askedFoods = new ArrayList<>();
        AgentLoop.Result r = AgentLoop.run(new ScriptedGemini(FIND, findFoods, ANSWER), "sys", ASK, List.of(),
                new FakeLookup(), names -> {
                    askedFoods.add(names);
                    return banana;
                });
        assertEquals(List.of(List.of("chuối")), askedFoods);
        assertEquals(1, r.foods().size());
        assertEquals(1, r.lookups().size());   // AMOX only: foods never reach the drug net
        assertEquals("find_foods [\"chuối\"] → Chuối tiêu", r.trace().get(1));
    }

    @Test
    void lifestyleTopicsBecomeTags() {
        JsonNode findLifestyle = call("find_lifestyle", "{\"topics\":[\"NANG\",\"BOGUS\"]}");
        AgentLoop.Result r = AgentLoop.run(new ScriptedGemini(FIND, findLifestyle, ANSWER), "sys", ASK, List.of(),
                new FakeLookup());
        assertEquals(List.of("nang"), r.lifestyle());
        assertTrue(r.trace().stream().anyMatch(t -> t.startsWith("find_lifestyle")));
    }

    @Test
    void lifestyleIsNotAllowedOnTheFirstCall() {
        assertFalse(AgentLoop.allowed(1).contains("find_lifestyle"));
        assertTrue(AgentLoop.allowed(2).contains("find_lifestyle"));
    }
}
