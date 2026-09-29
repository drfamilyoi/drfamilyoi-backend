package com.dfoi.drfamilyoi.repository;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.*;

@Repository
public class DashboardRepository {

    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS =
            new ParameterizedTypeReference<>() {};

    private final SupabaseClients supabase;

    public DashboardRepository(SupabaseClients supabaseClients) {
        this.supabase = supabaseClients;
    }

    public Map<String, Object> loadRawStats(String adminId) {
        //  Ko dùng JsonNode nữa — deserialize thẳng thành Map
        // Jackson tự xử lý kiểu dữ liệu, không cần iterate thủ công
        ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
                new ParameterizedTypeReference<>() {};
        Map<String, Object> result = supabase.asAdmin().post()
                .uri("/rest/v1/rpc/get_dashboard_stats")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("p_admin", adminId))
                .retrieve()
                .body(MAP_TYPE);
        return result != null ? result : Collections.emptyMap();
    }

    public long count(String table, Map<String, String> filters) {
        var resp = supabase.asAdmin().head()
                .uri(u -> {
                    u.path("/rest/v1/" + table)
                            .queryParam("select","id");
                    filters.forEach(u::queryParam);
                    return u.build();
                })
                .header("Prefer", "count=exact")
                .retrieve()
                .toBodilessEntity();

        return parseCount(resp.getHeaders().getFirst("Content-Range"));
    }

    public BigDecimal callDecimalRpc(String func) {
        JsonNode result = supabase.asAdmin().post()
                .uri("/rest/v1/rpc/" + func)
                .contentType(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class);

        if (result == null || result.isNull()) return BigDecimal.ZERO;
        return result.decimalValue();
    }

    public long callLongRpc(String func) {
        JsonNode result = supabase.asAdmin().post()
                .uri("/rest/v1/rpc/" + func)
                .contentType(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class);

        if (result == null || result.isNull()) return 0;
        return result.longValue();
    }

    public List<Map<String, Object>> revenueLast7Days() {
        List<Map<String, Object>> rows = supabase.asAdmin().post()
                .uri("/rest/v1/rpc/get_revenue_last_7_days")
                .contentType(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(ROWS);

        return rows != null ? rows : Collections.emptyList();
    }

    public static long parseCount(String contentRange) {
        if (contentRange == null || contentRange.isEmpty()) return 0;
        int slash = contentRange.trim().lastIndexOf('/');
        if (slash < 0) return 0;
        String sub = contentRange.substring(slash + 1).trim();
        if (sub.equals("*") || sub.isBlank()) return 0;
        try {
            return Long.parseLong(sub);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}