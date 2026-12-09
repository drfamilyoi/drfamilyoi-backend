package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.ai.AiProperties;
import com.dfoi.drfamilyoi.ai.ApplicationOcrPrompt;
import com.dfoi.drfamilyoi.ai.GeminiClient;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.service.ApplicationPrecheck.CchnText;
import com.dfoi.drfamilyoi.service.ApplicationPrecheck.Check;
import com.dfoi.drfamilyoi.service.ApplicationPrecheck.Entered;
import com.dfoi.drfamilyoi.service.ApplicationPrecheck.IdText;
import com.dfoi.drfamilyoi.service.ApplicationPrecheck.StoredFile;
import com.dfoi.drfamilyoi.supabase.PostgrestException;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * DFOI-336: runs the pre-check of pharmacist applications. pg_cron calls {@code POST /jobs/application-prechecks}
 * every minute; {@code claim_application_prechecks()} (migration 118) hands over PENDING applications not yet
 * checked. Files come from Storage with the service key, the CCHN and CCCD go to Gemini, the rules are
 * {@link ApplicationPrecheck}. The Admin re-runs one with {@link #recheck}.
 */
@Service
public class ApplicationPrecheckService {

    private static final Logger log = LoggerFactory.getLogger(ApplicationPrecheckService.class);
    private static final ParameterizedTypeReference<List<Map<String, Object>>> ROWS = new ParameterizedTypeReference<>() {};
    private static final Pattern UUID = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$", Pattern.CASE_INSENSITIVE);
    static final String SELECT = "id,status,precheck_claimed_at,certificate_name,licence_number,licence_issuer,licence_issued_on,"
            + "licence_year,certificate_path,id_document_paths,portrait_path,extra_certificate_paths";
    private static final int MAX_TEXT = 200;

    /** lost = result dropped because the row was resubmitted meanwhile; errors = left RUNNING after an outage. */
    public record Outcome(int claimed, int passed, int needsReview, int failed, int lost, int errors) {
    }

    record Result(String status, Map<String, Object> detail) {
    }

    private final SupabaseClients supabase;
    private final GeminiClient gemini;
    private final AiProperties ai;
    private final ObjectMapper json;
    private final HanoiCertificateLookup hanoi;
    private final HcmCertificateLookup hcm;

    public ApplicationPrecheckService(SupabaseClients supabase, GeminiClient gemini, AiProperties ai, ObjectMapper json,
                                      HanoiCertificateLookup hanoi, HcmCertificateLookup hcm) {
        this.supabase = supabase;
        this.gemini = gemini;
        this.ai = ai;
        this.json = json;
        this.hanoi = hanoi;
        this.hcm = hcm;
    }

    /** @throws PostgrestException when the claim fails (the job endpoint answers 502) */
    public Outcome runDue() {
        List<Map<String, Object>> apps = supabase.asAdmin().post()
                .uri("/rest/v1/rpc/claim_application_prechecks")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of())
                .retrieve().body(ROWS);
        if (apps == null) apps = List.of();
        int passed = 0, review = 0, failed = 0, lost = 0, errors = 0;
        for (Map<String, Object> app : apps) {
            try {
                Result r = check(app);
                if (!save(app, r)) {
                    lost++;
                    continue;
                }
                switch (r.status()) {
                    case ApplicationPrecheck.PASSED -> passed++;
                    case ApplicationPrecheck.NEEDS_REVIEW -> review++;
                    default -> failed++;
                }
            } catch (RuntimeException e) {
                // Left RUNNING: the claim takes it again after 10 minutes.
                log.error("[jobs/application-prechecks] {} failed: {}", app.get("id"), e.toString());
                errors++;
            }
        }
        return new Outcome(apps.size(), passed, review, failed, lost, errors);
    }

    /**
     * {@code POST /admin/pharmacist-applications/{id}/precheck}: run now, PENDING applications only, and not while
     * another run (the job, or a double click) holds it. Returns only a result that was actually saved.
     */
    public Map<String, Object> recheck(String id) {
        if (id == null || !UUID.matcher(id).matches()) throw HttpError.badRequest("application id must be a uuid");
        Map<String, Object> claim = new LinkedHashMap<>();
        claim.put("precheck_status", "RUNNING");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        claim.put("precheck_claimed_at", now.toString());
        String stale = now.minus(10, ChronoUnit.MINUTES).toString();
        List<Map<String, Object>> rows = supabase.asAdmin().patch()
                .uri(u -> u.path("/rest/v1/pharmacist_applications")
                        .queryParam("id", "eq." + id)
                        .queryParam("status", "eq.PENDING")
                        .queryParam("or", "(precheck_status.is.null,precheck_status.neq.RUNNING,precheck_claimed_at.lt." + stale + ")")
                        .queryParam("select", SELECT)
                        .build())
                .contentType(MediaType.APPLICATION_JSON)
                .header("Prefer", "return=representation")
                .body(claim)
                .retrieve().body(ROWS);
        if (rows == null || rows.isEmpty()) {
            throw new HttpError(HttpStatus.CONFLICT, "Chỉ chạy lại được hồ sơ đang chờ duyệt và không đang được kiểm");
        }
        Result r = check(rows.get(0));
        if (!save(rows.get(0), r)) {
            throw new HttpError(HttpStatus.CONFLICT, "Hồ sơ vừa được kiểm hoặc nộp lại ở nơi khác — tải lại để xem kết quả");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("precheck_status", r.status());
        out.put("precheck_detail", r.detail());
        return out;
    }

    Result check(Map<String, Object> app) {
        String certificatePath = text(app.get("certificate_path"));
        List<String> idPaths = strings(app.get("id_document_paths"));
        String portraitPath = text(app.get("portrait_path"));
        List<String> extraPaths = strings(app.get("extra_certificate_paths"));

        List<StoredFile> files = new ArrayList<>();
        StoredFile certificate = ApplicationPrecheck.blank(certificatePath) ? null : stored("CCHN", certificatePath);
        if (certificate != null) files.add(certificate);
        List<StoredFile> ids = new ArrayList<>();
        for (int i = 0; i < idPaths.size(); i++) {
            String label = i == 0 ? "CCCD mặt trước" : i == 1 ? "CCCD mặt sau" : "CCCD #" + (i + 1);
            ids.add(stored(label, idPaths.get(i)));
        }
        files.addAll(ids);
        if (!ApplicationPrecheck.blank(portraitPath)) files.add(stored("Ảnh chân dung", portraitPath));
        for (int i = 0; i < extraPaths.size(); i++) files.add(stored("Chứng chỉ bổ sung #" + (i + 1), extraPaths.get(i)));

        Entered entered = new Entered(text(app.get("certificate_name")), text(app.get("licence_number")),
                text(app.get("licence_issuer")), date(app.get("licence_issued_on")), integer(app.get("licence_year")));

        CchnText cchn = null;
        IdText id = null;
        if (ai.configured() && certificate != null && certificate.bytes() != null) {
            try {
                cchn = readCchn(certificate);
                id = cchn == null || !cchn.isLicence() ? null : readId(ids);
            } catch (RuntimeException e) {
                log.warn("[precheck] OCR failed for {}: {}", app.get("id"), e.getMessage());
                cchn = null;
                id = null;
            }
        }

        List<Check> checks = new ArrayList<>();
        checks.add(ApplicationPrecheck.count(certificatePath, idPaths, portraitPath));
        checks.add(ApplicationPrecheck.format(files));
        checks.add(ApplicationPrecheck.licenceFormat(entered.licenceNumber(), cchn));
        checks.addAll(ApplicationPrecheck.content(entered, cchn, id));
        if (HanoiCertificateLookup.handles(entered.issuer())) {
            checks.add(hanoi.check(entered.licenceNumber(), entered.certificateName()));
        } else if (HcmCertificateLookup.handles(entered.issuer())) {
            checks.add(hcm.check(entered.licenceNumber(), entered.certificateName()));
        }

        Map<String, Object> ocr = new LinkedHashMap<>();
        ocr.put("certificate", cchn);
        ocr.put("idCard", id);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("checks", checks);
        detail.put("ocr", ocr);
        return new Result(ApplicationPrecheck.overall(checks), detail);
    }

    /** False when the row is no longer RUNNING: resubmitted meanwhile, the newer run owns it. */
    boolean save(Map<String, Object> app, Result r) {
        Instant claimedAt = java.time.OffsetDateTime.parse(text(app.get("precheck_claimed_at"))).toInstant();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("precheck_status", r.status());
        body.put("precheck_detail", r.detail());
        body.put("precheck_at", Instant.now().toString());
        List<Map<String, Object>> rows = supabase.asAdmin().patch()
                .uri(u -> u.path("/rest/v1/pharmacist_applications")
                        .queryParam("id", "eq." + app.get("id"))
                        .queryParam("precheck_status", "eq.RUNNING")
                        .queryParam("precheck_claimed_at", "eq." + claimedAt)
                        .queryParam("select", "id")
                        .build())
                .contentType(MediaType.APPLICATION_JSON)
                .header("Prefer", "return=representation")
                .body(body)
                .retrieve().body(ROWS);
        return rows != null && !rows.isEmpty();
    }

    private StoredFile stored(String label, String path) {
        return new StoredFile(label, path, download(path));
    }

    /** Null when the object is not in Storage (400 or 404); any other failure is an outage and propagates. */
    byte[] download(String path) {
        try {
            return supabase.asAdmin().get()
                    .uri(u -> u.pathSegment("storage", "v1", "object", PharmacistService.DOCS_BUCKET)
                            .pathSegment(path.split("/")).build())
                    .retrieve().body(byte[].class);
        } catch (PostgrestException e) {
            int status = e.getStatus().value();
            if (status == 400 || status == 404) return null;
            throw e;
        }
    }

    private CchnText readCchn(StoredFile f) {
        String mime = mime(f.bytes());
        if (mime == null) return null;
        return cchn(json.readTree(gemini.readImage(ApplicationOcrPrompt.CCHN_SYSTEM, ApplicationOcrPrompt.CCHN_USER,
                mime, f.bytes(), ApplicationOcrPrompt.CCHN_SCHEMA)));
    }

    /** The first ID photo read as the front of a card (it has the name); else the first one read at all. */
    private IdText readId(List<StoredFile> ids) {
        IdText first = null;
        for (StoredFile f : ids) {
            String mime = f.bytes() == null ? null : mime(f.bytes());
            if (mime == null) continue;
            IdText t = idCard(json.readTree(gemini.readImage(ApplicationOcrPrompt.ID_SYSTEM, ApplicationOcrPrompt.ID_USER,
                    mime, f.bytes(), ApplicationOcrPrompt.ID_SCHEMA)));
            if (t.isIdCard() && !t.fullName().isEmpty()) return t;
            if (first == null) first = t;
        }
        return first;
    }

    /** An empty or malformed Gemini reply is an outage (NEEDS_REVIEW upstream), never "not a licence" (FAILED). */
    static CchnText cchn(JsonNode n) {
        if (!n.isObject() || !n.path("isLicence").isBoolean()) throw new IllegalStateException("unreadable OCR reply");
        return new CchnText(n.path("isLicence").asBoolean(false), s(n, "issuer"), s(n, "licenceNumber"),
                s(n, "fullName"), s(n, "dateOfBirth"), s(n, "idNumber"), s(n, "issuedOn"), s(n, "degree"), s(n, "scope"));
    }

    static IdText idCard(JsonNode n) {
        if (!n.isObject() || !n.path("isIdCard").isBoolean()) throw new IllegalStateException("unreadable OCR reply");
        return new IdText(n.path("isIdCard").asBoolean(false), s(n, "idNumber"), s(n, "fullName"), s(n, "dateOfBirth"));
    }

    private static String s(JsonNode n, String field) {
        String t = n.path(field).isString() ? n.path(field).asString("").strip() : "";
        return t.length() > MAX_TEXT ? t.substring(0, MAX_TEXT) : t;
    }

    private static String mime(byte[] bytes) {
        String ext = PharmacistService.sniff(bytes);
        if (ext == null) return null;
        return switch (ext) {
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            case "pdf" -> "application/pdf";
            default -> "image/jpeg";
        };
    }

    private static String text(Object v) {
        return v == null ? null : v.toString();
    }

    private static List<String> strings(Object v) {
        if (!(v instanceof List<?> list)) return List.of();
        return list.stream().filter(x -> x != null && !x.toString().isBlank()).map(Object::toString).toList();
    }

    private static LocalDate date(Object v) {
        if (v == null) return null;
        try {
            return LocalDate.parse(v.toString().substring(0, Math.min(10, v.toString().length())));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static Integer integer(Object v) {
        return v instanceof Number n ? n.intValue() : null;
    }
}
