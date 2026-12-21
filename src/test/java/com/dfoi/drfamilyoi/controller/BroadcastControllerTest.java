package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.service.BroadcastService;
import com.dfoi.drfamilyoi.service.PharmacistService;
import com.dfoi.drfamilyoi.service.UserManagementService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(BroadcastController.class)
@Import({SecurityConfig.class, BroadcastService.class, UserManagementService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
        "supabase.secret-key=sb_secret_test"
})
class BroadcastControllerTest {

    static final String ADMIN = "00000000-0000-0000-0000-0000000000ad";
    static final String PATIENT = "11111111-1111-1111-1111-111111111111";
    static final String BROADCAST_ID = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";

    static final String USER_OK = "22222222-2222-4222-8222-222222222221";
    static final String USER_NO_TOKEN = "22222222-2222-4222-8222-222222222222";
    static final String USER_UNREGISTERED = "22222222-2222-4222-8222-222222222223";
    static final String USER_TEMP_ERROR = "22222222-2222-4222-8222-222222222224";

    static final String CREATED_JSON = """
            {
              "id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
              "title": "Lịch bảo trì hệ thống",
              "body": "Hệ thống bảo trì từ 23:00 hôm nay.",
              "target_audience": "ALL",
              "created_by": "00000000-0000-0000-0000-0000000000ad",
              "status": "SENDING",
              "created_at": "2026-10-30T12:00:00Z"
            }
            """;

    static final String SEND_BODY = "{\"title\":\"Lịch bảo trì hệ thống\",\"body\":\"Hệ thống bảo trì từ 23:00 hôm nay.\",\"audience\":\"ALL\"}";

    @Autowired
    MockMvc mvc;

    @Autowired
    BroadcastService broadcastService;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    PharmacistService pharmacists;
    @MockitoBean
    FcmClient fcm;

