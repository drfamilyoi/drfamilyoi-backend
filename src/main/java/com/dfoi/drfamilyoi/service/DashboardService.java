package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.dto.response.DashboardStatsResponse;
import com.dfoi.drfamilyoi.repository.DashboardRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/**
 * Không có lời gọi Supabase nào ở đây.
 * Chỉ gọi repository → nhận số → tính % → trả DashboardStats.
 */
@Service
public class DashboardService {

    private final DashboardRepository repository;

    public DashboardService(DashboardRepository repository) {
        this.repository = repository;
    }

    public DashboardStatsResponse getStats() {
        // --- Lấy raw data từ Repository ---
        long activeUsers         = repository.callLongRpc("monthly_active_users");
        long newUsersThisMonth   = repository.callLongRpc("get_new_users_this_month");
        long newUsersLastMonth   = repository.callLongRpc("get_new_users_last_month");

        BigDecimal gmvCurrent    = repository.callDecimalRpc("get_gmv_current_month");
        BigDecimal gmvLast       = repository.callDecimalRpc("get_gmv_last_month");

        long verifiedPharmacists = repository.count("pharmacist_applications",
                Map.of("status", "eq.APPROVED"));
        long unresolvedReports = repository.count("reports",
                Map.of("status", "eq.PENDING"));
        long pendingApps         = repository.count("pharmacist_applications",
                Map.of("status", "eq.PENDING"));
        long pendingWithdraws    = repository.count("withdraw_requests",
                Map.of("status", "eq.PENDING"));

        BigDecimal pendingAmount = repository.callDecimalRpc("get_pending_withdraw_amount");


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

    // ------------------------------------------------------------------ //
    //  Tính % tăng/giảm — null khi không có cơ sở so sánh (prev = 0)    //
    // ------------------------------------------------------------------ //

    static Double growthPct(long current, long previous) {
        if (previous == 0) return current == 0 ? 0.0 : null;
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
}