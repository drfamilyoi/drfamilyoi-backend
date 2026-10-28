package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.DashboardService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@Tag(name = "Dashboard", description = "Thống kê tổng quan dành cho Admin")
@RestController
public class DashboardController {

    private final DashboardService service;
    private final PharmacistService pharmacists;

    public DashboardController(DashboardService service, PharmacistService pharmacists) {
        this.service = service;
        this.pharmacists = pharmacists;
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

    private void checkAdminRole(Jwt jwt) {
        String userId = jwt != null ? jwt.getSubject() : null;
        if (!pharmacists.isAdmin(userId)) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
        }
    }
}
