package com.dfoi.drfamilyoi.config;

import com.dfoi.drfamilyoi.service.UserManagementService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Filter kiểm tra tài khoản bị cấm (Banned User Enforcement).
 * Nếu người dùng đang bị cấm (banned_at != null) mà cố gắng gọi API, lập tức trả về 403 Forbidden.
 */
public class BannedUserFilter extends OncePerRequestFilter {

    private final ObjectProvider<UserManagementService> userManagement;

    public BannedUserFilter(ObjectProvider<UserManagementService> userManagement) {
        this.userManagement = userManagement;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            String userId = jwt.getSubject();
            String path = request.getRequestURI();
            UserManagementService users = userManagement.getIfAvailable();

            // Cho phép các endpoint admin đi tiếp (Admin có cơ chế kiểm tra quyền riêng)
            if (users != null && !path.startsWith("/admin/") && users.isBanned(userId)) {
                response.setStatus(HttpStatus.FORBIDDEN.value());
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.setCharacterEncoding("UTF-8");
                response.getWriter().write("{\"error\":\"Tài khoản của bạn đã bị cấm hoạt động. Vui lòng liên hệ quản trị viên để biết thêm chi tiết.\"}");
                return;
            }
        }

        filterChain.doFilter(request, response);
    }
}
