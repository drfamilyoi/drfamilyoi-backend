package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.BroadcastService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@Tag(name = "Broadcast Management", description = "Quản lý gửi thông báo đẩy hàng loạt (FCM) dành cho Admin")
@RestController
public class BroadcastController {

    private final BroadcastService broadcasts;
    private final PharmacistService pharmacists;

    public BroadcastController(BroadcastService broadcasts, PharmacistService pharmacists) {
        this.broadcasts = broadcasts;
        this.pharmacists = pharmacists;
    }

    @Operation(
            summary = "Xem trước số lượng người nhận đủ điều kiện (AC1)",
            description = "Trả về tổng số người nhận hợp lệ, số có fcm_token và số không có token (sẽ bị bỏ qua).",
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @GetMapping("/admin/broadcasts/preview")
    public Map<String, Object> preview(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String audience) {
        checkAdminRole(jwt);
        return broadcasts.preview(audience);
    }

    @Operation(
            summary = "Tạo và gửi thông báo đẩy hàng loạt hoặc hẹn giờ (AC2)",
            description = "Nếu không có scheduled_at: gửi ngay (inbox + FCM). Nếu có scheduled_at (5 phút - 30 ngày giờ VN): lưu SCHEDULED.",
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @PostMapping("/admin/broadcasts")
    public Map<String, Object> sendBroadcast(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody(required = false) Map<String, Object> body) {
        checkAdminRole(jwt);
        return broadcasts.sendBroadcast(jwt.getSubject(), body);
    }

    @Operation(
            summary = "Chỉnh sửa chiến dịch thông báo đang hẹn giờ (SCHEDULED)",
            description = "Chỉ cho phép sửa khi status = SCHEDULED.",
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @RequestMapping(value = "/admin/broadcasts/{id}", method = {RequestMethod.PUT, RequestMethod.PATCH})
    public Map<String, Object> updateScheduledBroadcast(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        checkAdminRole(jwt);
        return broadcasts.updateScheduledBroadcast(jwt.getSubject(), id, body);
    }

    @Operation(
            summary = "Huỷ chiến dịch thông báo đang hẹn giờ (SCHEDULED -> CANCELLED)",
            description = "Chuyển status sang CANCELLED, ghi nhận cancelled_at và cancelled_by, vẫn giữ trong lịch sử.",
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @PostMapping("/admin/broadcasts/{id}/cancel")
    public Map<String, Object> cancelScheduledBroadcast(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id) {
        checkAdminRole(jwt);
        return broadcasts.cancelScheduledBroadcast(jwt.getSubject(), id);
    }

    @Operation(
            summary = "Lấy lịch sử các chiến dịch thông báo đã gửi (AC3)",
            description = "Phân trang tại server, sắp xếp mới nhất trước (created_at.desc,id.desc).",
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @GetMapping("/admin/broadcasts")
    public Map<String, Object> listBroadcasts(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        checkAdminRole(jwt);
        return broadcasts.listBroadcasts(page, size);
    }

    @Operation(
            summary = "Lấy chi tiết một lần gửi thông báo kèm danh sách deliveries phân trang",
            description = "Cho phép lọc deliveries theo status (SUCCESS, FAILED, SKIPPED).",
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @GetMapping("/admin/broadcasts/{id}")
    public Map<String, Object> getBroadcastDetail(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        checkAdminRole(jwt);
        return broadcasts.getBroadcastDetail(id, status, page, size);
    }

    private void checkAdminRole(Jwt jwt) {
        String userId = jwt != null ? jwt.getSubject() : null;
        if (!pharmacists.isAdmin(userId)) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
        }
    }
}
