package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.jobs.ReminderJob;
import com.dfoi.drfamilyoi.payment.OrderCheckoutService;
import com.dfoi.drfamilyoi.service.OrderService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Migration 133 over a scripted PostgREST: every rule is the database's; the BE forwards and sends its pushes. */
@WebMvcTest(OrderController.class)
@Import({SecurityConfig.class, ConsultationRpc.class, OrderService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class OrderControllerTest {

    static final String USER = "00000000-0000-0000-0000-00000000000a";
    static final String PH = "00000000-0000-0000-0000-0000000000a1";
    static final String ORDER = "70000000-0000-0000-0000-000000000001";
    static final String RPC = "https://example.supabase.co/rest/v1/rpc/";
    static final String BASE = "/api/v1/orders";

    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean SupabaseClients supabase;
    @MockitoBean FcmClient fcm;
    @MockitoBean ReminderJob jobs;
    @MockitoBean OrderCheckoutService checkout;
    MockRestServiceServer db;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
        when(fcm.send(any())).thenReturn(true);
    }

    private String as(String uid) {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(uid).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    @Test
    void createForwardsTheBodySendsTheDatabasesPushesAndHidesThem() throws Exception {
        db.expect(once(), requestTo(RPC + "order_create"))
                .andExpect(jsonPath("$.p_actor").value(USER))
                .andExpect(jsonPath("$.p_args.deliveryMethod").value("PICKUP"))
                .andRespond(withSuccess("{\"id\":\"" + ORDER + "\",\"status\":\"PENDING\",\"pushes\":[{\"tokens\":[\"tok-b\"],"
                        + "\"title\":\"Đơn thuốc mới\",\"body\":\"Đơn DH000001 đang chờ bạn nhận trong 5 phút.\","
                        + "\"type\":\"ORDER_NEW\",\"orderId\":\"" + ORDER + "\"}]}", MediaType.APPLICATION_JSON));
        mvc.perform(post(BASE).header("Authorization", as(USER)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryMethod\":\"PICKUP\",\"items\":[{\"drugId\":\"" + ORDER + "\",\"quantity\":1}]}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("PENDING"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.pushes").doesNotExist());
        db.verify();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm, times(1)).send(sent.capture());
        assertEquals("tok-b", sent.getValue().token());
        assertEquals("ORDER_NEW", sent.getValue().data().get("type"));
        assertEquals(ORDER, sent.getValue().data().get("orderId"));
        assertEquals(OrderService.CHANNEL, sent.getValue().channel());
    }

    @Test
    void aPaidOrderCannotBeCancelledIs409() throws Exception {
        db.expect(once(), requestTo(RPC + "order_cancel"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"P0001\",\"message\":\"conflict: a paid order cannot be cancelled\"}"));
        mvc.perform(post(BASE + "/" + ORDER + "/cancel").header("Authorization", as(USER)))
                .andExpect(status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.error")
                        .value("a paid order cannot be cancelled"));
        verify(fcm, never()).send(any());
    }

    @Test
    void listPassesRoleAndStatus() throws Exception {
        db.expect(once(), requestTo(RPC + "order_list"))
                .andExpect(jsonPath("$.p_role").value("PHARMACIST"))
                .andExpect(jsonPath("$.p_status").value("PENDING"))
                .andRespond(withSuccess("{\"items\":[]}", MediaType.APPLICATION_JSON));
        mvc.perform(get(BASE).param("role", "PHARMACIST").param("status", "PENDING").header("Authorization", as(PH)))
                .andExpect(status().isOk());
        db.verify();
    }

    @Test
    void theRoutingJobNeedsTheCronSecret() throws Exception {
        when(jobs.cronAuthorised(any())).thenReturn(false);
        mvc.perform(post("/jobs/orders/routing")).andExpect(status().isUnauthorized());
    }
}
