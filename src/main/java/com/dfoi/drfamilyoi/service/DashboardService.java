package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.dto.response.DashboardStatsResponse;
import com.dfoi.drfamilyoi.repository.DashboardRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

@Service
public class DashboardService {

    private final DashboardRepository repository;

    public DashboardService(DashboardRepository repository) {
        this.repository = repository;
    }

    // KHÔNG cần nhận tham số adminId nữa
    public DashboardStatsResponse getStats() {

        // Gọi thẳng Repository, không cần bắt PostgrestException (vì đã check JWT rồi)
        Map<String, Object> raw = repository.loadRawStats();

        long activeUsers         = repository.callLongRpc("monthly_active_users");
        long newUsersThisMonth   = longOf(raw, "new_users_this_month");
        long newUsersLastMonth   = longOf(raw, "new_users_last_month");

        BigDecimal gmvCurrent    = decimalOf(raw, "gmv_current_month");
        BigDecimal gmvLast       = decimalOf(raw, "gmv_last_month");

        long verifiedPharmacists = longOf(raw, "verified_pharmacists");
        long unresolvedReports   = longOf(raw, "unresolved_complaints");
        long pendingApps         = longOf(raw, "pending_pharmacist_apps");
        long pendingWithdraws    = longOf(raw, "pending_withdraw_requests");

        BigDecimal pendingAmount = decimalOf(raw, "pending_withdraw_amount");

        return new DashboardStatsResponse(
                activeUsers,
                growthPct(newUsersThisMonth, newUsersLastMonth),
                verifiedPharmacists,
                gmvCurrent,
                growthPct(gmvCurrent, gmvLast),
                unresolvedReports,
                pendingApps,
                pendingWithdraws,
                pendingAmount,
                repository.revenueLast7Days()
        );
    }

    static Double growthPct(long current, long previous) {
        if (previous == 0) return current == 0 ? 0.0 : 100.0;
        return round1((double) (current - previous) / previous * 100.0);
    }

    static Double growthPct(BigDecimal current, BigDecimal previous) {
        if (previous == null || previous.compareTo(BigDecimal.ZERO) == 0) {
            return (current == null || current.compareTo(BigDecimal.ZERO) == 0) ? 0.0 : null;
        }
        return round1(
                current.subtract(previous)
                        .divide(previous, 6, RoundingMode.HALF_UP)
                        .multiply(BigDecimal.valueOf(100))
                        .doubleValue()
        );
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static long longOf(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (v instanceof Number n) { return n.longValue(); }
        return 0;
    }

    private static BigDecimal decimalOf(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (v instanceof BigDecimal bd) { return bd; }
        if (v instanceof Number n) { return BigDecimal.valueOf(n.doubleValue()); }
        return BigDecimal.ZERO;
    }
}
