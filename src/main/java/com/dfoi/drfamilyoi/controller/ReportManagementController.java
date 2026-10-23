package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.service.ReportManagementService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@Tag(name = "Report Management", description = "Quản lý khiếu nại & hỗ trợ cho Quản trị viên (Admin)")
@RestController
public class ReportManagementController {

    private final ReportManagementService reportManagement;
    private final PharmacistService pharmacists;

    public ReportManagementController(ReportManagementService reportManagement, PharmacistService pharmacists) {
        this.reportManagement = reportManagement;
        this.pharmacists = pharmacists;
    }

    @Operation(summary = "Lấy danh sách và thống kê khiếu nại (kèm tìm kiếm, lọc theo trạng thái/chủ đề, sắp xếp và phân trang)")
    @GetMapping("/admin/reports")
    public Map<String, Object> getReports(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String topic,
            @RequestParam(defaultValue = "1") Integer page,
            @RequestParam(defaultValue = "10") Integer size,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String sortDir) {
        checkAdminRole(jwt);
        return reportManagement.getReports(search, status, topic, page, size, sortBy, sortDir);
    }

    @Operation(summary = "Lấy chi tiết một khiếu nại (kèm bằng chứng đính kèm và giao dịch thanh toán liên quan)")
    @GetMapping("/admin/reports/{id}")
    public Map<String, Object> getReportDetail(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id) {
        checkAdminRole(jwt);
        return reportManagement.getReportDetail(id);
    }

    private void checkAdminRole(Jwt jwt) {
        String userId = jwt.getSubject();
        if (!pharmacists.isAdmin(userId)) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
        }
    }
}
