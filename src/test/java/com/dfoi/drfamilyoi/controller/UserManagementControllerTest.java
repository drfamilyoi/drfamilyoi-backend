package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.BannedUserFilter;
import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.service.UserManagementService;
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

import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(UserManagementController.class)
@Import({SecurityConfig.class, UserManagementService.class, BannedUserFilter.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "supabase.secret-key=sb_secret_test"
})
class UserManagementControllerTest {

    static final String ADMIN = "00000000-0000-0000-0000-0000000000ad";
    static final String PATIENT = "11111111-1111-1111-1111-111111111111";
    static final String PHARMACIST = "22222222-2222-2222-2222-222222222222";
    static final String SESSION_ID = "33333333-3333-3333-3333-333333333333";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    PharmacistService pharmacists;
    @MockitoBean
    FcmClient fcm;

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
        when(pharmacists.isAdmin(PATIENT)).thenReturn(false);
        when(fcm.send(any())).thenReturn(true);
    }

    private String as(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    @Test
    void banUserRefusesNonAdmin() throws Exception {
        mvc.perform(post("/admin/users/" + PATIENT + "/ban")
                        .header("Authorization", as(PATIENT))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Vi phạm\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void banUserSuccessWithActiveSessionCancelled() throws Exception {
        // 1. Get user check
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/users?id=eq." + PATIENT)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":\"" + PATIENT + "\",\"full_name\":\"Nguyễn Văn A\",\"role\":\"PATIENT\"}]", MediaType.APPLICATION_JSON));

        // 2. Patch user table in DB
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/users?id=eq." + PATIENT)))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // 3. Put to Supabase Auth Admin
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/auth/v1/admin/users/" + PATIENT)))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        // 4. Query active consultation sessions
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/consultation_sessions")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":\"" + SESSION_ID + "\",\"pharmacist_id\":\"" + PHARMACIST + "\",\"topic\":\"Tư vấn\",\"status\":\"ACTIVE\"}]", MediaType.APPLICATION_JSON));

        // 5. Patch active consultation sessions to CANCELLED
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/consultation_sessions")))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        // 6. Query pharmacist fcm_token
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/users?id=eq." + PHARMACIST)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":\"" + PHARMACIST + "\",\"fcm_token\":\"ph-token-123\"}]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/users/" + PATIENT + "/ban")
                        .header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Lạm dụng spam đơn tư vấn\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.cancelled_sessions_count", is(1)));
    }

    @Test
    void unbanUserSuccess() throws Exception {
        // 1. Get user check
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/users?id=eq." + PATIENT)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":\"" + PATIENT + "\",\"full_name\":\"Nguyễn Văn A\",\"banned_at\":\"2026-10-19T10:00:00Z\"}]", MediaType.APPLICATION_JSON));

        // 2. Put to Supabase Auth Admin (unban: ban_duration = none)
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/auth/v1/admin/users/" + PATIENT)))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        // 3. Patch user table in DB (banned_at = null, ban_reason = null)
        db.expect(requestTo(org.hamcrest.Matchers.containsString("/rest/v1/users?id=eq." + PATIENT)))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/users/" + PATIENT + "/unban")
                        .header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.message", is("Đã gỡ cấm tài khoản người dùng thành công")));
    }
}
