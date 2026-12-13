package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.cache.JsonCache;
import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.service.AdminPharmacyService;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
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
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdminPharmacyController.class)
@Import({SecurityConfig.class, AdminPharmacyService.class, ConsultationRpc.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class AdminPharmacyControllerTest {
    private static final String ID = "11111111-1111-1111-1111-111111111111";
    private static final String ADMIN = "Bearer admin";
    private static final String PHARMACIST = "Bearer pharmacist";

    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean PharmacistService pharmacists;
    @MockitoBean SupabaseClients supabase;
    @MockitoBean JsonCache cache;
    @MockitoBean com.dfoi.drfamilyoi.service.OrderService orders;
    MockRestServiceServer db;

    @BeforeEach
    void setup() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(decoder.decode("admin")).thenReturn(jwt("admin"));
        when(decoder.decode("pharmacist")).thenReturn(jwt("pharmacist"));
        when(pharmacists.isAdmin("admin")).thenReturn(true);
        when(supabase.asAdmin()).thenAnswer(invocation -> real.asAdmin());
    }

    @Test
    void pharmacistCannotMoveTheirOwnAssignmentOrReadAdminOrders() throws Exception {
        mvc.perform(put("/admin/pharmacists/{id}/pharmacy", ID).header("Authorization", PHARMACIST)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"pharmacyId\":\"" + ID + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/admin/orders/{id}", ID).header("Authorization", PHARMACIST))
                .andExpect(status().isForbidden());
        verifyNoInteractions(supabase);
    }

    @Test
    void addressOnlyEditKeepsMissingLegacyFieldsAndInvalidatesS31() throws Exception {
        db.expect(queryParam("id", "eq." + ID))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.address").value("99 Trần Phú"))
                .andExpect(jsonPath("$.phone").doesNotExist())
                .andRespond(withSuccess("[{\"address\":\"99 Trần Phú\"}]", MediaType.APPLICATION_JSON));

        mvc.perform(multipart(HttpMethod.PUT, "/admin/pharmacies/{id}", ID).header("Authorization", ADMIN)
                        .param("address", "99 Trần Phú"))
                .andExpect(status().isOk());
        db.verify();
        verify(cache).bump("dir:generation");
    }

    @Test
    void adminOrderFiltersUseVietnamDaysAndExposeNoWriteRoute() throws Exception {
        db.expect(queryParam("created_at", "gte.2026-11-24T17:00:00Z", "lt.2026-11-26T17:00:00Z"))
                .andExpect(queryParam("pharmacy_id", "eq." + ID))
                .andExpect(queryParam("status", "eq.DELIVERED"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("Content-Range", "*/0"));

        mvc.perform(get("/admin/orders").header("Authorization", ADMIN).param("pharmacyId", ID)
                        .param("from", "2026-11-25").param("to", "2026-11-26").param("status", "DELIVERED"))
                .andExpect(status().isOk());
        mvc.perform(put("/admin/orders/{id}", ID).header("Authorization", ADMIN))
                .andExpect(status().isMethodNotAllowed());
        db.verify();
    }

    @Test
    void summaryRoutesRequireAdminAndPreserveTheOrderDateFilters() throws Exception {
        mvc.perform(get("/admin/pharmacies/summary").header("Authorization", PHARMACIST))
                .andExpect(status().isForbidden());
        mvc.perform(get("/admin/orders/summary").header("Authorization", PHARMACIST))
                .andExpect(status().isForbidden());
        verifyNoInteractions(supabase);

        db.expect(requestTo("https://example.supabase.co/rest/v1/rpc/admin_pharmacy_summary"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"active\":5,\"inactive\":0,\"needsDetails\":2}", MediaType.APPLICATION_JSON));
        db.expect(requestTo(startsWith("https://example.supabase.co/rest/v1/rpc/admin_order_summary?")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(queryParam("p_pharmacy", ID))
                .andExpect(queryParam("p_from", "2026-11-24T17:00:00Z"))
                .andExpect(queryParam("p_until", "2026-11-25T17:00:00Z"))
                .andRespond(withSuccess("{\"pending\":1,\"awaitingPayment\":2,\"cannotFulfil\":0}", MediaType.APPLICATION_JSON));

        mvc.perform(get("/admin/pharmacies/summary").header("Authorization", ADMIN))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.needsDetails").value(2));
        mvc.perform(get("/admin/orders/summary").header("Authorization", ADMIN).param("pharmacyId", ID)
                        .param("from", "2026-11-25").param("to", "2026-11-25"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.awaitingPayment").value(2));
        db.verify();
    }

    private static Jwt jwt(String user) {
        return Jwt.withTokenValue(user).header("alg", "ES256").subject(user).claim("aud", "authenticated").build();
    }
}
