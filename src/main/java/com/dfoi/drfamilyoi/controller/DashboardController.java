package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.dto.response.DashboardStatsResponse;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.DashboardService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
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
    private final com.dfoi.drfamilyoi.service.PharmacistService pharmacists;

    public DashboardController(DashboardService service, com.dfoi.drfamilyoi.service.PharmacistService pharmacists) {
        this.service = service;
        this.pharmacists = pharmacists;
    }

    @Operation(
        summary = "Lấy số liệu tổng quan Dashboard",
        description = "Chỉ ADMIN mới gọi được.",
        security = @SecurityRequirement(name = "bearerAuth"),
        responses = {
            @ApiResponse(responseCode = "200", description = "Thành công",
                content = @Content(schema = @Schema(implementation = DashboardStatsResponse.class))),
            @ApiResponse(responseCode = "403", description = "Không phải ADMIN"),
            @ApiResponse(responseCode = "401", description = "Thiếu hoặc sai JWT token")
        }
    )
    @GetMapping("/admin/dashboard/stats")
    public DashboardStatsResponse getDashboardStats(@AuthenticationPrincipal Jwt jwt) {
        String userId = jwt.getSubject();
        if (!pharmacists.isAdmin(userId)) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
        }
        
        // Trực tiếp lấy stats, không cần gửi id xuống service
        return service.getStats();
    }
}
