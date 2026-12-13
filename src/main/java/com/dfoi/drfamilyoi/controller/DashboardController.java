package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.DashboardService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.service.OperationsAttentionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@Tag(name = "Dashboard", description = "Thống kê tổng quan dành cho Admin")
@RestController
public class DashboardController {

    private final DashboardService service;
    private final PharmacistService pharmacists;

    private final OperationsAttentionService operationsAttention;

    public DashboardController(DashboardService service, PharmacistService pharmacists,
                               OperationsAttentionService operationsAttention) {
        this.service = service;
        this.pharmacists = pharmacists;
        this.operationsAttention = operationsAttention;
    }

    @Operation(
        summary = "Lấy toàn bộ dữ liệu tổng hợp Dashboard của Admin (tháng này so với tháng trước)",
        description = "Chỉ ADMIN mới gọi được. Trả về cards, dailySeries, paymentMethods, sessionsByWeekday, needsAttention.",
        security = @SecurityRequirement(name = "bearerAuth"),
        responses = {
            @ApiResponse(responseCode = "200", description = "Thành công"),
            @ApiResponse(responseCode = "403", description = "Không phải ADMIN"),
            @ApiResponse(responseCode = "401", description = "Thiếu hoặc sai JWT token")
        }
    )
    @GetMapping("/admin/dashboard")
    public Map<String, Object> getDashboard(@AuthenticationPrincipal Jwt jwt) {
        checkAdminRole(jwt);
        return service.getDashboard();
    }

    @Operation(
        summary = "Thống kê phiên tư vấn theo kỳ (day=30 ngày, week=12 tuần, month=12 tháng, year=5 năm)",
        description = "Chỉ ADMIN mới gọi được. Nhóm theo created_at giờ VN và consultation_sessions.status.",
        security = @SecurityRequirement(name = "bearerAuth"),
        responses = {
            @ApiResponse(responseCode = "200", description = "Thành công"),
            @ApiResponse(responseCode = "400", description = "granularity hoặc anchor không hợp lệ"),
            @ApiResponse(responseCode = "403", description = "Không phải ADMIN"),
            @ApiResponse(responseCode = "401", description = "Thiếu hoặc sai JWT token")
        }
    )
    @GetMapping("/admin/dashboard/sessions")
    public Map<String, Object> getSessionsStats(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String granularity,
            @RequestParam(required = false) String anchor) {
        checkAdminRole(jwt);
        return service.getSessionsStats(granularity, anchor);
    }

    @Operation(
        summary = "Thống kê doanh thu theo kỳ (month=12 tháng, year=5 năm)",
        description = "Chỉ ADMIN mới gọi được. Gói đăng ký PAID + tư vấn SETTLED theo paid_at giờ VN.",
        security = @SecurityRequirement(name = "bearerAuth"),
        responses = {
            @ApiResponse(responseCode = "200", description = "Thành công"),
            @ApiResponse(responseCode = "400", description = "granularity hoặc anchor không hợp lệ"),
            @ApiResponse(responseCode = "403", description = "Không phải ADMIN"),
            @ApiResponse(responseCode = "401", description = "Thiếu hoặc sai JWT token")
        }
    )
    @GetMapping("/admin/dashboard/revenue")
    public Map<String, Object> getRevenueStats(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String granularity,
            @RequestParam(required = false) String anchor) {
        checkAdminRole(jwt);
        return service.getRevenueStats(granularity, anchor);
    }

    @GetMapping("/admin/dashboard/operations")
    public Map<String, Object> getOperationsSnapshot(@AuthenticationPrincipal Jwt jwt) {
        checkAdminRole(jwt);
        return service.getOperationsSnapshot();
    }

    @GetMapping("/admin/dashboard/operations/sessions")
    public Map<String, Object> getCompletedSeries(@AuthenticationPrincipal Jwt jwt,
            @RequestParam String granularity, @RequestParam(required = false) String anchor) {
        checkAdminRole(jwt);
        return service.getOperationsSeries(false, granularity, anchor);
    }

    @GetMapping("/admin/dashboard/operations/revenue")
    public Map<String, Object> getReceiptSeries(@AuthenticationPrincipal Jwt jwt,
            @RequestParam String granularity, @RequestParam(required = false) String anchor) {
        checkAdminRole(jwt);
        return service.getOperationsSeries(true, granularity, anchor);
    }

    @GetMapping("/admin/dashboard/operations/consultation-types")
    public Map<String, Object> getConsultationTypes(@AuthenticationPrincipal Jwt jwt,
            @RequestParam String granularity, @RequestParam(required = false) String anchor) {
        checkAdminRole(jwt);
        return service.getOperationsConsultationTypes(granularity, anchor);
    }

    @GetMapping("/admin/dashboard/operations/attention")
    public Map<String, Object> getOperationsAttention(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "ALL") String group, @RequestParam(required = false) Integer page) {
        checkAdminRole(jwt);
        return operationsAttention.getAttention(group, page);
    }

    private void checkAdminRole(Jwt jwt) {
        String userId = jwt != null ? jwt.getSubject() : null;
        if (!pharmacists.isAdmin(userId)) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
        }
    }
}
