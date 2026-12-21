package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;

import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

@Service
public class UserManagementService {

    private static final Logger log = LoggerFactory.getLogger(UserManagementService.class);

    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS = new ParameterizedTypeReference<>() {};
    private static final Pattern UUID_PATTERN = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final SupabaseClients supabase;
    private final FcmClient fcm;
    private final Set<String> bannedUserIds = ConcurrentHashMap.newKeySet();

    public UserManagementService(SupabaseClients supabase, FcmClient fcm) {
        this.supabase = supabase;
        this.fcm = fcm;
    }

    /**
     * Khởi động bộ nhớ đệm danh sách các tài khoản đang bị cấm để kiểm tra tức thời (O(1)).
     */
    @PostConstruct
    public void initBannedUsers() {
        try {
            List<Map<String, Object>> banned = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("select", "id")
                            .queryParam("banned_at", "not.is.null")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (banned != null) {
                for (Map<String, Object> u : banned) {
                    String id = (String) u.get("id");
                    if (id != null) bannedUserIds.add(id);
                }
            }
            log.info("[user-mgmt] Đã nạp {} tài khoản bị cấm vào bộ nhớ đệm", bannedUserIds.size());
        } catch (Exception e) {
            log.warn("[user-mgmt] Không thể nạp danh sách tài khoản bị cấm lúc khởi động: {}", e.getMessage());
        }
    }

    public boolean isBanned(String userId) {
        if (userId == null) return false;
        return bannedUserIds.contains(userId);
    }

    /**
     * Lấy danh sách toàn bộ người dùng có role = PATIENT kèm thống kê, tìm kiếm và lọc
     */
    public Map<String, Object> getPatientsList(String search, String familyRole, Boolean hasHealthProfile) {
        try {
            // 1. Lấy danh sách users role = PATIENT kèm thông tin ban và health_profiles cơ bản
            List<Map<String, Object>> users = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("role", "eq.PATIENT")
                            .queryParam("select", "id,full_name,email,phone,avatar_url,address,created_at,role,banned_at,ban_reason,health_profiles(id)")
                            .queryParam("order", "created_at.desc")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (users == null) users = Collections.emptyList();

            // 2. Lấy toàn bộ mối quan hệ gia đình để xác định vai trò Host/Caregiver
            List<Map<String, Object>> relationships = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/family_relationships")
                            .queryParam("select", "id,caregiver_id,patient_id,relationship,can_edit")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (relationships == null) relationships = Collections.emptyList();

            // Map đếm số người mà user đang chăm sóc (Host / Caregiver)
            Map<String, Integer> caringForCount = new HashMap<>();
            // Map đếm số người chăm sóc cho user này
            Map<String, Integer> caredByCount = new HashMap<>();

            for (Map<String, Object> rel : relationships) {
                String cId = (String) rel.get("caregiver_id");
                String pId = (String) rel.get("patient_id");

                if (cId != null) caringForCount.put(cId, caringForCount.getOrDefault(cId, 0) + 1);
                if (pId != null) caredByCount.put(pId, caredByCount.getOrDefault(pId, 0) + 1);
            }

            int totalPatients = users.size();
            int totalCaregivers = 0;
            int withHealthProfiles = 0;
            int connectedMembers = 0;
            int totalBanned = 0;

            List<Map<String, Object>> formattedList = new ArrayList<>(totalPatients);

            for (Map<String, Object> rawUser : users) {
                Map<String, Object> user = new HashMap<>(rawUser);
                String uid = (String) user.get("id");

                int caring = caringForCount.getOrDefault(uid, 0);
                int caredBy = caredByCount.getOrDefault(uid, 0);

                user.put("caring_for_count", caring);
                user.put("cared_by_count", caredBy);

                // Trạng thái tài khoản: BANNED hoặc ACTIVE
                boolean isBanned = user.get("banned_at") != null;
                user.put("status", isBanned ? "BANNED" : "ACTIVE");
                user.put("is_banned", isBanned);
                if (isBanned) totalBanned++;

                // Xác định tag vai trò trong gia đình:
                // - CAREGIVER: Chủ hộ / Đang quản lý hồ sơ cho người thân
                // - FAMILY_MEMBER: Người thân được chăm sóc
                // - INDIVIDUAL: Người dùng cá nhân độc lập
                if (caring > 0) {
                    user.put("family_role", "CAREGIVER");
                    totalCaregivers++;
                } else if (caredBy > 0) {
                    user.put("family_role", "FAMILY_MEMBER");
                    connectedMembers++;
                } else {
                    user.put("family_role", "INDIVIDUAL");
                }

                // Cờ đánh dấu đã tạo hồ sơ y tế hay chưa
                Object hpObj = user.remove("health_profiles");
                boolean hasHp = hpObj instanceof List<?> list && !list.isEmpty();
                if (hasHp) withHealthProfiles++;
                user.put("has_health_profile", hasHp);

                formattedList.add(user);
            }

            // 3. Thống kê tổng hợp (Stats Cards - tính trên toàn bộ người dùng)
            Map<String, Object> stats = new HashMap<>();
            stats.put("total_patients", totalPatients);
            stats.put("total_caregivers", totalCaregivers);
            stats.put("with_health_profile", withHealthProfiles);
            stats.put("connected_members", connectedMembers);
            stats.put("total_locked_banned", totalBanned);
            stats.put("total_banned", totalBanned);

            // 4. Áp dụng Lọc & Tìm kiếm trên danh sách
            List<Map<String, Object>> filteredList = formattedList;

            // a. Lọc theo vai trò gia đình (CAREGIVER, FAMILY_MEMBER, INDIVIDUAL)
            if (familyRole != null && !familyRole.isBlank() && !"ALL".equalsIgnoreCase(familyRole.trim())) {
                String roleUpper = familyRole.trim().toUpperCase();
                filteredList = filteredList.stream()
                        .filter(u -> roleUpper.equals(u.get("family_role")))
                        .toList();
            }

            // b. Lọc theo việc đã có hồ sơ y tế hay chưa
            if (hasHealthProfile != null) {
                filteredList = filteredList.stream()
                        .filter(u -> hasHealthProfile.equals(u.get("has_health_profile")))
                        .toList();
            }

            // c. Tìm kiếm theo từ khóa (Họ tên tiếng Việt, Email, Số điện thoại)
            if (search != null && !search.isBlank()) {
                String query = removeAccent(search.trim().toLowerCase());
                filteredList = filteredList.stream()
                        .filter(u -> matchSearch(u, query))
                        .toList();
            }

            Map<String, Object> response = new HashMap<>();
            response.put("stats", stats);
            response.put("data", filteredList);

            return response;

        } catch (RestClientResponseException e) {
            log.error("[user-mgmt/getPatientsList] Lỗi gọi DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lấy danh sách người dùng");
        }
    }

