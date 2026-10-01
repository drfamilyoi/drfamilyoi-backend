package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.dto.request.PharmacistApplyRequest;
import com.dfoi.drfamilyoi.dto.request.ReviewApplicationRequest;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * UC-15 — becoming a pharmacist.
 *
 * This exists because of a security fix. migrations/004 revoked the client's
 * ability to write {@code users.role}, which closed an escalation where anyone
 * could promote themselves to PHARMACIST. That also means a role can now
 * change in exactly one place: {@code review_pharmacist_application()}, called
 * from here with {@code service_role}. Guard it accordingly — everything in
 * this class is either an ownership check or an admin check.
 */
@Service
public class PharmacistService {

    private static final Logger log = LoggerFactory.getLogger(PharmacistService.class);
    private static final Pattern UUID = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$", Pattern.CASE_INSENSITIVE);
    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<Map<String, Object>> ROW = new ParameterizedTypeReference<>() {};
    /** Postgres SQLSTATE for a unique violation — the one-PENDING-per-user index in migrations/007. */
    private static final String UNIQUE_VIOLATION = "23505";

    private final SupabaseClients supabase;

    public PharmacistService(SupabaseClients supabase) {
        this.supabase = supabase;
    }

    /**
     * Storage paths arrive from the client, so they are checked, not trusted.
     * The {@code certificates} bucket keys on the owner's uuid as the first path
     * segment (migrations/004), and RLS enforces that on upload — but nothing
     * stops a caller from <em>claiming</em> someone else's path in this row,
     * which would hand a reviewer another person's licence. Hence the same rule
     * again here.
     *
     * Also rejects traversal and absolute paths, which storage would treat as
     * different keys than this check assumes.
     */
    public static boolean ownsPath(Object path, String userId) {
        if (!(path instanceof String p) || p.isEmpty()) return false;
        if (p.contains("..") || p.startsWith("/")) return false;
        return p.startsWith(userId + "/");
    }

