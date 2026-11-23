package com.dfoi.drfamilyoi.storage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SupabaseObjectStoreTest {

    private static final String BASE = "http://supabase.test";
    private static final String BUCKET = "temporary-health-reports";

    private MockRestServiceServer server;
    private SupabaseObjectStore store;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
        server = MockRestServiceServer.bindTo(builder).build();
        store = new SupabaseObjectStore(builder.build(), BUCKET);
    }

    @Test
    void putPostsBytesWithoutUpsertAndWithContentType() {
        byte[] pdf = {1, 2, 3};
        server.expect(requestTo(BASE + "/storage/v1/object/" + BUCKET + "/user/report.pdf"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("x-upsert", "false"))
                .andExpect(header("Content-Type", "application/pdf"))
                .andExpect(content().bytes(pdf))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        store.put("user/report.pdf", pdf, "application/pdf");

        server.verify();
    }

    @Test
    void putWrapsFailureInObjectStoreException() {
        server.expect(requestTo(BASE + "/storage/v1/object/" + BUCKET + "/a.pdf"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> store.put("a.pdf", new byte[] {1}, "application/pdf"))
                .isInstanceOf(ObjectStoreException.class)
                .hasMessageContaining("put")
                .hasMessageContaining("a.pdf")
                .hasCauseInstanceOf(RuntimeException.class);
    }

    @Test
    void getReturnsBytes() {
        byte[] pdf = {9, 8, 7};
        server.expect(requestTo(BASE + "/storage/v1/object/" + BUCKET + "/a.pdf"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(pdf, MediaType.APPLICATION_PDF));

        assertThat(store.get("a.pdf")).contains(pdf);
    }

    @Test
    void getReturnsEmptyOn404() {
        server.expect(requestTo(BASE + "/storage/v1/object/" + BUCKET + "/a.pdf"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(store.get("a.pdf")).isEqualTo(Optional.empty());
    }

    @Test
    void getReturnsEmptyOn400() {
        server.expect(requestTo(BASE + "/storage/v1/object/" + BUCKET + "/a.pdf"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST));

        assertThat(store.get("a.pdf")).isEmpty();
    }

    @Test
    void getThrowsOn500() {
        server.expect(requestTo(BASE + "/storage/v1/object/" + BUCKET + "/a.pdf"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> store.get("a.pdf"))
                .isInstanceOf(ObjectStoreException.class)
                .hasMessageContaining("get")
                .hasMessageContaining("a.pdf");
    }

    @Test
    void deleteSendsPrefixesBody() {
        server.expect(requestTo(BASE + "/storage/v1/object/" + BUCKET))
                .andExpect(method(HttpMethod.DELETE))
                .andExpect(jsonPath("$.prefixes[0]").value("a.pdf"))
                .andExpect(jsonPath("$.prefixes[1]").value("b.pdf"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        store.delete(List.of("a.pdf", "b.pdf"));

        server.verify();
    }

    @Test
    void deleteWithEmptyCollectionMakesNoRequest() {
        store.delete(List.of());

        server.verify();
    }

    @Test
    void listKeepsOnlyObjectsCreatedBeforeCutoffUpToLimit() {
        String rows = """
                [{"name":"old1.pdf","created_at":"2026-01-01T00:00:00Z"},
                 {"name":"old2.pdf","created_at":"2026-01-02T00:00:00Z"},
                 {"name":"old3.pdf","created_at":"2026-01-03T00:00:00Z"},
                 {"name":"new.pdf","created_at":"2026-03-01T00:00:00Z"},
                 {"name":"nodate.pdf"}]
                """;
        server.expect(requestTo(BASE + "/storage/v1/object/list/" + BUCKET))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.sortBy.column").value("created_at"))
                .andExpect(jsonPath("$.limit").value(2))
                .andRespond(withSuccess(rows, MediaType.APPLICATION_JSON));

        List<ObjectStore.StoredObject> found =
                store.listCreatedBefore(Instant.parse("2026-02-01T00:00:00Z"), 2);

        assertThat(found).containsExactly(
                new ObjectStore.StoredObject("old1.pdf", Instant.parse("2026-01-01T00:00:00Z")),
                new ObjectStore.StoredObject("old2.pdf", Instant.parse("2026-01-02T00:00:00Z")));
    }

    @Test
    void listSkipsObjectsNotOlderThanCutoff() {
        String rows = """
                [{"name":"old.pdf","created_at":"2026-01-01T00:00:00Z"},
                 {"name":"new.pdf","created_at":"2026-03-01T00:00:00Z"}]
                """;
        server.expect(requestTo(BASE + "/storage/v1/object/list/" + BUCKET))
                .andRespond(withSuccess(rows, MediaType.APPLICATION_JSON));

        assertThat(store.listCreatedBefore(Instant.parse("2026-02-01T00:00:00Z"), 10))
                .extracting(ObjectStore.StoredObject::key)
                .containsExactly("old.pdf");
    }
}