    public Map<String, Object> getPatientsList() {
        return getPatientsList(null, null, null);
    }

    private static boolean matchSearch(Map<String, Object> user, String query) {
        String name = (String) user.get("full_name");
        String email = (String) user.get("email");
        String phone = (String) user.get("phone");

        if (name != null && removeAccent(name.toLowerCase()).contains(query)) return true;
        if (email != null && email.toLowerCase().contains(query)) return true;
        if (phone != null && phone.contains(query)) return true;
        return false;
    }

    private static String removeAccent(String s) {
        if (s == null) return "";
        String normalized = Normalizer.normalize(s, Normalizer.Form.NFD);
        return normalized.replaceAll("\\p{InCombiningDiacriticalMarks}+", "").replace('đ', 'd').replace('Đ', 'D');
    }

    /**
     * Lấy chi tiết một Bệnh nhân (bao gồm hồ sơ sức khỏe và mạng lưới quan hệ gia đình)
     */
    public Map<String, Object> getPatientDetail(String patientId) {
        if (patientId == null || !UUID_PATTERN.matcher(patientId).matches()) {
            throw HttpError.badRequest("patientId phải là UUID hợp lệ");
        }

        try {
            // 1. Lấy thông tin user
            List<Map<String, Object>> users = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("id", "eq." + patientId)
                            .queryParam("role", "eq.PATIENT")
                            .queryParam("select", "id,full_name,email,phone,avatar_url,address,created_at,updated_at,role,banned_at,ban_reason")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (users == null || users.isEmpty()) {
                throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy người dùng");
            }

            Map<String, Object> detail = new HashMap<>(users.get(0));
            boolean isBanned = detail.get("banned_at") != null;
            detail.put("status", isBanned ? "BANNED" : "ACTIVE");
            detail.put("is_banned", isBanned);

            // 2. Những người mà người này ĐANG CHĂM SÓC (caregiver_id = patientId)
            List<Map<String, Object>> caringFor = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/family_relationships")
                            .queryParam("caregiver_id", "eq." + patientId)
                            .queryParam("select", "id,relationship,can_edit,created_at,patient:users!family_relationships_patient_id_fkey(id,full_name,email,phone,avatar_url)")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            detail.put("family_members_cared_for", caringFor != null ? caringFor : Collections.emptyList());

            // 3. Những người ĐANG CHĂM SÓC cho người này (patient_id = patientId)
            List<Map<String, Object>> caredBy = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/family_relationships")
                            .queryParam("patient_id", "eq." + patientId)
                            .queryParam("select", "id,relationship,can_edit,created_at,caregiver:users!family_relationships_caregiver_id_fkey(id,full_name,email,phone,avatar_url)")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            detail.put("caregivers", caredBy != null ? caredBy : Collections.emptyList());

            return detail;

        } catch (RestClientResponseException e) {
            log.error("[user-mgmt/getPatientDetail] Lỗi gọi DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lấy chi tiết người dùng");
        }
    }

