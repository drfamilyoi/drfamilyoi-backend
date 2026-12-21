package com.dfoi.drfamilyoi.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class HcmCertificateLookupTest {
    private static final String NUMBER = "0123/CCHN-D-SYT-HCM";
    private static final String NAME = "Trần Minh An";
    private final RestClient.Builder builder = RestClient.builder().baseUrl("https://tracuu.medinet.org.vn");
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final HcmCertificateLookup lookup = new HcmCertificateLookup(builder.build());

    private static String card(String number, String holder, String status) {
        return """
                <div class="coso-chungchihanhngheduoc">
                  <h5 class="card-title"><i></i>%s<br><span>%s</span><span> - [date]</span></h5>
                  <p><i class="fa fa-info-circle"></i><span>%s</span></p>
                </div>""".formatted(holder, number, status);
    }

    private ApplicationPrecheck.Check search(int count, String... cards) {
        String html = "<p title=\"Điều kiện lọc dữ liệu\">&nbsp;\"" + NUMBER + "\" (<span>" + count
                + " kết\n quả, nhập từ khoá</span>)</p>" + String.join("", cards);
        server.expect(requestTo("https://tracuu.medinet.org.vn/chungchihanhngheduoc"))
                .andExpect(method(HttpMethod.POST)).andExpect(headerDoesNotExist("Authorization"))
                .andExpect(content().json("""
                    {"key_word":"0123/CCHN-D-SYT-HCM","checked":1,"page":1,"results_per_page":10}
                    """, org.springframework.test.json.JsonCompareMode.STRICT))
                .andRespond(withSuccess(html.getBytes(java.nio.charset.StandardCharsets.UTF_8), MediaType.TEXT_HTML));
        var result = lookup.check(NUMBER, NAME);
        server.verify();
        return result;
    }

    @Test void matchUsesOnlyTheExactCard() {
        var result = search(2, card("1" + NUMBER, "Người khác", "Ngừng hoạt động"), card(NUMBER, NAME, "Đang hoạt động"));
        assertEquals("PASSED", result.status());
        assertEquals(NUMBER + " · " + NAME + " · Đang hoạt động", result.extracted());
    }

    @Test void similarNumberNeverContributesNameOrStatus() {
        var result = search(2, card("1" + NUMBER, NAME, "Đang hoạt động"), card(NUMBER, "Trần Minh Ân", "Đang hoạt động"));
        assertEquals("NEEDS_REVIEW", result.status());
        assertTrue(result.reason().contains("họ tên"));
    }

    @Test void inactiveRecordNeedsAdminReview() {
        var result = search(1, card(NUMBER, NAME, "Ngừng hoạt động"));
        assertEquals("NEEDS_REVIEW", result.status());
        assertTrue(result.extracted().contains("Ngừng hoạt động"));
    }

    @Test void duplicateNumberNeedsAdminReview() {
        String same = card(NUMBER, NAME, "Đang hoạt động");
        assertEquals("NEEDS_REVIEW", search(2, same, same).status());
    }

    @Test void noRecordNeedsAdminReview() {
        assertTrue(search(0).reason().contains("Chưa tìm thấy"));
    }

    @Test void additionalPagesAreNotRequested() {
        assertTrue(search(11).reason().contains("Nhiều kết quả"));
    }

    @Test void unexpectedPageIsUnavailable() {
        assertTrue(search(1).reason().contains("Chưa đọc được"));
    }

    @Test void outageLetsTheRestOfThePrecheckFinish() {
        server.expect(method(HttpMethod.POST)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        assertEquals("NEEDS_REVIEW", lookup.check(NUMBER, NAME).status());
        server.verify();
    }

    @Test void issuerRoutingAndInvalidInput() {
        for (String issuer : new String[]{"Sở Y tế TP.HCM", "Sở Y tế Thành phố Hồ Chí Minh", "SYT TPHCM", "HCMC"}) {
            assertTrue(HcmCertificateLookup.handles(issuer), issuer);
        }
        assertFalse(HcmCertificateLookup.handles("Sở Y tế Hà Nội"));
        assertEquals("NEEDS_REVIEW", lookup.check("", NAME).status());
        server.verify();
    }
}
