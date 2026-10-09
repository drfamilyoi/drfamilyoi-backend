package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;

import java.util.*;
import java.util.regex.Pattern;

@Service
public class UserManagementService {

    private static final Logger log = LoggerFactory.getLogger(UserManagementService.class);

    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS = new ParameterizedTypeReference<>() {};
    private static final Pattern UUID_PATTERN = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final SupabaseClients supabase;

    public UserManagementService(SupabaseClients supabase) {
        this.supabase = supabase;
    }

    /**
     * Lấy danh sách toàn bộ người dùng có role = PATIENT kèm thống kê, tìm kiếm và lọc
     */
    public Map<String, Object> getPatientsList(String search, String familyRole, Boolean hasHealthProfile) {
        try {
            // 1. Lấy danh sách users role = PATIENT kèm thông tin health_profiles cơ bản
            List<Map<String, Object>> users = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("role", "eq.PATIENT")
                            .queryParam("select", "id,full_name,email,phone,avatar_url,address,created_at,role,health_profiles(id)")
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

            List<Map<String, Object>> formattedList = new ArrayList<>(totalPatients);

            for (Map<String, Object> rawUser : users) {
                Map<String, Object> user = new HashMap<>(rawUser);
                String uid = (String) user.get("id");

                int caring = caringForCount.getOrDefault(uid, 0);
                int caredBy = caredByCount.getOrDefault(uid, 0);

                user.put("caring_for_count", caring);
                user.put("cared_by_count", caredBy);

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

                // Cờ đánh dấu đã tạo hồ sơ y tế hay chưa (bảo mật: không lộ chi tiết bệnh lý)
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
        String normalized = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD);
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
                            .queryParam("select", "id,full_name,email,phone,avatar_url,address,created_at,updated_at,role")
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (users == null || users.isEmpty()) {
                throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy người dùng");
            }

            Map<String, Object> detail = new HashMap<>(users.get(0));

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

            // 4. Những người ĐANG CHĂM SÓC cho người này (patient_id = patientId)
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
}