    /**
     * Cấm tài khoản người dùng (UC-81).
     * Luồng:
     * 1. Cập nhật DB (banned_at, ban_reason).
     * 2. Gọi Supabase Auth Admin API để cấm đăng nhập (nếu lỗi -> rollback DB).
     * 3. Hủy các phiên tư vấn dở dang (WAITING, PENDING, ACTIVE).
     * 4. Bắn thông báo FCM cho Dược sĩ để không bị treo màn hình.
     */
    public Map<String, Object> banUser(String adminId, String userId, String reason) {
        if (userId == null || !UUID_PATTERN.matcher(userId).matches()) {
            throw HttpError.badRequest("userId phải là UUID hợp lệ");
        }
        if (userId.equalsIgnoreCase(adminId)) {
            throw HttpError.badRequest("Không thể tự cấm tài khoản của chính mình");
        }

        // 1. Kiểm tra user tồn tại và vai trò
        List<Map<String, Object>> targetUsers = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/users")
                        .queryParam("id", "eq." + userId)
                        .queryParam("select", "id,full_name,email,role,banned_at")
                        .queryParam("limit", "1")
                        .build())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(ROWS);

        if (targetUsers == null || targetUsers.isEmpty()) {
            throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy người dùng");
        }

        Map<String, Object> target = targetUsers.get(0);
        if ("ADMIN".equalsIgnoreCase((String) target.get("role"))) {
            throw HttpError.badRequest("Không thể cấm tài khoản Quản trị viên (ADMIN)");
        }

        String cleanReason = (reason != null && !reason.isBlank()) ? reason.trim() : "Vi phạm quy định của hệ thống";
        String nowIso = Instant.now().toString();

        // 2. Bước 1: Ghi DB trước (Idempotent)
        Map<String, Object> banUpdate = new LinkedHashMap<>();
        banUpdate.put("banned_at", nowIso);
        banUpdate.put("ban_reason", cleanReason);

        try {
            supabase.asAdmin().patch()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("id", "eq." + userId)
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(banUpdate)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            log.error("[user-mgmt/banUser] Lỗi cập nhật DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể cập nhật trạng thái cấm trong cơ sở dữ liệu");
        }

        // 3. Bước 2: Gọi Supabase Auth Admin ban (100 năm = 876000h). Nếu lỗi -> Rollback DB
        try {
            supabase.asAdmin().put()
                    .uri(u -> u.path("/auth/v1/admin/users/" + userId).build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("ban_duration", "876000h"))
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            log.error("[user-mgmt/banUser] Lỗi gọi Supabase Auth Admin ban cho user {}: {}. Tiến hành rollback DB.", userId, e.getMessage());
            Map<String, Object> rollback = new LinkedHashMap<>();
            rollback.put("banned_at", null);
            rollback.put("ban_reason", null);
            try {
                supabase.asAdmin().patch()
                        .uri(u -> u.path("/rest/v1/users")
                                .queryParam("id", "eq." + userId)
                                .build())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(rollback)
                        .retrieve()
                        .toBodilessEntity();
            } catch (Exception re) {
                log.error("[user-mgmt/banUser] Rollback DB thất bại: {}", re.getMessage());
            }
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể đồng bộ trạng thái cấm sang hệ thống xác thực Auth: " + e.getMessage());
        }

        // Cập nhật bộ nhớ đệm
        bannedUserIds.add(userId);

