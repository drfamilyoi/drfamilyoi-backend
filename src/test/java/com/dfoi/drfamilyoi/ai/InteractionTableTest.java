package com.dfoi.drfamilyoi.ai;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** {@code drug_interactions} (044): read once an hour, and a missing table is not an outage. */
class InteractionTableTest {

    static final String URL = "https://example.supabase.co/rest/v1/drug_interactions";
    static final String ROW = """
            [{"id": "x", "drugs_a": ["Warfarin"], "drugs_b": ["Aspirin"], "food_tag": null, "severity": "HIGH",
              "effect": "e", "advice": "a", "source": "s", "reviewed_at": null}]
            """;

    @Test
    void readsOnceThenServesFromMemory() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://example.supabase.co");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(once(), requestTo(startsWith(URL))).andRespond(withSuccess(ROW, MediaType.APPLICATION_JSON));
        RestClient db = builder.build();
        InteractionTable table = new InteractionTable();

        assertEquals(1, table.pairs(db).size());
        assertEquals("HIGH", table.pairs(db).get(0).severity());
        server.verify();
    }

    @Test
    void anEmptyTableIsNotAskedOnEveryRequest() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://example.supabase.co");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(once(), requestTo(startsWith(URL))).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        RestClient db = builder.build();
        InteractionTable table = new InteractionTable();

        assertEquals(List.of(), table.pairs(db));
        assertEquals(List.of(), table.pairs(db));   // within RETRY_MS: no second request
        server.verify();
    }

    @Test
    void beforeMigration044TheCheckGoesOnWithoutCuratedPairs() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://example.supabase.co");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(once(), requestTo(startsWith(URL))).andRespond(withStatus(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\": \"42P01\", \"message\": \"relation \\\"public.drug_interactions\\\" does not exist\"}"));
        InteractionTable table = new InteractionTable();

        assertEquals(List.of(), table.pairs(builder.build()));
        assertEquals(List.of(), table.pairs(builder.build()));   // one failing request, one log line, not one per check
        server.verify();
    }
}
