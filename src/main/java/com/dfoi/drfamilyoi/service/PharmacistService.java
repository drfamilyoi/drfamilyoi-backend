package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.common.LicenceRules;
import com.dfoi.drfamilyoi.dto.request.PharmacistApplicationForm;
import com.dfoi.drfamilyoi.dto.request.ReviewApplicationRequest;
import com.dfoi.drfamilyoi.dto.response.PharmacistSession;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.text.Normalizer;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;

/**
 * UC-15 — becoming a pharmacist, and knowing where one stands.
 *
 * SDD 3.1.2 (17/09): everything except identity goes through here. Supabase Auth
 * signs people in; this resolves the pharmacist status (DFOI-169) and takes the
 * application (DFOI-170). Both act as the caller ({@link SupabaseClients#asUser}),
 * so the 013 RLS policies stay in force underneath as a second layer.
 *
 * The role itself still changes in exactly one place:
 * {@code review_pharmacist_application()}, called from {@link #review} with
 * {@code service_role} (migrations/004 took {@code users.role} away from clients).
 */
@Service
public class PharmacistService {

    private static final Logger log = LoggerFactory.getLogger(PharmacistService.class);
    private static final Pattern UUID = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$", Pattern.CASE_INSENSITIVE);
    private static final Pattern BANK_BIN = Pattern.compile("^[0-9]{6}$");
    private static final Pattern ACCOUNT = Pattern.compile("^[0-9A-Za-z]{4,19}$");
    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<Map<String, Object>> ROW = new ParameterizedTypeReference<>() {};
    /** Postgres SQLSTATE for a unique violation — {@code one_active_application_per_user} in 013. */
    private static final String UNIQUE_VIOLATION = "23505";
    static final String DOCS_BUCKET = "pharmacist-docs";
    static final String ALREADY_APPLIED = "An application already exists for this account";
    static final String LICENCE_TAKEN = "Số CCHN này đã được đăng ký bởi tài khoản khác.";
    static final String LICENCE_NUMBER_INVALID =
            "licenceNumber is not a valid licence number (e.g. 257/CCHN-D-SYT-TV or 16/HNA-CCHND)";
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /** Vietnamese letters to ASCII, as {@code _fold} in rules.dart. */
    private static final String[][] FOLD = {
            {"àáạảãâầấậẩẫăằắặẳẵ", "a"}, {"èéẹẻẽêềếệểễ", "e"}, {"ìíịỉĩ", "i"},
            {"òóọỏõôồốộổỗơờớợởỡ", "o"}, {"ùúụủũưừứựửữ", "u"}, {"ỳýỵỷỹ", "y"}, {"đ", "d"},
    };

    private final SupabaseClients supabase;
    private final PharmacistFlagService flagService;

    public PharmacistService(SupabaseClients supabase) {
        this(supabase, null);
    }

    @ org.springframework.beans.factory.annotation.Autowired
    public PharmacistService(
            SupabaseClients supabase,
            @org.springframework.beans.factory.annotation.Autowired(required = false) PharmacistFlagService flagService) {
        this.supabase = supabase;
        this.flagService = flagService;
    }

    // -------------------------------------------------------------------------
    // DFOI-169 · session and status gate

    /**
     * {@code GET /api/v1/auth/pharmacist/session}. Always answers for a valid
     * token — pending and suspended pharmacists are signed in and routed to
     * p05/p49 (SDD 3.1.5.2), so refusing them here would hide the reason they
     * need to see. Refusing is {@link #requireApproved}'s job.
     */
    public PharmacistSession session(Jwt jwt) {
        RestClient db = supabase.asUser(jwt);
        List<Map<String, Object>> rows = db.get()
                .uri(u -> u.path("/rest/v1/users")
                        // Two FKs from pharmacist_applications to users (user_id, reviewed_by):
                        // without the hint PostgREST refuses the embed (PGRST201).
                        .queryParam("select", "full_name,email,avatar_url,role,"
                                + "pharmacist_applications!pharmacist_applications_user_id_fkey(status,rejection_reason),"
                                + "pharmacist_profiles(suspended)")
                        .queryParam("id", "eq." + jwt.getSubject())
                        // A rejected applicant may apply again: the newest application decides.
                        .queryParam("pharmacist_applications.order", "created_at.desc")
                        .queryParam("pharmacist_applications.limit", "1")
                        .build())
                .retrieve().body(ROWS);
        Map<String, Object> user = rows == null || rows.isEmpty() ? Map.of() : rows.get(0);
        Map<String, Object> application = first(user.get("pharmacist_applications"));
        Map<String, Object> profile = first(user.get("pharmacist_profiles"));

        String role = text(user.get("role"));
        String status = status(role, Boolean.TRUE.equals(profile.get("suspended")), text(application.get("status")));
        String reason = switch (status) {
            case "REJECTED" -> text(application.get("rejection_reason"));
            // 020 hides suspension_reason from column reads; the owner gets it through this function.
            case "SUSPENDED" -> {
                JsonNode r = db.post().uri("/rest/v1/rpc/my_suspension_reason")
                        .contentType(MediaType.APPLICATION_JSON).body(Map.of())
                        .retrieve().body(JsonNode.class);
                yield r == null || r.isNull() ? null : r.asString();
            }
            default -> null;
        };
        String email = text(user.get("email"));
        String avatar = text(user.get("avatar_url"));
        // DFOI-490: pharmacists approved before the fix (or in the SQL editor) get their portrait on the next session
        // read. Once the avatar is a photo in our bucket (the portrait, or one they chose later) this never runs again.
        if (!uploadedAvatar(avatar) && ("APPROVED".equals(status) || "SUSPENDED".equals(status))) {
            String adopted = adoptPortraitAsAvatar("user_id", jwt.getSubject(), false);
            if (adopted != null) avatar = adopted;
        }
        return new PharmacistSession(jwt.getSubject(), role, status, text(user.get("full_name")),
                email != null ? email : jwt.getClaimAsString("email"), avatar, reason);
    }

    static final String AVATARS_BUCKET = "avatars";
    private static final String AVATARS_PATH = "/storage/v1/object/public/" + AVATARS_BUCKET + "/";

    /** A photo in our avatars bucket: an adopted portrait, or one uploaded in the app. Google photos are not. */
    static boolean uploadedAvatar(String url) {
        return url != null && url.contains(AVATARS_PATH);
    }

