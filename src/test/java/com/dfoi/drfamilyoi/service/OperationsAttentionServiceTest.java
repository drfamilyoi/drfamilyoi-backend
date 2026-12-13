package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;

class OperationsAttentionServiceTest {
    private static final String DB = "https://example.supabase.co";
    private final JsonMapper json = JsonMapper.builder().build();
    private MockRestServiceServer db;
    private OperationsAttentionService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder client = RestClient.builder();
        db = MockRestServiceServer.bindTo(client).ignoreExpectOrder(true).build();
        var supabase = new SupabaseClients(new SupabaseProperties(DB, "sb_publishable_test", "sb_secret_test"),
                client, json);
        var clock = Clock.fixed(Instant.parse("2026-11-30T17:05:00Z"), DashboardService.VN_ZONE);
        service = new OperationsAttentionService(supabase, clock, Runnable::run);
    }

    @Test
    void usesExactTotalsAndMergesOldestOverdueAcrossSourcesBeforeTakingFour() {
        expect("pharmacist_applications", 0, 4, List.of(
                Map.of("id", "app", "created_at", "2026-11-28T23:00:00Z")), 1L);
        expect("pharmacist_credentials", 0, 4, List.of(
                Map.of("id", "cert", "user_id", "user", "expires_on", "2026-11-25")), 1L);
        expect("reports", 0, 4, List.of(
                Map.of("id", "report", "created_at", "2026-11-30T04:00:00Z")), 1L);
        expect("commercial_drugs", 0, 4, drugs(0, 4), 500L);

        Map<String, Object> result = service.getAttention("ALL", null);

        assertThat(result.get("totals")).isEqualTo(Map.of("PHARMACISTS", 2L, "REPORTS", 1L, "DRUGS", 500L, "ALL", 503L));
        assertThat(result.get("today")).isEqualTo("2026-12-01");
        assertThat(tasks(result)).extracting(OperationsAttentionService.Task::id)
                .containsExactly("cert", "drug-000", "drug-001", "drug-002");
        assertThat(tasks(result).getFirst().targetId()).isEqualTo("user");
        db.verify();
    }

    @Test
    void requestsAnotherBatchWhenPostgrestCapsRowsAndKeepsAbsoluteCount() {
        expect("pharmacist_applications", 0, 1, List.of(), 0L);
        expect("pharmacist_credentials", 0, 1, List.of(), 0L);
        expect("reports", 0, 1, List.of(), 0L);
        expect("commercial_drugs", 0, 24, drugs(0, 16), 500L);
        expect("commercial_drugs", 16, 8, drugs(16, 24), null);

        Map<String, Object> result = service.getAttention("DRUGS", 2);

        assertThat(result.get("totals")).isEqualTo(Map.of("PHARMACISTS", 0L, "REPORTS", 0L, "DRUGS", 500L, "ALL", 500L));
        assertThat(tasks(result)).extracting(OperationsAttentionService.Task::id)
                .containsExactlyElementsOf(IntStream.range(12, 24).mapToObj(i -> "drug-%03d".formatted(i)).toList());
        db.verify();
    }

    @Test
    void failedGroupHasUnknownTotalWhileOtherGroupsStillLoad() {
        expect("pharmacist_applications", 0, 4, List.of(), 0L);
        db.expect(requestTo(org.hamcrest.Matchers.startsWith(DB + "/rest/v1/pharmacist_credentials?")))
                .andRespond(withServerError());
        expect("reports", 0, 4, List.of(), 0L);
        expect("commercial_drugs", 0, 4, drugs(0, 4), 4L);

        Map<String, Object> result = service.getAttention("ALL", null);

        assertThat(((Map<?, ?>) result.get("totals")).get("PHARMACISTS")).isNull();
        assertThat(((Map<?, ?>) result.get("totals")).get("ALL")).isNull();
        assertThat(((Map<?, ?>) result.get("availableTotals")).get("ALL")).isEqualTo(4L);
        assertThat(result.get("failedSources")).isEqualTo(List.of("CREDENTIAL"));
        assertThat(tasks(result)).hasSize(4);
        db.verify();
    }

    @SuppressWarnings("unchecked")
    private static List<OperationsAttentionService.Task> tasks(Map<String, Object> result) {
        return (List<OperationsAttentionService.Task>) result.get("items");
    }

    private static List<Map<String, String>> drugs(int from, int to) {
        return IntStream.range(from, to).mapToObj(i -> Map.of(
                "id", "drug-%03d".formatted(i), "ten_thuoc", "Thuốc thử", "ngay_het_han_so_dang_ky", "2026-11-26")).toList();
    }

    private void expect(String table, int offset, int limit, List<Map<String, String>> rows, Long count) {
        var expectation = db.expect(requestTo(org.hamcrest.Matchers.startsWith(DB + "/rest/v1/" + table + "?")))
                .andExpect(method(HttpMethod.GET)).andExpect(queryParam("offset", String.valueOf(offset)))
                .andExpect(queryParam("limit", String.valueOf(limit)));
        var response = withSuccess(json.writeValueAsString(rows), MediaType.APPLICATION_JSON);
        if (count != null) {
            expectation.andExpect(header("Prefer", "count=exact"));
            response.header("Content-Range", rows.isEmpty() ? "*/" + count : "0-" + (rows.size() - 1) + "/" + count);
        }
        expectation.andRespond(response);
    }
}
