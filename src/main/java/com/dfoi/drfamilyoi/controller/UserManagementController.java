package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.service.UserManagementService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Tag(name = "User Management", description = "Quản lý danh sách người dùng và gia đình (PATIENT role)")
@RestController
public class UserManagementController {

    private final UserManagementService userManagement;
    private final PharmacistService pharmacists;

    public UserManagementController(UserManagementService userManagement, PharmacistService pharmacists) {
        this.userManagement = userManagement;
        this.pharmacists = pharmacists;
    }

    @Operation(summary = "Lấy danh sách người dùng PATIENT (kèm tìm kiếm & lọc theo vai trò gia đình)")
    @GetMapping({"/admin/users", "/admin/patients"})
    public Map<String, Object> getPatients(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String familyRole,
            @RequestParam(required = false) Boolean hasHealthProfile) {
        checkAdminRole(jwt);
        return userManagement.getPatientsList(search, familyRole, hasHealthProfile);
    }

    @Operation(summary = "Lấy chi tiết hồ sơ người dùng PATIENT (quan hệ gia đình)")
    @GetMapping({"/admin/users/{id}", "/admin/patients/{id}"})
    public Map<String, Object> getPatientDetail(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id) {
        checkAdminRole(jwt);
        return userManagement.getPatientDetail(id);
    }

    @Operation(summary = "Cấm tài khoản người dùng PATIENT (UC-81)")
    @PostMapping("/admin/users/{id}/ban")
    public Map<String, Object> banUser(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestBody(required = false) Map<String, String> body) {
        checkAdminRole(jwt);
        String reason = body != null ? body.get("reason") : null;
        return userManagement.banUser(jwt.getSubject(), id, reason);
    }

    @Operation(summary = "Gỡ cấm tài khoản người dùng PATIENT (UC-81)")
    @PostMapping("/admin/users/{id}/unban")
    public Map<String, Object> unbanUser(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id) {
        checkAdminRole(jwt);
        return userManagement.unbanUser(jwt.getSubject(), id);
    }

    private void checkAdminRole(Jwt jwt) {
        String userId = jwt.getSubject();
        if (!pharmacists.isAdmin(userId)) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Admin role only");
        }
    }
}