    /**
     * DFOI-490: the portrait the Admin approved becomes {@code users.avatar_url} — on approval always, whatever
     * avatar was there (team decision 03/12/2026). Copied from the private {@code pharmacist-docs} bucket to the
     * public {@code avatars/<uid>/avatar.<ext>}, the same key the app's {@code uploadAvatarBytes} writes, with a
     * cache-bust query as the app does. Best effort: approval never fails because of the avatar.
     *
     * @param column {@code id} (one application) or {@code user_id} (the user's approved application)
     * @param always true on approval; false for the catch-up, which leaves a photo already in our bucket alone
     * @return the new avatar URL, or null when nothing was set
     */
    String adoptPortraitAsAvatar(String column, String value, boolean always) {
        try {
            RestClient admin = supabase.asAdmin();
            List<Map<String, Object>> apps = admin.get()
                    .uri(u -> u.path("/rest/v1/pharmacist_applications")
                            .queryParam("select", "user_id,portrait_path,"
                                    + "users!pharmacist_applications_user_id_fkey(avatar_url)")
                            .queryParam(column, "eq." + value)
                            .queryParam("status", "eq.APPROVED")
                            .queryParam("portrait_path", "not.is.null")
                            .queryParam("order", "created_at.desc")
                            .queryParam("limit", "1")
                            .build())
                    .retrieve().body(ROWS);
            if (apps == null || apps.isEmpty()) return null;
            String uid = text(apps.get(0).get("user_id"));
            String portrait = text(apps.get(0).get("portrait_path"));
            if (uid == null || portrait == null) return null;
            // Check before uploading: the upload writes the app's own avatars/<uid>/avatar.<ext> key.
            String current = text(first(apps.get(0).get("users")).get("avatar_url"));
            if (!always && uploadedAvatar(current)) return null;

            var file = admin.get()
                    .uri(u -> u.pathSegment("storage", "v1", "object", DOCS_BUCKET).pathSegment(portrait.split("/")).build())
                    .retrieve().toEntity(byte[].class);
            byte[] bytes = file.getBody();
            if (bytes == null || bytes.length == 0) return null;
            MediaType type = file.getHeaders().getContentType() != null
                    ? file.getHeaders().getContentType() : MediaType.IMAGE_JPEG;
            String name = "avatar." + avatarExt(portrait);
            admin.post()
                    .uri(u -> u.pathSegment("storage", "v1", "object", AVATARS_BUCKET, uid, name).build())
                    .header("x-upsert", "true")
                    .contentType(type)
                    .body(bytes)
                    .retrieve().toBodilessEntity();

            String url = avatarUrl(supabase.url(), uid, name, System.currentTimeMillis());
            Map<String, Object> patch = new HashMap<>();
            patch.put("avatar_url", url);
            patch.put("updated_at", Instant.now().toString());
            List<Map<String, Object>> updated = admin.patch()
                    .uri(u -> {
                        var b = u.path("/rest/v1/users").queryParam("id", "eq." + uid).queryParam("select", "id");
                        // Catch-up: only over the value checked above, the user may pick a photo meanwhile.
                        if (!always) b = b.queryParam("avatar_url", current == null ? "is.null" : "eq." + current);
                        return b.build();
                    })
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Prefer", "return=representation")
                    .body(patch)
                    .retrieve().body(ROWS);
            return updated == null || updated.isEmpty() ? null : url;
        } catch (RuntimeException e) {
            log.warn("[pharmacist/avatar] could not use the portrait of {}={} as avatar: {}", column, value, e.getMessage());
            return null;
        }
    }

    /** jpg/jpeg/png/webp from the stored name; anything else is saved as jpg. */
    static String avatarExt(String path) {
        int dot = path.lastIndexOf('.');
        String ext = dot < 0 ? "" : path.substring(dot + 1).toLowerCase(Locale.ROOT);
        return switch (ext) {
            case "jpeg", "png", "webp" -> ext;
            default -> "jpg";
        };
    }

    static String avatarUrl(String base, String uid, String name, long version) {
        String root = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return root + "/storage/v1/object/public/" + AVATARS_BUCKET + "/" + uid + "/" + name + "?v=" + version;
    }

    /** The status gate (BR-07): consultation endpoints call this before doing anything. */
    public void requireApproved(Jwt jwt) {
        gate(session(jwt).pharmacistStatus());
    }

    /** SDD 3.1.6 precedence — the same as {@code Auth.resolve()} in the app. */
    static String status(String role, boolean suspended, String applicationStatus) {
        if ("PHARMACIST".equals(role)) return suspended ? "SUSPENDED" : "APPROVED";
        if ("PENDING".equals(applicationStatus)) return "PENDING";
        if ("REJECTED".equals(applicationStatus)) return "REJECTED";
        return "NONE";
    }

    static void gate(String status) {
        switch (status) {
            case "APPROVED" -> { }
            case "PENDING" -> throw new HttpError(HttpStatus.FORBIDDEN, "Pending approval");
            case "SUSPENDED" -> throw new HttpError(HttpStatus.FORBIDDEN, "Suspended");
            default -> throw new HttpError(HttpStatus.FORBIDDEN, "Not a pharmacist");
        }
    }

    // -------------------------------------------------------------------------
    // DFOI-170 · application submission

    /** A validated upload: its sniffed extension and the bytes to store. */
    private record Doc(String slug, String ext, byte[] bytes) {
        String contentType() {
            return switch (ext) {
                case "png" -> "image/png";
                case "webp" -> "image/webp";
                case "pdf" -> "application/pdf";
                default -> "image/jpeg";
            };
        }
    }

