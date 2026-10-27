package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.drug.DrugAdminService;
import com.dfoi.drfamilyoi.drug.DrugImportService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** DFOI-21 admin drug endpoints over a scripted PostgREST. */
@WebMvcTest(DrugAdminController.class)
@Import({SecurityConfig.class, DrugAdminService.class, DrugImportService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "supabase.secret-key=sb_secret_test"
})
class DrugAdminControllerTest {

    static final String ADMIN = "00000000-0000-0000-0000-0000000000ad";
    static final String USER = "00000000-0000-0000-0000-00000000000a";
    static final String DRUG = "44444444-4444-4444-4444-444444444444";
    static final String HEADER = "so_dang_ky,ten_thuoc,hoat_chat_chinh,is_active,ngay_cap_so_dang_ky\n";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    PharmacistService pharmacists;

    MockRestServiceServer db;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
        when(pharmacists.isAdmin(ADMIN)).thenReturn(true);
        when(pharmacists.isAdmin(USER)).thenReturn(false);
    }

    private String as(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    private static MockMultipartFile csv(String body) {
        return new MockMultipartFile("file", "drugs.csv", "text/csv", body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void everyEndpointRefusesNonAdmin() throws Exception {
        String auth = as(USER);
        mvc.perform(get("/admin/drugs").header("Authorization", auth)).andExpect(status().isForbidden());
        mvc.perform(get("/admin/drugs/stats").header("Authorization", auth)).andExpect(status().isForbidden());
        mvc.perform(get("/admin/drugs/" + DRUG).header("Authorization", auth)).andExpect(status().isForbidden());
        mvc.perform(put("/admin/drugs/" + DRUG).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"ten_thuoc\":\"x\"}")).andExpect(status().isForbidden());
        mvc.perform(patch("/admin/drugs/" + DRUG + "/active").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"isActive\":false}")).andExpect(status().isForbidden());
        mvc.perform(multipart("/admin/drugs/import").file(csv(HEADER)).header("Authorization", auth)).andExpect(status().isForbidden());
        mvc.perform(get("/admin/drugs/import/template").header("Authorization", auth)).andExpect(status().isForbidden());
    }

    @Test
    void listIsPaginatedOnTheServerAndReportsTheTotal() throws Exception {
        db.expect(requestTo(containsString("/rest/v1/commercial_drugs")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":\"" + DRUG + "\",\"ten_thuoc\":\"Panadol\"}]", MediaType.APPLICATION_JSON)
                        .header("Content-Range", "20-39/45"));
        mvc.perform(get("/admin/drugs").param("page", "2").param("size", "500").param("search", "a,(b)*")
                        .header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.page", is(2)))
                .andExpect(jsonPath("$.size", is(100)))             // size bị chặn ở 100
                .andExpect(jsonPath("$.total_items", is(45)))
                .andExpect(jsonPath("$.total_pages", is(1)));
        db.verify();
    }

    @Test
    void listSupportsFilteringByStatusAndClassification() throws Exception {
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        containsString("/rest/v1/commercial_drugs"),
                        containsString("is_het_han=eq.true"),
                        containsString("phan_loai_thuoc_enum=eq.1"))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":\"" + DRUG + "\",\"ten_thuoc\":\"Panadol\"}]", MediaType.APPLICATION_JSON)
                        .header("Content-Range", "0-0/4886"));
        mvc.perform(get("/admin/drugs")
                        .param("isHetHan", "true")
                        .param("phanLoaiThuoc", "ETC")
                        .header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.total_items", is(4886)))
                .andExpect(jsonPath("$.total_pages", is(245)));
        db.verify();
    }

    @Test
    void listRejectsSortColumnsOutsideTheWhitelist() throws Exception {
        mvc.perform(get("/admin/drugs").param("sortBy", "id;drop table x").header("Authorization", as(ADMIN)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void detailReturnsDrugWithDetailsAndMonograph() throws Exception {
        db.expect(requestTo(containsString("/rest/v1/commercial_drugs?id=eq." + DRUG)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":\"" + DRUG + "\",\"ten_thuoc\":\"Panadol\",\"details\":[{\"indications\":\"Giam dau\"}],\"monograph\":{\"indications\":\"Ha sot\"}}]", MediaType.APPLICATION_JSON));
        mvc.perform(get("/admin/drugs/" + DRUG).header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(DRUG)))
                .andExpect(jsonPath("$.ten_thuoc", is("Panadol")))
                .andExpect(jsonPath("$.details.indications", is("Giam dau")))
                .andExpect(jsonPath("$.monograph.indications", is("Ha sot")));
        db.verify();
    }

    @Test
    void putWritesOnlyWhitelistedFieldsAndIgnoresIdAndCreatedAt() throws Exception {
        db.expect(requestTo(containsString("/rest/v1/commercial_drugs?id=eq." + DRUG)))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(content().string(containsString("\"ten_thuoc\":\"Panadol Extra\"")))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("created_at"))))
                .andRespond(withSuccess("[{\"id\":\"" + DRUG + "\",\"ten_thuoc\":\"Panadol Extra\"}]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/commercial_drugs?id=eq." + DRUG)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":\"" + DRUG + "\",\"ten_thuoc\":\"Panadol Extra\"}]", MediaType.APPLICATION_JSON));
        mvc.perform(put("/admin/drugs/" + DRUG).header("Authorization", as(ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"x\",\"created_at\":\"2020-01-01\",\"ten_thuoc\":\"Panadol Extra\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ten_thuoc", is("Panadol Extra")));
        db.verify();
    }

    @Test
    void putUpdatesBothCommercialDrugAndDetails() throws Exception {
        db.expect(requestTo(containsString("/rest/v1/commercial_drugs?id=eq." + DRUG)))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(content().string(containsString("\"ten_thuoc\":\"Panadol Extra\"")))
                .andRespond(withSuccess("[{\"id\":\"" + DRUG + "\",\"ten_thuoc\":\"Panadol Extra\"}]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/commercial_drug_details?on_conflict=commercial_drug_id")))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("\"indications\":\"Giam dau, ha sot\"")))
                .andExpect(content().string(containsString("\"commercial_drug_id\":\"" + DRUG + "\"")))
                .andRespond(withSuccess("", MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/commercial_drugs?id=eq." + DRUG)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":\"" + DRUG + "\",\"ten_thuoc\":\"Panadol Extra\",\"details\":{\"indications\":\"Giam dau, ha sot\"}}]", MediaType.APPLICATION_JSON));

        mvc.perform(put("/admin/drugs/" + DRUG).header("Authorization", as(ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ten_thuoc\":\"Panadol Extra\",\"details\":{\"indications\":\"Giam dau, ha sot\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ten_thuoc", is("Panadol Extra")))
                .andExpect(jsonPath("$.details.indications", is("Giam dau, ha sot")));
        db.verify();
    }

    @Test
    void putRejectsUnknownFieldsBadTypesAndBlankRequiredFields() throws Exception {
        String auth = as(ADMIN);
        mvc.perform(put("/admin/drugs/" + DRUG).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"x\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/admin/drugs/" + DRUG).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"ngay_cap_so_dang_ky\":\"31/01/2024\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/admin/drugs/" + DRUG).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"is_active\":\"yes\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/admin/drugs/" + DRUG).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"ten_thuoc\":\"  \"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/admin/drugs/" + DRUG).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content("{\"so_dang_ky\":\"8.9311E+11\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void activeSetsOnlyIsActiveAndNeverDeletes() throws Exception {
        db.expect(requestTo(containsString("/rest/v1/commercial_drugs?id=eq." + DRUG)))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(content().string("{\"is_active\":false}"))
                .andRespond(withSuccess("[{\"id\":\"" + DRUG + "\",\"is_active\":false}]", MediaType.APPLICATION_JSON));
        mvc.perform(patch("/admin/drugs/" + DRUG + "/active").header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"isActive\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.is_active", is(false)));
        db.verify();
        mvc.perform(patch("/admin/drugs/" + DRUG + "/active").header("Authorization", as(ADMIN))
                .contentType(MediaType.APPLICATION_JSON).content("{\"isActive\":\"false\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void importInsertsNewRowsAndRejectsBadAndDuplicateRowsWithReasons() throws Exception {
        String body = HEADER
                + "VD-12345-11,Paracetamol,Paracetamol,true,2024-01-31\n"        // hợp lệ, mới
                + "8.9311E+11,Thuốc khoa học,,,\n"                              // dạng khoa học
                + "VD-12345-11,Trùng trong file,,,\n"                           // trùng dòng 2
                + ",Thiếu số đăng ký,,,\n"                                      // thiếu so_dang_ky
                + "VD-99999-99,,,,\n"                                           // thiếu ten_thuoc
                + "VD-77777-77,Sai ngày,,,31/01/2024\n";                        // sai ngày
        db.expect(requestTo(containsString("/rest/v1/rpc/import_drug_batch")))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("\"so_dang_ky\":\"VD-12345-11\"")))
                .andRespond(withSuccess("[{\"row\":2,\"so_dang_ky\":\"VD-12345-11\",\"success\":true,\"is_new\":true}]", MediaType.APPLICATION_JSON));
        mvc.perform(multipart("/admin/drugs/import").file(csv(body)).header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_rows", is(6)))
                .andExpect(jsonPath("$.created", is(1)))
                .andExpect(jsonPath("$.updated", is(0)))
                .andExpect(jsonPath("$.rejected", is(5)))
                .andExpect(jsonPath("$.rejected_rows[0].row", is(3)))
                .andExpect(jsonPath("$.rejected_rows[0].reason", containsString("khoa học")))
                .andExpect(jsonPath("$.rejected_rows[1].reason", containsString("trùng với dòng 2")))
                .andExpect(jsonPath("$.rejected_rows[2].reason", containsString("Thiếu so_dang_ky")))
                .andExpect(jsonPath("$.rejected_rows[3].reason", containsString("Thiếu ten_thuoc")))
                .andExpect(jsonPath("$.rejected_rows[4].reason", containsString("yyyy-MM-dd")));
        db.verify();
    }

    @Test
    void importUpdatesExistingRowsKeepingBlankCellsOut() throws Exception {
        String body = HEADER + "VN-1111-11,Augmentin mới,,,\n";
        db.expect(requestTo(containsString("/rest/v1/rpc/import_drug_batch")))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("\"so_dang_ky\":\"VN-1111-11\"")))
                .andExpect(content().string(containsString("\"ten_thuoc\":\"Augmentin mới\"")))
                .andRespond(withSuccess("[{\"row\":2,\"so_dang_ky\":\"VN-1111-11\",\"success\":true,\"is_new\":false}]", MediaType.APPLICATION_JSON));
        mvc.perform(multipart("/admin/drugs/import").file(csv(body)).header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created", is(0)))
                .andExpect(jsonPath("$.updated", is(1)))
                .andExpect(jsonPath("$.rejected", is(0)));
        db.verify();
    }

    @Test
    void importRejectsAnAmbiguousSoDangKyThatAlreadyRepeatsInTheDatabase() throws Exception {
        db.expect(requestTo(containsString("/rest/v1/rpc/import_drug_batch")))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("[{\"row\":2,\"so_dang_ky\":\"VN-1111-11\",\"success\":false,\"error\":\"so_dang_ky đang trùng ở 2 bản ghi trong cơ sở dữ liệu\"}]",
                        MediaType.APPLICATION_JSON));
        mvc.perform(multipart("/admin/drugs/import").file(csv(HEADER + "VN-1111-11,Augmentin,,,\n")).header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updated", is(0)))
                .andExpect(jsonPath("$.rejected", is(1)))
                .andExpect(jsonPath("$.rejected_rows[0].reason", containsString("2 bản ghi")));
        db.verify();
    }

    @Test
    void importRefusesFilesOverTheRowLimitBeforeWritingAnything() throws Exception {
        StringBuilder big = new StringBuilder(HEADER);
        for (int i = 1; i <= 10001; i++) big.append("VD-").append(i).append("-11,T").append(i).append(",,,\n");
        mvc.perform(multipart("/admin/drugs/import").file(csv(big.toString())).header("Authorization", as(ADMIN)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("10001")))
                .andExpect(jsonPath("$.error", containsString("10000")));
        db.verify();   // không có request nào tới DB
    }

    @Test
    void importValidatesDetailColumnsAndLengthLimits() throws Exception {
        String customHeader = "so_dang_ky,ten_thuoc,indications\n";
        String body = customHeader
                + "VD-11111-11,Thuoc 1,\"" + "A".repeat(20001) + "\"\n"
                + "VD-" + "B".repeat(50) + "-11,Thuoc 2,Chi tiet hop le\n";
        mvc.perform(multipart("/admin/drugs/import").file(csv(body)).header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rejected", is(2)))
                .andExpect(jsonPath("$.rejected_rows[0].reason", containsString("dài quá 20000")))
                .andExpect(jsonPath("$.rejected_rows[1].reason", containsString("dài quá 50")));
        db.verify();
    }

    @Test
    void importValidatesTheHeaderAgainstTheTemplate() throws Exception {
        String auth = as(ADMIN);
        mvc.perform(multipart("/admin/drugs/import").file(csv("ten_thuoc,hoat_chat_chinh\nA,B\n")).header("Authorization", auth))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("so_dang_ky")));
        mvc.perform(multipart("/admin/drugs/import").file(csv("so_dang_ky,ten_thuoc,la_cot_la\nA,B,C\n")).header("Authorization", auth))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("la_cot_la")));
        mvc.perform(multipart("/admin/drugs/import").file(csv(HEADER)).header("Authorization", auth))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart("/admin/drugs/import").file(new MockMultipartFile("file", "x.csv", "text/csv", new byte[]{'a', ',', (byte) 0xC3, (byte) 0x28, '\n'}))
                .header("Authorization", auth)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error", containsString("UTF-8")));
    }

    @Test
    void templateDownloadStartsWithBomAndTheDbColumnNames() throws Exception {
        byte[] body = mvc.perform(get("/admin/drugs/import/template").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        String text = new String(body, StandardCharsets.UTF_8);
        org.junit.jupiter.api.Assertions.assertTrue(text.startsWith("\uFEFFso_dang_ky,ten_thuoc,"));
    }

    @Test
    void statsReturnsFromRpcWhenAvailable() throws Exception {
        db.expect(requestTo(containsString("/rest/v1/rpc/get_drug_stats")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"total\":55005,\"active\":54800,\"inactive\":205,\"expired\":120}", MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/drugs/stats").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total", is(55005)))
                .andExpect(jsonPath("$.active", is(54800)))
                .andExpect(jsonPath("$.inactive", is(205)))
                .andExpect(jsonPath("$.expired", is(120)))
                .andExpect(jsonPath("$.expired_or_withdrawn", is(120)));
        db.verify();
    }

    @Test
    void statsFallsBackToHeadCountsWhenRpcFails() throws Exception {
        // 1. RPC trả về 404 (chưa tạo function trong DB)
        db.expect(requestTo(containsString("/rest/v1/rpc/get_drug_stats")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withResourceNotFound());

        // 2. Fallback: HEAD đếm total
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        containsString("/rest/v1/commercial_drugs"),
                        org.hamcrest.Matchers.not(containsString("is_active")),
                        org.hamcrest.Matchers.not(containsString("is_het_han")))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/55005"));

        // 3. Fallback: HEAD đếm active
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        containsString("/rest/v1/commercial_drugs"),
                        containsString("is_active=eq.true"))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/54800"));

        // 4. Fallback: HEAD đếm expired (chỉ is_het_han=eq.true)
        db.expect(requestTo(org.hamcrest.Matchers.allOf(
                        containsString("/rest/v1/commercial_drugs"),
                        containsString("is_het_han=eq.true"))))
                .andExpect(method(HttpMethod.HEAD))
                .andRespond(withSuccess().header("Content-Range", "*/120"));

        mvc.perform(get("/admin/drugs/stats").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total", is(55005)))
                .andExpect(jsonPath("$.active", is(54800)))
                .andExpect(jsonPath("$.inactive", is(205)))
                .andExpect(jsonPath("$.expired", is(120)))
                .andExpect(jsonPath("$.expired_or_withdrawn", is(120)));
        db.verify();
    }
}