        // 4. Bước 3: Hủy các phiên tư vấn WAITING / PENDING / ACTIVE
        int cancelledSessionsCount = 0;
        try {
            List<Map<String, Object>> activeSessions = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/consultation_sessions")
                            .queryParam("patient_id", "eq." + userId)
                            .queryParam("status", "in.(WAITING,PENDING,ACTIVE)")
                            .queryParam("select", "id,pharmacist_id,topic,status")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (activeSessions != null && !activeSessions.isEmpty()) {
                cancelledSessionsCount = activeSessions.size();
                Map<String, Object> cancelPayload = new LinkedHashMap<>();
                cancelPayload.put("status", "CANCELLED");
                cancelPayload.put("cancelled_by", adminId);
                cancelPayload.put("cancellation_reason", "Tài khoản bệnh nhân bị cấm bởi Quản trị viên: " + cleanReason);
                cancelPayload.put("ended_at", nowIso);

                supabase.asAdmin().patch()
                        .uri(u -> u.path("/rest/v1/consultation_sessions")
                                .queryParam("patient_id", "eq." + userId)
                                .queryParam("status", "in.(WAITING,PENDING,ACTIVE)")
                                .build())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(cancelPayload)
                        .retrieve()
                        .toBodilessEntity();

                // 5. Bước 4: Bắn thông báo FCM cho Dược sĩ
                for (Map<String, Object> session : activeSessions) {
                    String pharmacistId = (String) session.get("pharmacist_id");
                    String sessionId = (String) session.get("id");
                    if (pharmacistId != null && !pharmacistId.isBlank()) {
                        notifyPharmacistSessionCancelled(pharmacistId, sessionId, (String) target.get("full_name"));
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[user-mgmt/banUser] Lỗi khi hủy phiên tư vấn dở dang: {}", e.getMessage());
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("success", true);
        res.put("message", "Đã cấm tài khoản người dùng thành công");
        res.put("user_id", userId);
        res.put("cancelled_sessions_count", cancelledSessionsCount);
        return res;
    }

    /**
     * Mở cấm tài khoản người dùng (UC-81).
     * Luồng:
     * 1. Gỡ ban ở Supabase Auth Admin trước (ban_duration = none).
     * 2. Xóa banned_at, ban_reason trong DB.
     * 3. Xóa khỏi bộ nhớ đệm.
     */
    public Map<String, Object> unbanUser(String adminId, String userId) {
        if (userId == null || !UUID_PATTERN.matcher(userId).matches()) {
            throw HttpError.badRequest("userId phải là UUID hợp lệ");
        }

        // 1. Kiểm tra user tồn tại
        List<Map<String, Object>> targetUsers = supabase.asAdmin().get()
                .uri(u -> u.path("/rest/v1/users")
                        .queryParam("id", "eq." + userId)
                        .queryParam("select", "id,full_name,email,banned_at")
                        .queryParam("limit", "1")
                        .build())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(ROWS);

        if (targetUsers == null || targetUsers.isEmpty()) {
            throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy người dùng");
        }

        // 2. Bước 1: Gỡ ban ở Supabase Auth trước
        try {
            supabase.asAdmin().put()
                    .uri(u -> u.path("/auth/v1/admin/users/" + userId).build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("ban_duration", "none"))
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            log.error("[user-mgmt/unbanUser] Lỗi gọi Supabase Auth Admin unban cho user {}: {}", userId, e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể gỡ cấm trên hệ thống xác thực Auth: " + e.getMessage());
        }

        // 3. Bước 2: Xóa banned_at và ban_reason trong DB
        Map<String, Object> unbanUpdate = new LinkedHashMap<>();
        unbanUpdate.put("banned_at", null);
        unbanUpdate.put("ban_reason", null);

        try {
            supabase.asAdmin().patch()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("id", "eq." + userId)
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(unbanUpdate)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            log.error("[user-mgmt/unbanUser] Lỗi cập nhật DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể xóa trạng thái cấm trong cơ sở dữ liệu");
        }

        // Cập nhật bộ nhớ đệm
        bannedUserIds.remove(userId);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("success", true);
        res.put("message", "Đã gỡ cấm tài khoản người dùng thành công");
        res.put("user_id", userId);
        return res;
    }

    private void notifyPharmacistSessionCancelled(String pharmacistId, String sessionId, String patientName) {
        try {
            List<Map<String, Object>> phList = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("id", "eq." + pharmacistId)
                            .queryParam("select", "id,fcm_token")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (phList != null && !phList.isEmpty()) {
                String token = (String) phList.get(0).get("fcm_token");
                if (token != null && !token.isBlank()) {
                    String pName = (patientName != null && !patientName.isBlank()) ? patientName : "bệnh nhân";
                    fcm.send(new Notification(token, "Phiên tư vấn đã bị hủy",
                            "Phiên tư vấn với " + pName + " đã bị hủy bởi quản trị viên do tài khoản bị tạm ngưng.",
                            // recipientId: inbox 089 ghi đúng dược sĩ, không suy từ phiên (mặc định là bệnh nhân).
                            Map.of("type", "CONSULTATION_CANCELLED", "sessionId", sessionId != null ? sessionId : "",
                                    "role", "PHARMACIST", "recipientId", pharmacistId),
                            "consultation_requests"));
                }
            }
        } catch (Exception e) {
            log.warn("[user-mgmt] Không thể gửi thông báo FCM hủy phiên tới dược sĩ {}: {}", pharmacistId, e.getMessage());
        }
    }
}