    /**
     * {@code POST /api/v1/pharmacist-applications}. Every check runs before the
     * first byte reaches Storage, so a refused application leaves nothing behind;
     * if storing fails half way, what was uploaded is removed again (the SDD
     * 3.1.5.1 "known gap"). The applicant stays a PATIENT (BR-09).
     *
     * @return {@code applicationId, status}
     */
    public Map<String, String> submit(Jwt jwt, PharmacistApplicationForm f) {
        if (f == null) throw HttpError.badRequest("certificateName is required");
        String uid = jwt.getSubject();

        // Step 1 · practice details
        if (isBlank(f.certificateName())) throw HttpError.badRequest("certificateName is required");
        if (!isValidLicenceNumber(f.licenceNumber())) {
            throw HttpError.badRequest(LICENCE_NUMBER_INVALID);
        }
        // Chuyên môn không xác minh được nên app không còn hỏi; vẫn nhận nếu client cũ gửi. Rỗng → [].
        List<String> specialties = f.specialties() == null ? List.of()
                : f.specialties().stream().filter(s -> !isBlank(s)).map(String::trim).toList();
        LocalDate licenceIssuedOn = licenceIssuedOn(f.licenceIssuedOn(), LocalDate.now(VN_ZONE));
        // licence_year (deprecated) chỉ còn được suy ra từ ngày cấp, không nhận từ client.
        Integer licenceYear = licenceIssuedOn.getYear();
        Integer years = wholeNumber(f.yearsExperience(), 0, 80, "yearsExperience must be a whole number of years");
        int maxYears = LicenceRules.maxYearsSinceIssued(licenceIssuedOn, LocalDate.now(VN_ZONE));
        if (years != null && years > maxYears) {
            throw HttpError.badRequest("Số năm hành nghề không thể vượt quá số năm kể từ ngày cấp CCHN (tối đa "
                    + maxYears + " năm).");
        }
        Integer fee = wholeNumber(f.proposedFeeVnd(), 50000, Integer.MAX_VALUE,
                "proposedFeeVnd phải từ 50000 và chia hết cho 1000");
        if (fee == null || fee < 50000 || fee % 1000 != 0) {
            throw HttpError.badRequest("proposedFeeVnd phải từ 50000 và chia hết cho 1000");
        }
        if (isBlank(f.termsVersion())) throw HttpError.badRequest("termsVersion is required");

        // Step 3 · payout, raw since 019 (the QR is rebuilt from bank_bin, never uploaded)
        if (f.bankBin() == null || !BANK_BIN.matcher(f.bankBin().trim()).matches()) {
            throw HttpError.badRequest("bankBin must be a 6-digit NAPAS BIN");
        }
        if (isBlank(f.bankName())) throw HttpError.badRequest("bankName is required");
        String account = f.accountNumber() == null ? "" : f.accountNumber().replaceAll("[\\s.-]", "");
        if (!ACCOUNT.matcher(account).matches()) {
            throw HttpError.badRequest("accountNumber must be 4-19 letters or digits");
        }
        if (isBlank(f.accountHolderName())) throw HttpError.badRequest("accountHolderName is required");
        // BR-14, before any file is stored.
        if (!namesMatch(f.accountHolderName(), f.certificateName())) {
            throw HttpError.badRequest("Account holder name does not match certificate name");
        }

        // Step 2 · documents. Size is Spring's (5 MB a file, 413); type is ours.
        if (isEmpty(f.certificateFile())) throw HttpError.badRequest("certificateFile is required");
        List<MultipartFile> ids = present(f.idDocumentFiles());
        // fix #6: CCCD đủ hai mặt, theo thứ tự [mặt trước, mặt sau] — Admin và kiểm trước (DFOI-336) đọc theo thứ tự này.
        if (ids.size() < 2) throw HttpError.badRequest("Cần ảnh CCCD cả mặt trước và mặt sau.");
        if (isEmpty(f.portraitPhoto())) throw HttpError.badRequest("portraitPhoto is required");
        Doc certificate = doc("certificateFile", "cchn", f.certificateFile());
        List<Doc> idDocs = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) idDocs.add(doc("idDocumentFiles", "cccd-" + i, ids.get(i)));
        Doc portrait = doc("portraitPhoto", "chan-dung", f.portraitPhoto());
        List<Doc> extras = new ArrayList<>();
        List<MultipartFile> extraFiles = present(f.extraCertificateFiles());
        for (int i = 0; i < extraFiles.size(); i++) {
            extras.add(doc("extraCertificateFiles", "chung-chi-" + i, extraFiles.get(i)));
        }
        String pharmacyName = requiredPharmacyField(f.pharmacyName(), "Tên nhà thuốc", 150);
        String pharmacyAddress = requiredPharmacyField(f.pharmacyAddress(), "Địa chỉ nhà thuốc", 300);
        String pharmacyPhone = requiredPharmacyField(f.pharmacyPhone(), "Số điện thoại nhà thuốc", 25);
        if (!pharmacyPhone.matches("\\+?[0-9][0-9 .()-]{6,24}")) {
            throw HttpError.badRequest("Số điện thoại nhà thuốc không hợp lệ");
        }
        String pharmacyGpp = requiredPharmacyField(f.pharmacyGppNumber(), "Số GPP", 80);
        if (isEmpty(f.pharmacyLogo())) throw HttpError.badRequest("Cần tải lên logo nhà thuốc");
        if (f.pharmacyLogo().getSize() > 5 * 1024 * 1024) throw HttpError.badRequest("Logo nhà thuốc tối đa 5 MB");
        Doc pharmacyLogo = doc("pharmacyLogo", "pharmacy-logo", f.pharmacyLogo());
        if ("pdf".equals(pharmacyLogo.ext())) throw HttpError.badRequest("Logo nhà thuốc phải là ảnh JPG, PNG hoặc WEBP");

        RestClient db = supabase.asUser(jwt);
        // The unique index would catch this too, but only after the uploads.
        List<Map<String, Object>> active = db.get()
                .uri(u -> u.path("/rest/v1/pharmacist_applications")
                        .queryParam("select", "id,status,certificate_path,id_document_paths,portrait_path,extra_certificate_paths,pharmacy_logo_path")
                        .queryParam("user_id", "eq." + uid)
                        .queryParam("status", "neq.REJECTED")
                        .build())
                .retrieve().body(ROWS);
        // fix #4: Admin yêu cầu bổ sung (CHANGES_REQUESTED) → nộp lại cả form, tệp mới, cập nhật đúng hồ sơ đó về PENDING.
        Map<String, Object> resubmitting = null;
        if (active != null && !active.isEmpty()) {
            if (active.size() == 1 && "CHANGES_REQUESTED".equals(text(active.get(0).get("status")))) {
                resubmitting = active.get(0);
            } else {
                throw new HttpError(HttpStatus.CONFLICT, ALREADY_APPLIED);
            }
        }
        if (licenceTakenByOther(uid, f.licenceNumber())) throw new HttpError(HttpStatus.CONFLICT, LICENCE_TAKEN);

