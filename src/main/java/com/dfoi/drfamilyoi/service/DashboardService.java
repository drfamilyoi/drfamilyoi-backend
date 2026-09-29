package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.dto.response.DashboardStatsResponse;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.repository.DashboardRepository;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;


import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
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

    public DashboardStatsResponse getStats(String adminId) {

        Map<String, Object> raw;
        try{
            raw = repository.loadRawStats(adminId);
        }catch(PostgrestException e){
            throw new HttpError(classifyError(e.getMessage()), e.getMessage());
        }

        // --- Lấy raw data từ Repository ---
        long activeUsers         = repository.callLongRpc("monthly_active_users");
        long newUsersThisMonth   = longOf(raw, "new_users_this_month");
        long newUsersLastMonth   = longOf(raw,"new_users_last_month");

        BigDecimal gmvCurrent    = decimalOf(raw,"gmv_current");
        BigDecimal gmvLast       = decimalOf(raw,"gmv_last");

        long verifiedPharmacists = longOf(raw,"verified_pharmacists");
        long unresolvedReports = longOf(raw,"unresolved_reports");
        long pendingApps         = longOf(raw,"pending_apps");
        long pendingWithdraws    = longOf(raw,"pending_withdraws");

        BigDecimal pendingAmount = decimalOf(raw,"pending_amount");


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

    static HttpStatus classifyError(String message) {
        if (message != null && message.contains("not an admin")) return HttpStatus.FORBIDDEN;
        return HttpStatus.BAD_GATEWAY;
    }


    //  Tính % tăng/giảm — null khi không có cơ sở so sánh (prev = 0)    //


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

    private static long longOf(Map<String, Object> map,  String key) {
        Object v =  map.get(key);
        if(v instanceof Number n){return n.longValue();}
        return 0;
    }

    private static BigDecimal decimalOf(Map<String, Object> map, String key) {
        Object v =  map.get(key);
        if(v instanceof BigDecimal bd){return bd;}
        if(v instanceof Number n){return BigDecimal.valueOf(n.doubleValue());}

        return BigDecimal.ZERO;

    }
}