    MockRestServiceServer db;
    JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, json);
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
        when(pharmacists.isAdmin(ADMIN)).thenReturn(true);
        when(pharmacists.isAdmin(PATIENT)).thenReturn(false);
        broadcastService.setUserPageSize(500);
    }

    private String as(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    private static String user(String id, String role, String token) {
        return "{\"id\":\"" + id + "\",\"role\":\"" + role + "\",\"fcm_token\":"
                + (token == null ? "null" : "\"" + token + "\"") + ",\"banned_at\":null,\"deleted_at\":null}";
    }

    /** Một trang users theo offset (trang cuối luôn là trang rỗng vì service chỉ dừng khi nhận trang rỗng). */
    private void expectUsersPage(int offset, String jsonArray) {
        db.expect(requestTo(allOf(containsString("/rest/v1/users?"), endsWith("&offset=" + offset))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(jsonArray, MediaType.APPLICATION_JSON));
    }

    /** Các request đầu của POST /admin/broadcasts: đóng broadcast bỏ dở, kiểm tra SENDING, tạo bản ghi. */
    private void expectSendPreamble() {
        db.expect(requestTo(containsString("/rest/v1/broadcasts?status=eq.SENDING&created_at=lt.")))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess());
        db.expect(requestTo(containsString("/rest/v1/broadcasts?select=id&status=eq.SENDING&limit=1")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(containsString("/rest/v1/broadcasts?select=*")))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(CREATED_JSON, MediaType.APPLICATION_JSON));
    }

    private void expectFinalUpdate() {
        db.expect(requestTo("https://example.supabase.co/rest/v1/broadcasts?id=eq." + BROADCAST_ID))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess());
    }

    @Test
    void nonAdminReceives403OnAllEndpoints() throws Exception {
        String auth = as(PATIENT);
        mvc.perform(get("/admin/broadcasts/preview").param("audience", "ALL").header("Authorization", auth))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/broadcasts").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"body\":\"B\",\"audience\":\"ALL\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/admin/broadcasts").header("Authorization", auth))
                .andExpect(status().isForbidden());
        mvc.perform(get("/admin/broadcasts/" + BROADCAST_ID).header("Authorization", auth))
                .andExpect(status().isForbidden());
        mvc.perform(put("/admin/broadcasts/" + BROADCAST_ID).header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"body\":\"B\",\"audience\":\"ALL\",\"scheduled_at\":\"2030-01-01T10:00:00+07:00\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/broadcasts/" + BROADCAST_ID + "/cancel").header("Authorization", auth))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidAudienceOrTitleOrBodyReturns400() throws Exception {
        String auth = as(ADMIN);

        mvc.perform(get("/admin/broadcasts/preview").param("audience", "FREE_TIER").header("Authorization", auth))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/admin/broadcasts").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Thông báo\",\"body\":\"Nội dung\",\"audience\":\"ADMIN\"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/admin/broadcasts").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"   \",\"body\":\"Nội dung\",\"audience\":\"ALL\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/admin/broadcasts").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "A".repeat(66), "body", "Nội dung", "audience", "ALL"))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/admin/broadcasts").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "Tiêu đề", "body", "B".repeat(241), "audience", "ALL"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void sendBroadcastExcludesAdminAndHandlesSkippedUnregisteredAndTempFailure() throws Exception {
        // Lấy người nhận theo nhiều trang (pageSize = 3); offset tăng theo số dòng thực nhận
        broadcastService.setUserPageSize(3);
        expectSendPreamble();

        expectUsersPage(0, "[" + user(USER_OK, "PATIENT", "tok-ok") + ","
                + user(USER_NO_TOKEN, "PATIENT", null) + ","
                + user(ADMIN, "ADMIN", "tok-admin") + "]");
        expectUsersPage(3, "[" + user(USER_UNREGISTERED, "PHARMACIST", "tok-unreg") + ","
                + user(USER_TEMP_ERROR, "PHARMACIST", "tok-503") + "]");
        expectUsersPage(5, "[]");
        expectInboxInsert();

        when(fcm.send(argThat(n -> n != null && "tok-ok".equals(n.token())))).thenReturn(true);
        when(fcm.send(argThat(n -> n != null && "tok-unreg".equals(n.token())))).thenReturn(false);
        when(fcm.send(argThat(n -> n != null && "tok-503".equals(n.token()))))
                .thenThrow(new FcmClient.RetryableFailure(503, 0));

        // Chỉ xóa token của user UNREGISTERED, và chỉ khi token trong DB vẫn là token cũ; KHÔNG xóa user lỗi tạm 503
        db.expect(requestTo("https://example.supabase.co/rest/v1/users?id=eq." + USER_UNREGISTERED + "&fcm_token=eq.tok-unreg"))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(content().json("{\"fcm_token\":null}"))
                .andRespond(withSuccess());

        // Deliveries: có mã lỗi, KHÔNG chứa token
        db.expect(requestTo("https://example.supabase.co/rest/v1/broadcast_deliveries"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(allOf(
                        containsString("\"error_code\":\"UNREGISTERED\""),
                        containsString("\"error_code\":\"HTTP_503\""),
                        containsString("\"status\":\"SKIPPED\""),
                        containsString("\"status\":\"SUCCESS\""),
                        not(containsString("tok-")))))
                .andRespond(withSuccess());
        expectFinalUpdate();

        MvcResult res = mvc.perform(post("/admin/broadcasts")
                        .header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(SEND_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(BROADCAST_ID)))
                .andExpect(jsonPath("$.status", is("COMPLETED")))
                .andExpect(jsonPath("$.total_targets", is(4)))
                .andExpect(jsonPath("$.success_count", is(1)))
                .andExpect(jsonPath("$.failure_count", is(2)))
                .andExpect(jsonPath("$.skipped_count", is(1)))
                .andReturn();

        JsonNode root = json.readTree(res.getResponse().getContentAsString());
        int sum = root.path("success_count").asInt() + root.path("failure_count").asInt()
                + root.path("skipped_count").asInt();
        assertEquals(root.path("total_targets").asInt(), sum, "success + failure + skipped phải bằng total_targets");

        ArgumentCaptor<Notification> notifCaptor = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, times(3)).send(notifCaptor.capture());
        for (Notification n : notifCaptor.getAllValues()) {
            assertEquals("BROADCAST", n.data().get("type"));
            assertEquals("SYSTEM_ANNOUNCEMENT", n.data().get("category"));
            assertEquals(BROADCAST_ID, n.data().get("broadcast_id"));
            // Never the medication alarm channel.
            assertEquals("general", n.channel());
        }
        db.verify();
    }

    @Test
    void whenNothingIsSentBecauseFcmIsMisconfiguredStatusIsFailedAndFcmIsNotRetriedPerUser() throws Exception {
        expectSendPreamble();
        expectUsersPage(0, "[" + user(USER_OK, "PATIENT", "tok-1") + "," + user(USER_TEMP_ERROR, "PATIENT", "tok-2") + "]");
        expectUsersPage(2, "[]");
        expectInboxInsert();

        // Lỗi hệ thống (thiếu FCM_SERVICE_ACCOUNT_JSON): không phải lỗi của người nhận -> không xóa token nào
        when(fcm.send(argThat(n -> n != null))).thenThrow(new IllegalStateException("FCM_SERVICE_ACCOUNT_JSON is not set"));

        db.expect(requestTo("https://example.supabase.co/rest/v1/broadcast_deliveries"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("\"error_code\":\"FCM_UNAVAILABLE\"")))
                .andRespond(withSuccess());
        expectFinalUpdate();

        mvc.perform(post("/admin/broadcasts")
                        .header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(SEND_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("FAILED")))
                .andExpect(jsonPath("$.total_targets", is(2)))
                .andExpect(jsonPath("$.success_count", is(0)))
                .andExpect(jsonPath("$.failure_count", is(2)))
                .andExpect(jsonPath("$.skipped_count", is(0)));
        db.verify();
    }

    @Test
    void existingSendingBroadcastReturns409() throws Exception {
        db.expect(requestTo(containsString("/rest/v1/broadcasts?status=eq.SENDING&created_at=lt.")))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess());
        db.expect(requestTo(containsString("/rest/v1/broadcasts?select=id&status=eq.SENDING&limit=1")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":\"" + BROADCAST_ID + "\"}]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/broadcasts")
                        .header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Thông báo\",\"body\":\"Nội dung\",\"audience\":\"PATIENT\"}"))
                .andExpect(status().isConflict());
        db.verify();
    }

    @Test
    void concurrentRequestLosingTheRaceGets409FromTheUniqueIndex() throws Exception {
        db.expect(requestTo(containsString("/rest/v1/broadcasts?status=eq.SENDING&created_at=lt.")))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess());
        db.expect(requestTo(containsString("/rest/v1/broadcasts?select=id&status=eq.SENDING&limit=1")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        // Request khác vừa chen vào giữa lúc kiểm tra và insert: index uq_broadcasts_single_sending từ chối
        db.expect(requestTo(containsString("/rest/v1/broadcasts?select=*")))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"23505\",\"message\":\"duplicate key value violates unique constraint\"}"));

        mvc.perform(post("/admin/broadcasts")
                        .header("Authorization", as(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(SEND_BODY))
                .andExpect(status().isConflict());
        db.verify();
    }

    @Test
    void recipientsAreFetchedUntilAnEmptyPageEvenWhenPostgrestCapsRowsBelowTheLimit() throws Exception {
        // Yêu cầu limit=500 nhưng PostgREST (max-rows) chỉ trả 2 dòng mỗi trang: không được dừng ở trang đầu
        expectUsersPage(0, "[" + user(USER_OK, "PATIENT", "tok-1") + "," + user(USER_NO_TOKEN, "PATIENT", null) + "]");
        expectUsersPage(2, "[" + user(USER_TEMP_ERROR, "PATIENT", "tok-3") + "]");
        expectUsersPage(3, "[]");

        mvc.perform(get("/admin/broadcasts/preview").param("audience", "PATIENT").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_targets", is(3)))
                .andExpect(jsonPath("$.with_token", is(2)))
                .andExpect(jsonPath("$.without_token", is(1)));
        db.verify();
    }

    @Test
    void previewDropsBannedAndDeletedUsers() throws Exception {
        expectUsersPage(0, """
                [
                  {"id": "22222222-2222-4222-8222-222222222221", "role": "PATIENT", "fcm_token": "tok-1", "banned_at": null, "deleted_at": null},
                  {"id": "22222222-2222-4222-8222-222222222222", "role": "PATIENT", "fcm_token": null, "banned_at": null, "deleted_at": null},
                  {"id": "22222222-2222-4222-8222-222222222225", "role": "PATIENT", "fcm_token": "tok-ban", "banned_at": "2026-10-01T00:00:00Z", "deleted_at": null},
                  {"id": "22222222-2222-4222-8222-222222222226", "role": "PATIENT", "fcm_token": "tok-del", "banned_at": null, "deleted_at": "2026-10-01T00:00:00Z"}
                ]
                """);
        expectUsersPage(4, "[]");

        mvc.perform(get("/admin/broadcasts/preview").param("audience", "PATIENT").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.audience", is("PATIENT")))
                .andExpect(jsonPath("$.total_targets", is(2)))
                .andExpect(jsonPath("$.with_token", is(1)))
                .andExpect(jsonPath("$.without_token", is(1)));
        db.verify();
    }

    @Test
    void historyPaginationAndDetailWork() throws Exception {
        db.expect(requestTo(allOf(
                        containsString("/rest/v1/broadcasts?"),
                        containsString("order=created_at.desc,id.desc"),
                        containsString("limit=2&offset=2"))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {"id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "title": "Đợt 1", "status": "COMPLETED", "total_targets": 10}
                        ]
                        """, MediaType.APPLICATION_JSON).header("Content-Range", "2-2/3"));

        mvc.perform(get("/admin/broadcasts").param("page", "2").param("size", "2").header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.page", is(2)))
                .andExpect(jsonPath("$.size", is(2)))
                .andExpect(jsonPath("$.total_items", is(3)))
                .andExpect(jsonPath("$.total_pages", is(2)));
        db.verify();
        db.reset();

        db.expect(requestTo(allOf(
                        containsString("/rest/v1/broadcasts?"),
                        containsString("id=eq." + BROADCAST_ID))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {"id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "title": "Đợt 1", "status": "COMPLETED", "total_targets": 4}
                        ]
                        """, MediaType.APPLICATION_JSON));
        db.expect(requestTo(allOf(
                        containsString("/rest/v1/broadcast_deliveries?"),
                        containsString("broadcast_id=eq." + BROADCAST_ID),
                        containsString("status=eq.FAILED"))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {"id": "d1", "broadcast_id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "user_id": "22222222-2222-4222-8222-222222222223", "status": "FAILED", "error_code": "UNREGISTERED"}
                        ]
                        """, MediaType.APPLICATION_JSON).header("Content-Range", "0-0/1"));

        mvc.perform(get("/admin/broadcasts/" + BROADCAST_ID)
                        .param("status", "FAILED")
                        .header("Authorization", as(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(BROADCAST_ID)))
                .andExpect(jsonPath("$.deliveries.items", hasSize(1)))
                .andExpect(jsonPath("$.deliveries.items[0].error_code", is("UNREGISTERED")))
                .andExpect(jsonPath("$.deliveries.total_items", is(1)));
        db.verify();
    }

    @Test
    void scheduleBroadcastValidatesTimeWindowAndSavesScheduledStatus() throws Exception {
        String auth = as(ADMIN);
        String tooSoon = java.time.OffsetDateTime.now(com.dfoi.drfamilyoi.common.LicenceRules.VN_ZONE).plusMinutes(2).toString();
        String tooFar = java.time.OffsetDateTime.now(com.dfoi.drfamilyoi.common.LicenceRules.VN_ZONE).plusDays(31).toString();
        String validTime = java.time.OffsetDateTime.now(com.dfoi.drfamilyoi.common.LicenceRules.VN_ZONE).plusMinutes(15).toString();

        mvc.perform(post("/admin/broadcasts").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Bảo trì", "body", "Hệ thống bảo trì", "audience", "ALL", "scheduled_at", tooSoon))))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/admin/broadcasts").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Bảo trì", "body", "Hệ thống bảo trì", "audience", "ALL", "scheduled_at", tooFar))))
                .andExpect(status().isBadRequest());

        db.expect(requestTo("https://example.supabase.co/rest/v1/broadcasts?select=*"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(allOf(
                        containsString("\"status\":\"SCHEDULED\""),
                        containsString("\"scheduled_at\""))))
                .andRespond(withSuccess("""
                        {
                          "id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
                          "title": "Bảo trì",
                          "body": "Hệ thống bảo trì",
                          "target_audience": "ALL",
                          "status": "SCHEDULED",
                          "scheduled_at": "%s"
                        }
                        """.formatted(validTime), MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/broadcasts").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Bảo trì", "body", "Hệ thống bảo trì", "audience", "ALL", "scheduled_at", validTime))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(BROADCAST_ID)))
                .andExpect(jsonPath("$.status", is("SCHEDULED")));

        verify(fcm, never()).send(any());
        db.verify();
    }

    @Test
    void updateAndCancelScheduledBroadcastAndRejectWhenNotScheduled() throws Exception {
        String auth = as(ADMIN);
        String validTime = java.time.OffsetDateTime.now(com.dfoi.drfamilyoi.common.LicenceRules.VN_ZONE).plusHours(2).toString();

        // PUT /admin/broadcasts/{id} -> 200
        db.expect(requestTo(allOf(
                        containsString("/rest/v1/broadcasts?"),
                        containsString("id=eq." + BROADCAST_ID),
                        containsString("status=eq.SCHEDULED"))))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("""
                        [
                          {
                            "id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
                            "title": "Đã sửa",
                            "body": "Nội dung mới",
                            "target_audience": "PATIENT",
                            "status": "SCHEDULED",
                            "scheduled_at": "%s"
                          }
                        ]
                        """.formatted(validTime), MediaType.APPLICATION_JSON));

        mvc.perform(put("/admin/broadcasts/" + BROADCAST_ID).header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "title", "Đã sửa", "body", "Nội dung mới", "audience", "PATIENT", "scheduled_at", validTime))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title", is("Đã sửa")))
                .andExpect(jsonPath("$.status", is("SCHEDULED")));
        db.verify();
        db.reset();

        // POST /admin/broadcasts/{id}/cancel -> 200
        db.expect(requestTo(allOf(
                        containsString("/rest/v1/broadcasts?"),
                        containsString("id=eq." + BROADCAST_ID),
                        containsString("status=eq.SCHEDULED"))))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(content().string(allOf(
                        containsString("\"status\":\"CANCELLED\""),
                        containsString("\"cancelled_by\":\"" + ADMIN + "\""))))
                .andRespond(withSuccess("""
                        [
                          {
                            "id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
                            "status": "CANCELLED",
                            "cancelled_by": "%s"
                          }
                        ]
                        """.formatted(ADMIN), MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/broadcasts/" + BROADCAST_ID + "/cancel").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("CANCELLED")));
        db.verify();
        db.reset();

        // Cancel when already COMPLETED/CANCELLED -> 409 Conflict
        db.expect(requestTo(allOf(
                        containsString("/rest/v1/broadcasts?"),
                        containsString("status=eq.SCHEDULED"))))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        db.expect(requestTo(allOf(
                        containsString("/rest/v1/broadcasts?"),
                        containsString("id=eq." + BROADCAST_ID))))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[{\"id\":\"" + BROADCAST_ID + "\",\"status\":\"CANCELLED\"}]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/admin/broadcasts/" + BROADCAST_ID + "/cancel").header("Authorization", auth))
                .andExpect(status().isConflict());
        db.verify();
    }

    @Test
    void scheduledJobClaimsDueBroadcastFetchesRecipientsAtSendTimeAndInsertsInbox() throws Exception {
        db.expect(requestTo(containsString("/rest/v1/broadcasts?status=eq.SENDING&created_at=lt.")))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withSuccess());
        db.expect(requestTo("https://example.supabase.co/rest/v1/rpc/claim_due_scheduled_broadcast"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        [
                          {
                            "id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
                            "title": "Lịch hẹn",
                            "body": "Nội dung hẹn",
                            "target_audience": "PATIENT",
                            "created_by": "11111111-1111-4111-8111-111111111111",
                            "status": "SENDING",
                            "scheduled_at": "2026-11-13T02:00:00Z",
                            "created_at": "2026-11-13T01:00:00Z"
                          }
                        ]
                        """, MediaType.APPLICATION_JSON));

        expectUsersPage(0, "[" + user(USER_OK, "PATIENT", "tok-ok") + ","
                + user(USER_NO_TOKEN, "PATIENT", null) + "]");
        expectUsersPage(2, "[]");
        expectInboxInsert();

        when(fcm.send(argThat(n -> n != null && "tok-ok".equals(n.token())))).thenReturn(true);

        db.expect(requestTo("https://example.supabase.co/rest/v1/broadcast_deliveries"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess());
        expectFinalUpdate();

        broadcastService.processDueScheduledBroadcasts();

        verify(fcm, times(1)).send(any());
        db.verify();
    }

    private void expectInboxInsert() {
        db.expect(requestTo("https://example.supabase.co/rest/v1/rpc/insert_broadcast_notifications"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("\"p_broadcast_id\":\"" + BROADCAST_ID + "\"")))
                .andRespond(withSuccess("2", MediaType.APPLICATION_JSON));
    }
}
