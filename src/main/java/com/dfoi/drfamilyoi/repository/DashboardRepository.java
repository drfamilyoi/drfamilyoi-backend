package com.dfoi.drfamilyoi.repository;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.*;

@Repository
public class DashboardRepository {

    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS =
            new ParameterizedTypeReference<>() {};
    
    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE =
            new ParameterizedTypeReference<>() {};

    private final SupabaseClients supabase;

    public DashboardRepository(SupabaseClients supabaseClients) {
        this.supabase = supabaseClients;
    }

    // Không nhận adminId nữa, đổi HTTP request thành GET thay vì POST (vì SQL Function không còn tham số)
    public Map<String, Object> loadRawStats() {
        Map<String, Object> result = supabase.asAdmin().get() // Dùng GET cho RPC không tham số
                .uri("/rest/v1/rpc/get_dashboard_stats")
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
        Object result = supabase.asAdmin().get()
                .uri("/rest/v1/rpc/" + func)
                .retrieve()
                .body(Object.class);

        if (result instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        return BigDecimal.ZERO;
    }

    public long callLongRpc(String func) {
        Object result = supabase.asAdmin().get()
                .uri("/rest/v1/rpc/" + func)
                .retrieve()
                .body(Object.class);

        if (result instanceof Number n) return n.longValue();
        return 0L;
    }

    public List<Map<String, Object>> revenueLast7Days() {
        List<Map<String, Object>> rows = supabase.asAdmin().get() // Các function không biến số nên chuyển sang GET
                .uri("/rest/v1/rpc/get_revenue_last_7_days")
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
