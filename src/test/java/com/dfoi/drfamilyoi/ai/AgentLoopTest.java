package com.dfoi.drfamilyoi.ai;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
            super(new AiProperties("test-key", "test-model"), RestClient.builder());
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
        assertEquals(List.of(List.of("find_drugs"), List.of("find_drugs", "answer")), gemini.allowed);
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
        assertEquals(List.of(List.of("find_drugs"), List.of("find_drugs", "answer"), List.of("answer")), gemini.allowed);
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
    void unknownRiskReadsAsCaution() {
        JsonNode odd = call("answer", "{\"text\": \"x\", \"risk\": \"MAYBE\"}");
        assertEquals("CAUTION",
                AgentLoop.run(new ScriptedGemini(FIND, odd), "sys", ASK, List.of(), new FakeLookup()).risk());
    }
}
