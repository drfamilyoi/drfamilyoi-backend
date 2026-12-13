package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.common.LicenceRules;
import com.dfoi.drfamilyoi.service.ApplicationPrecheck.Check;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/** One filtered request to the public certificate catalogue used by suckhoethudo.vn/data-lookup. */
@Component
public class HanoiCertificateLookup {
    private static final int LIMIT = 9;
    private final RestClient portal;

    public HanoiCertificateLookup() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(4));
        portal = RestClient.builder().baseUrl("https://suckhoethudo.vn")
                .requestFactory(factory).build();
    }

    HanoiCertificateLookup(RestClient portal) {
        this.portal = portal;
    }

    /** Standalone single-applicant check: two UTF-8 lines on stdin, no application or database access. */
    public static void main(String[] args) throws IOException {
        var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        Check result = new HanoiCertificateLookup().check(input.readLine(), input.readLine());
        var output = new java.io.PrintWriter(System.out, true, StandardCharsets.UTF_8);
        output.println(result.status() + " — " + result.reason());
        if (result.extracted() != null) output.println(result.extracted());
    }

    static boolean handles(String issuer) {
        return Set.of("SO Y TE HA NOI", "SYT HA NOI", "HA NOI").contains(ApplicationPrecheck.issuerKey(issuer));
    }

    public Check check(String licence, String holder) {
        String number = LicenceRules.normalizeLicenceNumber(licence);
        String entered = String.join(" · ", licence == null ? "" : licence, holder == null ? "" : holder);
        if (number == null || !number.matches("[0-9]{1,6}/[A-ZĐ0-9-]{3,32}") || clean(holder).isBlank()) {
            return review("Cần số CCHN và họ tên hợp lệ để tra cứu.", entered, null);
        }
        try {
            JsonNode response = portal.get().uri(u -> u.path("/api/datasets/cchn/records")
                    .queryParam("page", 1).queryParam("limit", LIMIT).queryParam("search", "{number}")
                    .queryParam("sort_by", "id").queryParam("sort_dir", "ASC").build(number))
                    .retrieve().body(JsonNode.class);
            if (response == null || !response.path("success").asBoolean(false) || !response.path("data").isArray()) {
                return unavailable(entered);
            }
            JsonNode rows = response.path("data");
            if (rows.size() >= LIMIT || response.path("meta").path("total_pages").asInt(0) > 1) {
                return review("Nhiều kết quả, cần đối chiếu trực tiếp trên cổng.", entered, null);
            }
            JsonNode found = null;
            for (JsonNode row : rows) {
                JsonNode data = row.path("data");
                String listedNumber = field(data, "Số chứng chỉ");
                if (listedNumber.isBlank()) return unavailable(entered);
                if (!number.equals(LicenceRules.normalizeLicenceNumber(listedNumber))) continue;
                if (found != null) return review("Có nhiều bản ghi trùng số CCHN.", entered, null);
                found = data;
            }
            if (found == null) return review("Chưa tìm thấy số CCHN trong danh mục này.", entered, null);
            String listedName = field(found, "Họ và tên");
            String scope = field(found, "Phạm vi hành nghề");
            String status = field(found, "Tình trạng");
            String evidence = String.join(" · ", field(found, "Số chứng chỉ"), listedName, scope, status);
            if (!clean(listedName).equals(clean(holder))) return review("Cần đối chiếu họ tên.", entered, evidence);
            if (!clean(status).equals("hoạt động")) return review("Cần kiểm tra tình trạng hành nghề.", entered, evidence);
            if (!clean(scope).matches("^(dược sĩ|hành nghề dược|bán lẻ thuốc|bán buôn thuốc)(\\b.*)?$")) {
                return review("Cần đối chiếu phạm vi hành nghề dược.", entered, evidence);
            }
            return new Check("hanoiRegistry", "Danh mục CCHN Hà Nội", ApplicationPrecheck.PASSED,
                    "Khớp số CCHN và họ tên trong danh mục.", entered, evidence);
        } catch (RestClientException e) {
            return unavailable(entered);
        }
    }

    private static String field(JsonNode data, String key) {
        JsonNode value = data.path(key);
        return value.isString() ? value.asString("").strip() : "";
    }

    private static String clean(String text) {
        return text == null ? "" : Normalizer.normalize(text, Normalizer.Form.NFC)
                .strip().replaceAll("(?U)\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static Check review(String reason, String entered, String evidence) {
        return new Check("hanoiRegistry", "Danh mục CCHN Hà Nội", ApplicationPrecheck.NEEDS_REVIEW,
                reason, entered, evidence);
    }

    private static Check unavailable(String entered) {
        return review("Chưa đọc được dữ liệu từ cổng. Có thể chạy lại.", entered, null);
    }
}
