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

class HanoiCertificateLookupTest {
    private static final String LICENCE = "00123/HNO-CCHND";
    private static final String HOLDER = "Nguyễn Minh An";
    private static final String ROW = """
            {"data":{"Số chứng chỉ":"00123/HNO-CCHND","Họ và tên":"Nguyễn Minh An",
                     "Phạm vi hành nghề":"Bán lẻ thuốc","Tình trạng":"Hoạt động"}}
            """;
    private final RestClient.Builder builder = RestClient.builder().baseUrl("https://suckhoethudo.vn");
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final HanoiCertificateLookup lookup = new HanoiCertificateLookup(builder.build());

    private ApplicationPrecheck.Check search(String rows) {
        server.expect(method(HttpMethod.GET))
                .andExpect(queryParam("search", "00123%2FHNO-CCHND"))
                .andExpect(queryParam("page", "1"))
                .andExpect(queryParam("limit", "9"))
                .andExpect(headerDoesNotExist("Authorization"))
                .andRespond(withSuccess("{\"success\":true,\"data\":[" + rows + "]}", MediaType.APPLICATION_JSON));
        var result = lookup.check(LICENCE, HOLDER);
        server.verify();
        return result;
    }

    @Test void matchingRecord() {
        var result = search(ROW);
        assertEquals("PASSED", result.status());
        assertTrue(result.extracted().contains("Bán lẻ thuốc"));
    }

    @Test void otherNumberInFuzzyResults() {
        assertEquals("NEEDS_REVIEW", search(ROW.replace("00123", "0123")).status());
    }

    @Test void otherHolder() {
        assertEquals("NEEDS_REVIEW", search(ROW.replace("Minh An", "Minh Ân")).status());
    }

    @Test void medicalScope() {
        assertEquals("NEEDS_REVIEW", search(ROW.replace("Bán lẻ thuốc", "Khám bệnh chuyên khoa nội")).status());
    }

    @Test void inactiveRecord() {
        assertEquals("NEEDS_REVIEW", search(ROW.replace("Hoạt động", "Không hoạt động")).status());
    }

    @Test void ambiguous() {
        assertEquals("NEEDS_REVIEW", search(ROW + "," + ROW).status());
    }

    @Test void empty() {
        assertEquals("NEEDS_REVIEW", search("").status());
    }

    @Test void schemaChanged() {
        assertTrue(search("{\"data\":{}}").reason().contains("Chưa đọc được"));
    }

    @Test void unavailable() {
        server.expect(method(HttpMethod.GET)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        assertEquals("NEEDS_REVIEW", lookup.check(LICENCE, HOLDER).status());
        server.verify();
    }

    @Test void invalidInputsDoNotSendARequest() {
        assertEquals("NEEDS_REVIEW", lookup.check("", HOLDER).status());
        assertEquals("NEEDS_REVIEW", lookup.check(LICENCE, " ").status());
        assertTrue(HanoiCertificateLookup.handles("Sở Y tế TP. Hà Nội"));
        assertFalse(HanoiCertificateLookup.handles("Sở Y tế Hà Nam"));
        server.verify();
    }
}