    /**
     * {@code POST /pharmacist/apply} — submit S54. The applicant stays a PATIENT;
     * this only files the application.
     *
     * @return the new row: {@code id, status, created_at}
     */
    public Map<String, Object> apply(String userId, PharmacistApplyRequest body) {
        if (body == null) body = new PharmacistApplyRequest(null, null, null, null, null, null, null, null);

        if (isBlank(body.bankName())) throw HttpError.badRequest("bank_name is required");
        if (isBlank(body.bankAccountNumber())) throw HttpError.badRequest("bank_account_number is required");
        if (isBlank(body.bankAccountName())) throw HttpError.badRequest("bank_account_name is required");
        if (!ownsPath(body.licensePath(), userId)) {
            throw HttpError.badRequest("license_path must be a file you uploaded");
        }
        // Optional in S54, but if present each is held to the same rule.
        if (body.diplomaPath() != null && !ownsPath(body.diplomaPath(), userId)) {
            throw HttpError.badRequest("diploma_path must be a file you uploaded");
        }
        if (body.payoutQrPath() != null && !ownsPath(body.payoutQrPath(), userId)) {
            throw HttpError.badRequest("payout_qr_path must be a file you uploaded");
        }

        Number years = body.yearsExperience();
        if (years != null && !isWholeYears(years)) {
            throw HttpError.badRequest("years_experience must be a whole number of years");
        }

        RestClient db = supabase.asAdmin();

        List<Map<String, Object>> users = db.get()
                .uri(u -> u.path("/rest/v1/users").queryParam("select", "role").queryParam("id", "eq." + userId).build())
                .retrieve().body(ROWS);
        if (users != null && !users.isEmpty() && "PHARMACIST".equals(users.get(0).get("role"))) {
            throw new HttpError(HttpStatus.CONFLICT, "already a pharmacist");
        }

        // The files are not checked for existence. A reviewer opens them anyway,
        // and a missing file is a human-visible problem rather than a security
        // one. Add a storage HEAD here if reviewers start complaining.
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("user_id", userId);
        row.put("specialty", body.specialty());
        row.put("years_experience", years == null ? null : years.longValue());
        row.put("license_path", body.licensePath());
        row.put("diploma_path", body.diplomaPath());
        row.put("payout_qr_path", body.payoutQrPath());
        row.put("bank_name", body.bankName());
        row.put("bank_account_number", body.bankAccountNumber());
        row.put("bank_account_name", body.bankAccountName());

        try {
            return db.post()
                    .uri(u -> u.path("/rest/v1/pharmacist_applications").queryParam("select", "id,status,created_at").build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(SupabaseClients.SINGLE_OBJECT)
                    .header("Prefer", "return=representation")
                    .body(row)
                    .retrieve().body(ROW);
        } catch (PostgrestException e) {
            // The partial unique index in 007 allows one PENDING application per user.
            if (UNIQUE_VIOLATION.equals(e.getCode())) {
                throw new HttpError(HttpStatus.CONFLICT, "you already have an application under review");
            }
            throw e;
        }
    }

    /**
     * {@code POST /pharmacist/applications/{id}/review} — the admin decision,
     * and the only thing in the system that can turn a PATIENT into a PHARMACIST.
     *
     * @return the application's new status
     */
    public String review(String adminId, String applicationId, ReviewApplicationRequest body) {
        if (applicationId == null || !UUID.matcher(applicationId).matches()) {
            throw HttpError.badRequest("application id must be a uuid");
        }
        if (body == null || !(body.approve() instanceof Boolean approve)) {
            throw HttpError.badRequest("approve must be true or false");
        }

        // Map.of() refuses null values, and p_notes is nullable.
        Map<String, Object> args = new HashMap<>();
        args.put("p_application", applicationId);
        // The reviewer is the verified token holder. The SQL function checks
        // their ADMIN role; this endpoint never takes an admin id from the body.
        args.put("p_admin", adminId);
        args.put("p_approve", approve);
        args.put("p_notes", body.notes());

        try {
            JsonNode status = supabase.asAdmin().post()
                    .uri("/rest/v1/rpc/review_pharmacist_application")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(args)
                    .retrieve().body(JsonNode.class);
            return status == null ? null : status.asString();
        } catch (PostgrestException e) {
            HttpStatus status = classifyReviewError(e.getMessage());
            if (status == HttpStatus.BAD_GATEWAY) {
                log.error("[pharmacist/review] {}", e.getMessage());
                throw new HttpError(status, "could not review");
            }
            throw new HttpError(status, e.getMessage());
        }
    }

    public List<Map<String, Object>> getApplications(String status){
        try{
            return supabase.asAdmin().get()
                    .uri(u -> {
                        u.path("rest/v1/pharmacist_applications");
                        u.queryParam("select", "id,status,created_at,years_experience,workplace,specialties,licence_number,licence_issuer,licence_year,certificate_path,id_document_paths,extra_certificate_paths,bank_name,account_number,account_holder_name,payment_qr_path,users!pharmacist_applications_user_id_fkey(full_name,email,avatar_url)");
                        if(status != null && !status.isBlank()){
                            u.queryParam("status", "eq." + status.toUpperCase());
                        }
                        u.queryParam("order", "created_at.desc");
                        return u.build();
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
        }
        catch(PostgrestException e){
            log.error("[pharmacist/getApplications] Lỗi gọi DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "không thể lấy được danh sách đơn đăng ký");
        }
    }

    /** The SQL function signals refusals by raising. Anything else is ours, and a 502. */
    public static HttpStatus classifyReviewError(String message) {
        if (message.contains("application not found")) return HttpStatus.NOT_FOUND;
        if (message.contains("already reviewed")) return HttpStatus.CONFLICT;
        return HttpStatus.BAD_GATEWAY;
    }

    /** A JSON integer between 0 and 80. Floats (6.5) and strings are refused upstream or here. */
    private static boolean isWholeYears(Number n) {
        if (!(n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte)) return false;
        long v = n.longValue();
        return v >= 0 && v <= 80;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
