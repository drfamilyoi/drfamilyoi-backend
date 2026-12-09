package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.common.LicenceRules;
import com.dfoi.drfamilyoi.service.ApplicationPrecheck.Check;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Pattern;

/** One search in Medinet's CCHN-DƯỢC category. Names stay local. */
@Component
public class HcmCertificateLookup {
    private static final int PAGE_SIZE = 10;
    private static final int MAX_BYTES = 256_000;
    private static final String LABEL = "Danh mục CCHN dược TP.HCM";
    private static final Pattern SUMMARY = Pattern.compile("\"([^\"]+)\"\\s*\\(\\s*(\\d{1,9}) kết quả\\b",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern ISSUER = Pattern.compile("(?:(?:SO Y TE|SYT) )?(?:TP ?)?(?:HO CHI MINH|HCMC?|SAI ?GON)");
    private final RestClient portal;

    public HcmCertificateLookup() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(4));
        portal = RestClient.builder().baseUrl("https://tracuu.medinet.org.vn").requestFactory(factory).build();
    }

    HcmCertificateLookup(RestClient portal) {
        this.portal = portal;
    }

    static boolean handles(String issuer) {
        return ISSUER.matcher(ApplicationPrecheck.issuerKey(issuer)).matches();
    }

    public Check check(String licence, String holder) {
        String number = LicenceRules.normalizeLicenceNumber(licence);
        String name = tidy(holder);
        String entered = (number == null ? "" : number) + " · " + name;
        if (number == null || !number.matches("[0-9]{1,6}/[A-ZĐ0-9-]{3,32}") || name.isBlank()) {
            return review("Cần số CCHN và họ tên hợp lệ để tra cứu.", entered, null);
        }
        try {
            return portal.post().uri("/chungchihanhngheduoc").contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_HTML)
                    .body(Map.of("key_word", number, "checked", 1, "page", 1, "results_per_page", PAGE_SIZE))
                    .exchange((request, response) -> {
                        MediaType type = response.getHeaders().getContentType();
                        if (!response.getStatusCode().is2xxSuccessful() || type == null || !MediaType.TEXT_HTML.isCompatibleWith(type)) {
                            return unavailable(entered);
                        }
                        byte[] bytes = response.getBody().readNBytes(MAX_BYTES + 1);
                        if (bytes.length > MAX_BYTES) return unavailable(entered);
                        return compare(new String(bytes, StandardCharsets.UTF_8), number, name, entered);
                    });
        } catch (RestClientException | IllegalArgumentException e) {
            return unavailable(entered);
        }
    }

    private Check compare(String markup, String number, String name, String entered) {
        var page = Jsoup.parseBodyFragment(markup);
        var summaries = page.select("p[title=Điều kiện lọc dữ liệu]");
        if (summaries.size() != 1) return unavailable(entered);
        var summary = SUMMARY.matcher(tidy(summaries.get(0).text()));
        if (!summary.find() || !number.equals(summary.group(1))) return unavailable(entered);
        int total = Integer.parseInt(summary.group(2));
        if (total > PAGE_SIZE) return review("Nhiều kết quả, cần đối chiếu trực tiếp trên Medinet.", entered, null);
        var cards = page.select(".coso-chungchihanhngheduoc");
        if (cards.size() != total) return unavailable(entered);

        Check match = null;
        for (Element card : cards) {
            var titles = card.select(".card-title");
            if (titles.size() != 1) return unavailable(entered);
            Element title = titles.get(0);
            Element certificate = title.selectFirst("> span");
            if (certificate == null || certificate.text().isBlank()) return unavailable(entered);
            if (!number.equalsIgnoreCase(tidy(certificate.text()))) continue;
            if (match != null) return review("Có nhiều bản ghi trùng số CCHN.", entered, null);

            String listedName = tidy(title.ownText());
            var statuses = card.select("i.fa-info-circle + span");
            String status = statuses.size() == 1 ? tidy(statuses.get(0).text()) : "";
            String evidence = String.join(" · ", number, listedName, status);
            if (!name.equalsIgnoreCase(listedName)) {
                match = review("Cần đối chiếu họ tên.", entered, evidence);
            } else if (!status.equalsIgnoreCase("Đang hoạt động")) {
                match = review("Cần kiểm tra tình trạng hành nghề.", entered, evidence);
            } else {
                match = new Check("hcmRegistry", LABEL, ApplicationPrecheck.PASSED,
                        "Khớp số CCHN, họ tên và trạng thái đang hoạt động trên Medinet.", entered, evidence);
            }
        }
        return match != null ? match : review("Chưa tìm thấy số CCHN trên Medinet.", entered, null);
    }

    private static String tidy(String value) {
        return value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFC).replaceAll("(?U)\\s+", " ").strip();
    }

    private static Check review(String reason, String entered, String evidence) {
        return new Check("hcmRegistry", LABEL, ApplicationPrecheck.NEEDS_REVIEW, reason, entered, evidence);
    }

    private static Check unavailable(String entered) {
        return review("Chưa đọc được kết quả từ Medinet. Có thể chạy lại.", entered, null);
    }
}
