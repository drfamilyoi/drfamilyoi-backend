package com.dfoi.drfamilyoi.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public record DashboardStatsResponse(

        // -- thong tin hien thi cac number

        @JsonProperty("active_users")
        long activeUsers,

        @JsonProperty("active_users_growth_pct")
        Double activeUsersGrowthPct,

        @JsonProperty("verified_pharmacists")
        long verifiedPharmacists,

        @JsonProperty("gmv_current_month")
        BigDecimal gmvCurrentMonth,

        @JsonProperty("gmv_growth_pct")
        Double  gmvGrowthPct,

        @JsonProperty("unresolved_reports")
        long unresolvedReports,

        //-- phan cong viec uu tien

        @JsonProperty("pending_pharmacists_app")
        long pendingPharmacistsApp,

        @JsonProperty("pending_withdraw_requests")
        long pendingWithdrawRequests,

        @JsonProperty("pending_withdraw_amount")
        BigDecimal pendingWithdrawAmount,

        // -- chart

        @JsonProperty("revenue_last_7_days")
        List<Map<String, Object>> revenueLast7Days

)
{
}