        List<String> uploaded = new ArrayList<>();
        try {
            String certificatePath = upload(db, uid, certificate, uploaded);
            List<String> idPaths = new ArrayList<>();
            for (Doc d : idDocs) idPaths.add(upload(db, uid, d, uploaded));
            String portraitPath = upload(db, uid, portrait, uploaded);
            List<String> extraPaths = new ArrayList<>();
            for (Doc d : extras) extraPaths.add(upload(db, uid, d, uploaded));
            String pharmacyLogoPath = upload(db, uid, pharmacyLogo, uploaded);

            // Not Map.of: the optional columns are sent as null.
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("user_id", uid);
            row.put("status", "PENDING");
            row.put("certificate_name", f.certificateName().trim());
            row.put("licence_number", LicenceRules.normalizeLicenceNumber(f.licenceNumber()));
            row.put("licence_issuer", trimOrNull(f.licenceIssuer()));
            row.put("licence_issued_on", licenceIssuedOn.toString());
            row.put("licence_year", licenceYear);
            row.put("specialties", specialties);
            row.put("workplace", pharmacyName);
            row.put("pharmacy_name", pharmacyName);
            row.put("pharmacy_address", pharmacyAddress);
            row.put("pharmacy_phone", pharmacyPhone);
            row.put("pharmacy_gpp_number", pharmacyGpp);
            row.put("pharmacy_logo_path", pharmacyLogoPath);
            row.put("years_experience", years);
            row.put("proposed_fee_vnd", fee);
            row.put("certificate_path", certificatePath);
            row.put("id_document_paths", idPaths);
            row.put("portrait_path", portraitPath);
            row.put("extra_certificate_paths", extraPaths);
            row.put("terms_version", f.termsVersion().trim());
            row.put("terms_accepted_at", Instant.now().toString());
            row.put("bank_bin", f.bankBin().trim());
            row.put("bank_name", f.bankName().trim());
            row.put("account_number", account);
            row.put("account_holder_name", f.accountHolderName().trim());

            Map<String, Object> created;
            if (resubmitting == null) {
                created = db.post()
                        .uri(u -> u.path("/rest/v1/pharmacist_applications").queryParam("select", "id,status").build())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(SupabaseClients.SINGLE_OBJECT)
                        .header("Prefer", "return=representation")
                        .body(row)
                        .retrieve().body(ROW);
            } else {
                // Service role: client không có quyền UPDATE hồ sơ của mình. Chỉ khi vẫn còn CHANGES_REQUESTED.
                String id = text(resubmitting.get("id"));
                row.remove("user_id");
                row.put("rejection_reason", null);
                List<Map<String, Object>> updated = supabase.asAdmin().patch()
                        .uri(u -> u.path("/rest/v1/pharmacist_applications")
                                .queryParam("id", "eq." + id)
                                .queryParam("user_id", "eq." + uid)
                                .queryParam("status", "eq.CHANGES_REQUESTED")
                                .queryParam("select", "id,status")
                                .build())
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Prefer", "return=representation")
                        .body(row)
                        .retrieve().body(ROWS);
                if (updated == null || updated.isEmpty()) throw new HttpError(HttpStatus.CONFLICT, ALREADY_APPLIED);
                created = updated.get(0);
                // Tệp cũ không còn được hồ sơ nào trỏ tới.
                removeQuietly(oldPaths(resubmitting));
            }
            Map<String, String> out = new LinkedHashMap<>();
            out.put("applicationId", created == null ? null : text(created.get("id")));
            out.put("status", created == null ? null : text(created.get("status")));
            return out;
        } catch (RuntimeException e) {
            removeQuietly(uploaded);
            if (e instanceof PostgrestException p && UNIQUE_VIOLATION.equals(p.getCode())) {
                throw new HttpError(HttpStatus.CONFLICT, ALREADY_APPLIED);
            }
            throw e;
        }
    }

    /**
     * Một số CCHN chỉ thuộc một người: hồ sơ chưa bị từ chối hoặc hồ sơ hành nghề của người khác đã có số này.
     * Số TEST… luôn được nhận. Đọc bằng service_role — RLS chỉ cho người gọi thấy hồ sơ của chính mình. Cùng luật với
     * {@code licence_number_available} (migration 124 của mobile, chạy trên live dưới tên 118).
     */
    private boolean licenceTakenByOther(String uid, String rawNumber) {
        String number = LicenceRules.normalizeLicenceNumber(rawNumber);
        if (LicenceRules.isTestLicenceNumber(number)) return false;
        for (String table : List.of("pharmacist_applications", "pharmacist_profiles")) {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> {
                        var b = u.path("/rest/v1/" + table)
                                .queryParam("select", "user_id")
                                .queryParam("licence_number", "eq." + number)
                                .queryParam("user_id", "neq." + uid)
                                .queryParam("limit", "1");
                        if (table.equals("pharmacist_applications")) b = b.queryParam("status", "neq.REJECTED");
                        return b.build();
                    })
                    .retrieve().body(ROWS);
            if (rows != null && !rows.isEmpty()) return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static List<String> oldPaths(Map<String, Object> row) {
        List<String> out = new ArrayList<>();
        for (String k : List.of("certificate_path", "portrait_path", "pharmacy_logo_path")) {
            if (row.get(k) instanceof String p && !p.isBlank()) out.add(p);
        }
        for (String k : List.of("id_document_paths", "extra_certificate_paths")) {
            if (row.get(k) instanceof List<?> l) l.forEach(p -> { if (p instanceof String s && !s.isBlank()) out.add(s); });
        }
        return out;
    }

    private static String requiredPharmacyField(String value, String label, int maxLength) {
        String field = trimOrNull(value);
        if (field == null || field.codePointCount(0, field.length()) > maxLength) {
            throw HttpError.badRequest(label + " là bắt buộc và tối đa " + maxLength + " ký tự");
        }
        return field;
    }

    /** Uploads under {@code <uid>/} — the first path segment is what docs_own_upload (013) checks. */
    private static String upload(RestClient db, String uid, Doc doc, List<String> uploaded) {
        String name = doc.slug() + "-" + java.util.UUID.randomUUID() + "." + doc.ext();
        db.post()
                .uri(u -> u.pathSegment("storage", "v1", "object", DOCS_BUCKET, uid, name).build())
                .contentType(MediaType.parseMediaType(doc.contentType()))
                .body(doc.bytes())
                .retrieve().toBodilessEntity();
        String path = uid + "/" + name;
        uploaded.add(path);
        return path;
    }

    /**
     * The applicant may upload but not delete (BR-13), so cleanup is the
     * service role's. ponytail: best effort — if this fails too the files stay
     * orphaned, logged; a sweep of pharmacist-docs is the upgrade if it happens.
     */
    private void removeQuietly(List<String> paths) {
        if (paths.isEmpty()) return;
        try {
            supabase.asAdmin().method(HttpMethod.DELETE)
                    .uri(u -> u.pathSegment("storage", "v1", "object", DOCS_BUCKET).build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("prefixes", paths))
                    .retrieve().toBodilessEntity();
        } catch (RuntimeException e) {
            log.warn("[pharmacist-applications] could not remove {} uploaded file(s): {}", paths.size(), e.getMessage());
        }
    }

    private static Doc doc(String field, String slug, MultipartFile file) {
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw HttpError.badRequest(field + " could not be read");
        }
        String ext = sniff(bytes);
        if (ext == null) throw HttpError.badRequest(field + " must be a JPG, PNG, WEBP or PDF");
        return new Doc(slug, ext, bytes);
    }

    /** By content, as {@code PickedDoc._sniffed} in the app: phones rename HEIC-turned-JPEG files freely. */
    static String sniff(byte[] b) {
        if (b == null) return null;
        if (starts(b, 0, 0xFF, 0xD8, 0xFF)) return "jpg";
        if (starts(b, 0, 0x89, 0x50, 0x4E, 0x47)) return "png";
        if (starts(b, 0, 'R', 'I', 'F', 'F') && starts(b, 8, 'W', 'E', 'B', 'P')) return "webp";
        if (starts(b, 0, '%', 'P', 'D', 'F')) return "pdf";
        return null;
    }

    private static boolean starts(byte[] b, int at, int... sig) {
        if (b.length < at + sig.length) return false;
        for (int i = 0; i < sig.length; i++) {
            if ((b[at + i] & 0xFF) != sig[i]) return false;
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // BR-14 — mirrors normalizeName / payoutNameMatchesCertificate in rules.dart

    /** {@code Trần Minh Khoa} → {@code TRAN MINH KHOA}: drops the DS./Dr./BS. title, folds diacritics. */
    static String normalizeName(String raw) {
        if (raw == null) return "";
        // NFC first: a decomposed "ầ" would otherwise slip past the fold table.
        String s = Normalizer.normalize(raw, Normalizer.Form.NFC).toLowerCase(Locale.ROOT).trim();
        s = s.replaceFirst("^(ds|dr|bs)[.\\s]+", "");
        StringBuilder out = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            String folded = null;
            for (String[] f : FOLD) {
                if (f[0].indexOf(c) >= 0) {
                    folded = f[1];
                    break;
                }
            }
            out.append(folded != null ? folded : String.valueOf(c));
        }
        s = out.toString().replaceAll("[^a-z0-9 ]", " ").trim();
        return s.isEmpty() ? "" : String.join(" ", s.split("\\s+")).toUpperCase(Locale.ROOT);
    }

    static boolean namesMatch(String accountHolder, String certificateName) {
        String a = normalizeName(accountHolder);
        return !a.isEmpty() && a.equals(normalizeName(certificateName));
    }

    static boolean isValidLicenceNumber(String raw) {
        return LicenceRules.isValidLicenceNumber(raw);
    }

    /**
     * Ngày cấp CCHN: bắt buộc, {@code yyyy-MM-dd}, trong [1990-01-01, hôm nay giờ VN].
     * Khớp CHECK {@code licence_issued_on} trong docs/sql/07_licence_issued_on.sql.
     */
    static LocalDate licenceIssuedOn(String raw, LocalDate todayVn) {
        if (isBlank(raw)) throw HttpError.badRequest("licenceIssuedOn is required (yyyy-MM-dd)");
        LocalDate d;
        try {
            d = LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw HttpError.badRequest("licenceIssuedOn must be a date in yyyy-MM-dd format");
        }
        if (d.isAfter(todayVn)) throw HttpError.badRequest("licenceIssuedOn cannot be in the future");
        if (d.isBefore(LicenceRules.MIN_ISSUED_ON)) {
            throw HttpError.badRequest("licenceIssuedOn cannot be before 1990-01-01");
        }
        return d;
    }

    // -------------------------------------------------------------------------
    // Admin review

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

        boolean confirmed = approve && Boolean.TRUE.equals(body.acknowledged());

        // Map.of() refuses null values, and p_notes is nullable.
        Map<String, Object> args = new HashMap<>();
        args.put("p_application", applicationId);
        // The reviewer is the verified token holder. The SQL function checks
        // their ADMIN role; this endpoint never takes an admin id from the body.
        args.put("p_admin", adminId);
        if (!confirmed) args.put("p_approve", approve);
        args.put("p_notes", body.notes());

        try {
            JsonNode status = supabase.asAdmin().post()
                    .uri(confirmed
                            ? "/rest/v1/rpc/confirm_pharmacist_application_approval"
                            : "/rest/v1/rpc/review_pharmacist_application")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(args)
                    .retrieve().body(JsonNode.class);
            String result = status == null ? null : status.asString();
            // DFOI-490: approving the application approves the portrait, which always becomes the avatar.
            if ("APPROVED".equals(result)) adoptPortraitAsAvatar("id", applicationId, true);
            return result;
        } catch (PostgrestException e) {
            HttpStatus status = classifyReviewError(e.getMessage());
            if (status == HttpStatus.BAD_GATEWAY) {
                log.error("[pharmacist/review] {}", e.getMessage());
                throw new HttpError(status, "could not review");
            }
            throw new HttpError(status, e.getMessage());
        }
    }

    public List<Map<String, Object>> getApplications(String status) {
        return fetchApplications(status, null);
    }

    public Map<String, Object> getApplication(String id) {
        var rows = fetchApplications(null, id);
        if (rows.isEmpty()) throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy hồ sơ dược sĩ");
        return rows.getFirst();
    }

    private List<Map<String, Object>> fetchApplications(String status, String id) {
        try{
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> {
                        u.path("rest/v1/pharmacist_applications");
                        u.queryParam("select", "id,status,created_at,years_experience,proposed_fee_vnd,workplace,specialties,licence_number,licence_issuer,licence_issued_on,licence_year,certificate_path,id_document_paths,extra_certificate_paths,portrait_path,pharmacy_name,pharmacy_address,pharmacy_phone,pharmacy_gpp_number,pharmacy_logo_path,precheck_status,precheck_detail,precheck_at,precheck_acknowledged_by,bank_name,account_number,account_holder_name,payment_qr_path,users!pharmacist_applications_user_id_fkey(full_name,email,avatar_url)");
                        if(status != null && !status.isBlank()){
                            u.queryParam("status", "eq." + status.toUpperCase());
                        }
                        if (id != null) u.queryParam("id", "eq." + id);
                        u.queryParam("order", "created_at.desc");
                        return u.build();
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (rows == null) return List.of();
            List<Map<String, Object>> out = new ArrayList<>(rows.size());
            for (Map<String, Object> raw : rows) {
                Map<String, Object> row = new LinkedHashMap<>(raw);
                // licence_year (deprecated): suy ra từ licence_issued_on khi có; đơn cũ (ngày cấp null) giữ năm đã lưu.
                Integer year = yearOf(row.get("licence_issued_on"));
                if (year != null) row.put("licence_year", year);
                out.add(row);
            }
            return out;
        }
        catch(PostgrestException e){
            log.error("[pharmacist/getApplications] Lỗi gọi DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "không thể lấy được danh sách đơn đăng ký");
        }
    }

    public String requestChangeApplication(String adminId, String applicationId, String notes){
        if(applicationId == null || !UUID.matcher(applicationId).matches()){
            throw HttpError.badRequest("application id must be a uuid");
        }
        if(notes == null || notes.isEmpty()){
            throw HttpError.badRequest("Lý do yêu cầu bổ sung không được để trống");
        }

        Map<String, Object> updateData = new HashMap<>();
        updateData.put("reviewed_at", OffsetDateTime.now().toString());
        updateData.put("reviewed_by", adminId);
        updateData.put("status", "CHANGES_REQUESTED");
        updateData.put("rejection_reason", notes);

        try{
            supabase.asAdmin().patch()
                    .uri(u -> u.path("/rest/v1/pharmacist_applications")
                            .queryParam("id", "eq." + applicationId)
                            .queryParam("status", "eq.PENDING")
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(updateData)
                    .retrieve()
                    .toBodilessEntity();

            return "CHANGES_REQUESTED";
        }catch(PostgrestException e){
            log.error("[pharmacist/requestChanges] Lỗi gọi DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lưu trạng thái Yêu cầu bổ sung");
        }
    }

    public Map<String, Object> getPharmacistProfiles() {
        return getPharmacistProfiles(null, null, null);
    }

    public Map<String, Object> getPharmacistProfiles(String flagStatusFilter) {
        return getPharmacistProfiles(flagStatusFilter, null, null);
    }

    public Map<String, Object> getPharmacistProfiles(
            String flagStatusFilter,
            Boolean isClinicalReviewerFilter,
            Boolean suspendedFilter) {
        String normalizedFilter = PharmacistFlagService.normalizeFlagStatusFilter(flagStatusFilter);
        try {
            List<Map<String, Object>> list = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/pharmacist_profiles")
                            // Lấy trạng thái suspend, ngày cấp CCHN và join lấy thông tin từ users (CCHN không có hạn)
                            .queryParam("select", "user_id,suspended,suspension_reason,on_duty,licence_number,licence_issued_on,specialties,workplace,years_experience,consultation_fee_vnd,is_clinical_reviewer,created_at,users(full_name,email,phone,avatar_url),pharmacies(name,needs_admin_details)")
                            .queryParam("order", "created_at.desc")
                            .build())
                    .accept(org.springframework.http.MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (list == null) list = java.util.Collections.emptyList();

            Set<String> pharmacistIds = new LinkedHashSet<>();
            for (Map<String, Object> raw : list) {
                String uid = text(raw.get("user_id"));
                if (uid != null && !uid.isBlank()) {
                    pharmacistIds.add(uid);
                }
            }

            PharmacistFlagService effectiveFlagService = flagService != null
                    ? flagService
                    : (normalizedFilter != null ? new PharmacistFlagService(supabase, null) : null);

            Map<String, PharmacistFlagService.PharmacistFlagSummary> flagSummaries =
                    effectiveFlagService != null && !pharmacistIds.isEmpty()
                            ? effectiveFlagService.getSummariesForPharmacists(pharmacistIds)
                            : Collections.emptyMap();

            int total = list.size();
            int online = 0;
            int suspended = 0;
            int totalFlagged = 0;
            double totalExp = 0;
            List<Map<String, Object>> outList = new ArrayList<>(total);

            for (Map<String, Object> raw : list) {
                Map<String, Object> row = new HashMap<>(raw);
                row.put("pharmacy", first(row.remove("pharmacies")));
                boolean isSuspended = Boolean.TRUE.equals(row.get("suspended"));
                boolean isClinicalReviewer = Boolean.TRUE.equals(row.get("is_clinical_reviewer"));
                if (Boolean.TRUE.equals(row.get("on_duty"))) online++;
                if (isSuspended) suspended++;

                Object expObj = row.get("years_experience");
                if (expObj instanceof Number n) {
                    totalExp += n.doubleValue();
                } else if (expObj instanceof String s) {
                    try { totalExp += Double.parseDouble(s); } catch (NumberFormatException ignored) {}
                }

                row.put("suspended", isSuspended);
                row.put("is_clinical_reviewer", isClinicalReviewer);

                String uid = text(row.get("user_id"));
                if (uid != null && !uid.isBlank()) {
                    row.putIfAbsent("id", uid);
                }
                if (raw.get("users") instanceof Map<?, ?> u) {
                    row.putIfAbsent("full_name", u.get("full_name"));
                    row.putIfAbsent("email", u.get("email"));
                    row.putIfAbsent("phone", u.get("phone"));
                    row.putIfAbsent("avatar_url", u.get("avatar_url"));
                }

                PharmacistFlagService.PharmacistFlagSummary summary = uid != null ? flagSummaries.get(uid) : null;
                int upheldCount30d = summary != null ? summary.upheldCount30d() : 0;
                String rowFlagStatus = summary != null ? summary.flagStatus() : PharmacistFlagService.STATUS_NONE;

                row.put("upheldCount30d", upheldCount30d);
                row.put("flagStatus", rowFlagStatus);

                if (PharmacistFlagService.STATUS_FLAGGED.equals(rowFlagStatus)) {
                    totalFlagged++;
                }

                boolean matchesFlag = normalizedFilter == null || normalizedFilter.equals(rowFlagStatus);
                boolean matchesReviewer = isClinicalReviewerFilter == null || isClinicalReviewerFilter.equals(isClinicalReviewer);
                boolean matchesSuspended = suspendedFilter == null || suspendedFilter.equals(isSuspended);
                if (matchesFlag && matchesReviewer && matchesSuspended) {
                    outList.add(row);
                }
            }

            Map<String, Object> stats = new HashMap<>();
            stats.put("total_verified", total);
            stats.put("total_online", online);
            // Tính %, làm tròn 1 chữ số thập phân
            stats.put("online_percentage", total > 0 ? Math.round((online * 100.0 / total) * 10.0) / 10.0 : 0.0);
            // Kinh nghiệm trung bình, làm tròn 1 chữ số thập phân
            stats.put("average_experience", total > 0 ? Math.round((totalExp / total) * 10.0) / 10.0 : 0.0);
            stats.put("total_suspended", suspended);
            stats.put("total_flagged", totalFlagged);

            Map<String, Object> response = new HashMap<>();
            response.put("stats", stats);
            response.put("flaggedCount", totalFlagged);
            response.put("data", outList);

            return response;

        } catch (PostgrestException e) {
            log.error("[pharmacist/getProfiles] Lỗi gọi DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lấy danh sách dược sĩ");
        }
    }

    public Map<String, Object> getPharmacistFlagDetail(String pharmacistId) {
        PharmacistFlagService svc = flagService != null ? flagService : new PharmacistFlagService(supabase, null);
        return svc.getFlagDetail(pharmacistId);
    }

    public Map<String, Object> dismissPharmacistFlag(String adminId, String pharmacistId, String reason) {
        PharmacistFlagService svc = flagService != null ? flagService : new PharmacistFlagService(supabase, null);
        return svc.dismissFlag(adminId, pharmacistId, reason);
    }

    /**
     * Tạm ngưng hoạt động của Dược sĩ
     */
    public Map<String, String> suspendPharmacist(String pharmacistId, String reason) {
        if (pharmacistId == null || !UUID.matcher(pharmacistId).matches()) {
            throw HttpError.badRequest("pharmacist id must be a uuid");
        }

        try {
            Map<String, Object> updateData = new HashMap<>();
            updateData.put("suspended", true);
            updateData.put("on_duty", false);
            if (reason != null && !reason.isBlank()) {
                updateData.put("suspension_reason", reason.trim());
            }

            supabase.asAdmin().patch()
                    .uri(u -> u.path("/rest/v1/pharmacist_profiles")
                            .queryParam("user_id", "eq." + pharmacistId)
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(updateData)
                    .retrieve()
                    .toBodilessEntity();

            return Collections.singletonMap("status", "SUSPENDED");
        } catch (PostgrestException e) {
            log.error("[pharmacist/suspendPharmacist] Lỗi: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể tạm ngưng dược sĩ");
        }
    }

    /**
     * Kích hoạt lại Dược sĩ (kèm tự động duyệt CCHN mới & đồng bộ số/nơi cấp/ngày cấp CCHN vào profile).
     * CCHN không có hạn nên không còn ghi licence_expires_on.
     */
    public Map<String, String> activatePharmacist(String pharmacistId, Map<String, Object> body) {
        if (pharmacistId == null || !UUID.matcher(pharmacistId).matches()) {
            throw HttpError.badRequest("pharmacist id must be a uuid");
        }

        try {
            Map<String, Object> profileUpdate = new HashMap<>();
            profileUpdate.put("suspended", false);
            profileUpdate.put("suspension_reason", null);

            // 1. Tìm và duyệt CCHN mới nhất từ bảng pharmacist_credentials
            String targetCredId = body != null && body.get("credential_id") instanceof String cid && !cid.isBlank() ? cid : null;
            Map<String, Object> targetCred = null;

            if (targetCredId != null) {
                List<Map<String, Object>> credList = supabase.asAdmin().get()
                        .uri(u -> u.path("/rest/v1/pharmacist_credentials")
                                .queryParam("id", "eq." + targetCredId)
                                .queryParam("user_id", "eq." + pharmacistId)
                                .build())
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(ROWS);
                if (credList != null && !credList.isEmpty()) {
                    targetCred = credList.get(0);
                }
            } else {
                // Ưu tiên tìm CCHN chưa verified
                List<Map<String, Object>> unverifiedList = supabase.asAdmin().get()
                        .uri(u -> u.path("/rest/v1/pharmacist_credentials")
                                .queryParam("user_id", "eq." + pharmacistId)
                                .queryParam("kind", "eq.CCHN")
                                .queryParam("verified", "eq.false")
                                .queryParam("order", "created_at.desc")
                                .queryParam("limit", "1")
                                .build())
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(ROWS);

                if (unverifiedList != null && !unverifiedList.isEmpty()) {
                    targetCred = unverifiedList.get(0);
                } else {
                    // Nếu không có bản ghi verified=false, lấy CCHN mới nhất
                    List<Map<String, Object>> latestList = supabase.asAdmin().get()
                            .uri(u -> u.path("/rest/v1/pharmacist_credentials")
                                    .queryParam("user_id", "eq." + pharmacistId)
                                    .queryParam("kind", "eq.CCHN")
                                    .queryParam("order", "created_at.desc")
                                    .queryParam("limit", "1")
                                    .build())
                            .accept(MediaType.APPLICATION_JSON)
                            .retrieve()
                            .body(ROWS);
                    if (latestList != null && !latestList.isEmpty()) {
                        targetCred = latestList.get(0);
                    }
                }
            }

            // 2. Phê duyệt credential và đồng bộ thông tin CCHN sang profile
            if (targetCredId != null) {
                // Nếu chỉ định credential_id cụ thể -> duyệt bản ghi đó
                supabase.asAdmin().patch()
                        .uri(u -> u.path("/rest/v1/pharmacist_credentials")
                                .queryParam("id", "eq." + targetCredId)
                                .build())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("verified", true))
                        .retrieve()
                        .toBodilessEntity();
            } else {
                // Kích hoạt lại tổng thể: Duyệt TẤT CẢ các tài liệu đang chờ duyệt (verified = false) của dược sĩ này
                supabase.asAdmin().patch()
                        .uri(u -> u.path("/rest/v1/pharmacist_credentials")
                                .queryParam("user_id", "eq." + pharmacistId)
                                .queryParam("verified", "eq.false")
                                .build())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("verified", true))
                        .retrieve()
                        .toBodilessEntity();
            }

            // Đồng bộ thông tin CCHN mới nhất vào profile (chỉ khi credential đó là CCHN)
            if (targetCred != null && LicenceRules.CCHN_KIND.equals(targetCred.get("kind"))) {
                Object credIssuedOn = targetCred.get("issued_on");
                Object credRef = targetCred.get("reference");
                Object credIssuer = targetCred.get("issuer");

                if (credIssuedOn != null && !credIssuedOn.toString().isBlank()) {
                    profileUpdate.put("licence_issued_on", credIssuedOn.toString().trim());
                }
                // Đồng bộ số CCHN và nơi cấp nếu có
                if (credRef != null && !credRef.toString().isBlank()) {
                    profileUpdate.put("licence_number", credRef.toString().trim());
                }
                if (credIssuer != null && !credIssuer.toString().isBlank()) {
                    profileUpdate.put("licence_issuer", credIssuer.toString().trim());
                }
            }

            // 3. Cập nhật profile (suspended = false, suspension_reason = null, thông tin CCHN mới)
            supabase.asAdmin().patch()
                    .uri(u -> u.path("/rest/v1/pharmacist_profiles")
                            .queryParam("user_id", "eq." + pharmacistId)
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(profileUpdate)
                    .retrieve()
                    .toBodilessEntity();

            return Collections.singletonMap("status", "ACTIVATED");
        } catch (PostgrestException e) {
            log.error("[pharmacist/activatePharmacist] Lỗi: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể kích hoạt dược sĩ");
        }
    }

    /**
     * Tạm ngưng hoặc Kích hoạt Dược sĩ (Wrapper tương thích ngược)
     */
    public Map<String, String> toggleSuspension(String pharmacistId, boolean suspend) {
        if (suspend) {
            return suspendPharmacist(pharmacistId, null);
        } else {
            return activatePharmacist(pharmacistId, null);
        }
    }

    /**
     * Lấy chi tiết hồ sơ Dược sĩ (bao gồm thông tin user và tài liệu từ application)
     */
    public Map<String, Object> getPharmacistDetail(String pharmacistId) {
        if (pharmacistId == null || !UUID.matcher(pharmacistId).matches()) {
            throw HttpError.badRequest("pharmacist id must be a uuid");
        }

        try {
            // 1. Profile + users + applications (như cũ, không còn embed credentials)
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/pharmacist_profiles")
                            .queryParam("select", "*,"
                                    + "users(id,full_name,email,phone,avatar_url),"
                                    + "pharmacies(name,address,phone,gpp_number,needs_admin_details),"
                                    + "pharmacist_applications(certificate_path,id_document_paths,portrait_path,extra_certificate_paths,bank_name,account_number,account_holder_name,payment_qr_path)")
                            .queryParam("user_id", "eq." + pharmacistId)
                            .queryParam("limit", "1")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (rows == null || rows.isEmpty()) {
                throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy thông tin dược sĩ");
            }

            // 2. Credentials của dược sĩ (query riêng theo user_id)
            List<Map<String, Object>> creds = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/pharmacist_credentials")
                            .queryParam("select", "id,kind,title,issuer,reference,issued_on,expires_on,file_path,verified,created_at")
                            .queryParam("user_id", "eq." + pharmacistId)
                            .queryParam("order", "created_at.desc.nullslast")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            // 3. Gắn cờ expired (chỉ cho credential không phải CCHN; CCHN không có hạn)
            Map<String, Object> detail = new HashMap<>(rows.get(0));
            detail.put("pharmacy", first(detail.remove("pharmacies")));
            LocalDate today = LocalDate.now(VN_ZONE);

            // select=* vẫn trả cột cũ licence_expires_on cho tới khi cột bị drop: không đưa ra ngoài.
            // TODO: bỏ dòng remove này khi đã drop pharmacist_profiles.licence_expires_on.
            detail.remove("licence_expires_on");
            detail.putIfAbsent("licence_issued_on", null);
            detail.put("is_clinical_reviewer", Boolean.TRUE.equals(detail.get("is_clinical_reviewer")));

            List<Map<String, Object>> credsOut = new ArrayList<>();
            if (creds != null) {
                for (Map<String, Object> item : creds) {
                    Map<String, Object> c = new HashMap<>(item);
                    boolean cchn = LicenceRules.CCHN_KIND.equals(c.get("kind"));
                    c.put("expired", !cchn && isExpired(c.get("expires_on"), today));
                    credsOut.add(c);
                }
            }
            detail.put("pharmacist_credentials", credsOut);

            return detail;
        } catch (PostgrestException e) {
            log.error("[pharmacist/getPharmacistDetail] Lỗi DB: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể lấy chi tiết dược sĩ");
        }
    }

    /** Năm của một cột date (yyyy-MM-dd...), {@code null} nếu thiếu hoặc không đọc được. */
    private static Integer yearOf(Object date) {
        if (date == null) return null;
        String s = date.toString();
        if (s.length() < 10) return null;
        try {
            return LocalDate.parse(s.substring(0, 10)).getYear();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static boolean isExpired(Object expiresOn, LocalDate today){
        if(expiresOn == null){
            return false;
        }
        String s = expiresOn.toString();
        if(s.length() < 10){
            return false;
        }

        try{
            return LocalDate.parse(s.substring(0, 10)).isBefore(today);
        }catch(DateTimeParseException e){
            log.warn("[pharmacist/isExpired] expires_on không hợp lệ: {}", s);
            return false;
        }
    }

    /**
     * Kiểm tra một user có phải là ADMIN hay không (đọc trực tiếp từ DB)
     */
    public boolean isAdmin(String userId) {
        if (userId == null || userId.isBlank()) return false;
        try {
            List<Map<String, Object>> res = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/users")
                            .queryParam("id", "eq." + userId)
                            .queryParam("select", "role")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            return res != null && !res.isEmpty() && "ADMIN".equals(res.get(0).get("role"));
        } catch (Exception e) {
            log.error("[pharmacist/isAdmin] Lỗi check admin cho {}: {}", userId, e.getMessage());
            return false;
        }
    }

    /**
     * Kiểm tra user có quyền Clinical Reviewer (Dược sĩ kiểm duyệt chuyên môn) hay không
     * Bắt buộc: is_clinical_reviewer = true VÀ suspended != true.
     */
    public boolean isClinicalReviewer(String userId) {
        if (userId == null || userId.isBlank()) return false;
        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/pharmacist_profiles")
                            .queryParam("user_id", "eq." + userId)
                            .queryParam("select", "is_clinical_reviewer,suspended")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);
            if (rows == null || rows.isEmpty()) return false;
            Map<String, Object> profile = rows.get(0);
            return Boolean.TRUE.equals(profile.get("is_clinical_reviewer"))
                    && !Boolean.TRUE.equals(profile.get("suspended"));
        } catch (Exception e) {
            log.error("[pharmacist/isClinicalReviewer] Lỗi check reviewer cho {}: {}", userId, e.getMessage());
            return false;
        }
    }

    /**
     * Admin cấp hoặc thu hồi quyền Clinical Reviewer cho Dược sĩ (AC1)
     */
    public Map<String, Object> updateClinicalReviewer(String pharmacistId, boolean isReviewer) {
        if (pharmacistId == null || !UUID.matcher(pharmacistId).matches()) {
            throw HttpError.badRequest("pharmacist id must be a uuid");
        }

        try {
            List<Map<String, Object>> rows = supabase.asAdmin().get()
                    .uri(u -> u.path("/rest/v1/pharmacist_profiles")
                            .queryParam("user_id", "eq." + pharmacistId)
                            .queryParam("select", "user_id,suspended")
                            .build())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(ROWS);

            if (rows == null || rows.isEmpty()) {
                throw new HttpError(HttpStatus.NOT_FOUND, "Không tìm thấy hồ sơ dược sĩ");
            }

            boolean suspended = Boolean.TRUE.equals(rows.get(0).get("suspended"));
            if (isReviewer && suspended) {
                throw HttpError.badRequest("Không thể cấp quyền kiểm duyệt cho dược sĩ đang bị tạm ngưng");
            }

            supabase.asAdmin().patch()
                    .uri(u -> u.path("/rest/v1/pharmacist_profiles")
                            .queryParam("user_id", "eq." + pharmacistId)
                            .build())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("is_clinical_reviewer", isReviewer))
                    .retrieve()
                    .toBodilessEntity();

            log.info("[pharmacist/reviewer-audit] Cập nhật is_clinical_reviewer={} cho dược sĩ {}", isReviewer, pharmacistId);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("pharmacist_id", pharmacistId);
            result.put("is_clinical_reviewer", isReviewer);
            result.put("status", "SUCCESS");
            return result;
        } catch (HttpError e) {
            throw e;
        } catch (PostgrestException e) {
            log.error("[pharmacist/updateClinicalReviewer] Lỗi cập nhật: {}", e.getMessage());
            throw new HttpError(HttpStatus.BAD_GATEWAY, "Không thể cập nhật quyền kiểm duyệt dược sĩ");
        }
    }

    /** The SQL function signals refusals by raising. Anything else is ours, and a 502. */
    public static HttpStatus classifyReviewError(String message) {
        if (message.contains("application not found")) return HttpStatus.NOT_FOUND;
        if (message.contains("already reviewed")) return HttpStatus.CONFLICT;
        if (message.contains("precheck not passed")) return HttpStatus.CONFLICT;
        return HttpStatus.BAD_GATEWAY;
    }


    // -------------------------------------------------------------------------

    /** Optional whole number in [min, max]; blank means absent. */
    private static Integer wholeNumber(String raw, int min, int max, String message) {
        if (isBlank(raw)) return null;
        try {
            int v = Integer.parseInt(raw.trim());
            if (v < min || v > max) throw HttpError.badRequest(message);
            return v;
        } catch (NumberFormatException e) {
            throw HttpError.badRequest(message);
        }
    }

    /** PostgREST embeds a to-one as an object and a to-many as an array; take either. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> first(Object embedded) {
        if (embedded instanceof Map<?, ?> m) return (Map<String, Object>) m;
        if (embedded instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        return Map.of();
    }

    private static List<MultipartFile> present(List<MultipartFile> files) {
        return files == null ? List.of() : files.stream().filter(f -> !isEmpty(f)).toList();
    }

    private static boolean isEmpty(MultipartFile f) {
        return f == null || f.isEmpty();
    }

    private static String text(Object v) {
        return v instanceof String s ? s : null;
    }

    private static String trimOrNull(String s) {
        return isBlank(s) ? null : s.trim();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
