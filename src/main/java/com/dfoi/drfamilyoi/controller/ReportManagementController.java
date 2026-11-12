package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.service.ReportManagementService;
import com.dfoi.drfamilyoi.service.ReportRoutingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@Tag(name = "Report Management", description = "Quản lý khiếu nại & hỗ trợ cho Quản trị viên (Admin)")
@RestController
public class ReportManagementController {

    public record ReassignBody(String assigneeId) {}
    public record ReclassifyBody(String category, String reason) {}

    private final ReportManagementService reportManagement;
    private final PharmacistService pharmacists;
    private final ReportRoutingService routingService;

    @Autowired
    public ReportManagementController(
            ReportManagementService reportManagement,
            PharmacistService pharmacists,
            @Autowired(required = false) ReportRoutingService routingService) {
        this.reportManagement = reportManagement;
        this.pharmacists = pharmacists;
        this.routingService = routingService;
    }

    @Operation(summary = "Lấy danh sách và thống kê khiếu nại (kèm tìm kiếm, lọc theo queue/priority/assignee/status/topic/category, sắp xếp và phân trang)")
    @GetMapping("/admin/reports")
    public Map<String, Object> getReports(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String topic,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String queue,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String assignee,
            @RequestParam(defaultValue = "1") Integer page,
            @RequestParam(defaultValue = "10") Integer size,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String sortDir) {
        checkAdminRole(jwt);
        return reportManagement.getReports(
                jwt.getSubject(), search, status, topic, category, queue, priority, assignee, page, size, sortBy, sortDir);
    }

    @Operation(summary = "Lấy chi tiết một khiếu nại (kèm bằng chứng đính kèm, giao dịch thanh toán và lịch sử sự kiện)")
    @GetMapping("/admin/reports/{id}")
    public Map<String, Object> getReportDetail(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id) {
        checkAdminRole(jwt);
        return reportManagement.getReportDetail(id);
    }

    @Operation(summary = "Admin nhận xử lý ca khiếu nại (atomic conditional claim)")
    @PostMapping("/admin/reports/{id}/claim")
    public Map<String, Object> claimReport(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id) {
        checkAdminRole(jwt);
        requireRoutingService();
        return routingService.claimReport(jwt.getSubject(), id);
    }

    @Operation(summary = "Admin bỏ nhận ca khiếu nại (unassign)")
    @PostMapping("/admin/reports/{id}/unassign")
    public Map<String, Object> unassignReport(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id) {
        checkAdminRole(jwt);
        requireRoutingService();
        return routingService.unassignReport(jwt.getSubject(), id);
    }

    @Operation(summary = "Admin chuyển giao ca khiếu nại cho Admin khác (reassign)")
    @PostMapping("/admin/reports/{id}/reassign")
    public Map<String, Object> reassignReport(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestBody(required = false) ReassignBody body) {
        checkAdminRole(jwt);
        requireRoutingService();
        return routingService.reassignReport(jwt.getSubject(), id, body != null ? body.assigneeId() : null);
    }

    @Operation(summary = "Admin phân loại lại danh mục khiếu nại và tính lại hàng chờ (reclassify)")
    @PostMapping("/admin/reports/{id}/reclassify")
    public Map<String, Object> reclassifyReport(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestBody(required = false) ReclassifyBody body) {
        checkAdminRole(jwt);
        requireRoutingService();
        String category = body != null ? body.category() : null;
        String reason = body != null ? body.reason() : null;
        return routingService.reclassifyReport(jwt.getSubject(), id, category, reason);
    }

    @Operation(summary = "Xem danh sách quy tắc định tuyến khiếu nại")
    @GetMapping("/admin/report-routing-rules")
    public Map<String, Object> getRoutingRules(@AuthenticationPrincipal Jwt jwt) {
        checkAdminRole(jwt);
        requireRoutingService();
        return routingService.getRoutingRules();
    }

    @Operation(summary = "Cập nhật quy tắc định tuyến khiếu nại (chỉ áp dụng cho khiếu nại mới)")
    @PutMapping("/admin/report-routing-rules")
    public Map<String, Object> putRoutingRules(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody(required = false) Map<String, Object> body) {
        checkAdminRole(jwt);
        requireRoutingService();
        return routingService.updateRoutingRules(jwt.getSubject(), body);
    }

    @Operation(summary = "Cập nhật một phần quy tắc định tuyến khiếu nại (chỉ áp dụng cho khiếu nại mới)")
    @PatchMapping("/admin/report-routing-rules")
    public Map<String, Object> patchRoutingRules(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody(required = false) Map<String, Object> body) {
        checkAdminRole(jwt);
        requireRoutingService();
        return routingService.updateRoutingRules(jwt.getSubject(), body);
    }

    private void checkAdminRole(Jwt jwt) {
        String userId = jwt.getSubject();
        if (!pharmacists.isAdmin(userId)) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
        }
    }

    private void requireRoutingService() {
        if (routingService == null) {
            throw new HttpError(HttpStatus.NOT_IMPLEMENTED, "ReportRoutingService is not available");
        }
    }
}
