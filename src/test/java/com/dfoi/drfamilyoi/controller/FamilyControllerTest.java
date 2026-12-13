package com.dfoi.drfamilyoi.controller;

import com.dfoi.drfamilyoi.config.SecurityConfig;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Notification;
import com.dfoi.drfamilyoi.service.FamilyInviteService;
import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.twice;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code POST /family/invites/{id}/notify}: rings the invitee of the caller's own pending email invite (043). */
@WebMvcTest(FamilyController.class)
@Import({SecurityConfig.class, FamilyInviteService.class})
@TestPropertySource(properties = {
        "supabase.url=https://example.supabase.co",
        "supabase.publishable-key=sb_publishable_test",
})
class FamilyControllerTest {

    static final String CAREGIVER = "00000000-0000-0000-0000-00000000000a";
    static final String INVITES = "https://example.supabase.co/rest/v1/family_invites";
    static final String USERS = "https://example.supabase.co/rest/v1/users";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    SupabaseClients supabase;
    @MockitoBean
    FcmClient fcm;

    private String signedIn() {
        when(jwtDecoder.decode(anyString())).thenReturn(Jwt.withTokenValue("t").header("alg", "ES256")
                .subject(CAREGIVER).claim("aud", "authenticated").build());
        return "Bearer t";
    }

    /** The real SupabaseClients — user and service_role — over one scripted PostgREST. */
    private MockRestServiceServer postgrest() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        SupabaseClients real = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        when(supabase.asUser(any())).thenAnswer(inv -> real.asUser(inv.getArgument(0)));
        when(supabase.asAdmin()).thenAnswer(inv -> real.asAdmin());
        return server;
    }

    private static String invite() {
        return UUID.randomUUID().toString();   // fresh ids: the resend memory outlives each test
    }

    @Test
    void ringsTheInviteeOfTheCallersOwnPendingInvite() throws Exception {
        String id = invite(), invitee = invite();
        MockRestServiceServer server = postgrest();
        server.expect(once(), requestTo(startsWith(INVITES)))
                .andExpect(queryParam("id", "eq." + id))
                .andExpect(queryParam("caregiver_id", "eq." + CAREGIVER))
                .andExpect(queryParam("status", "eq.pending"))
                .andExpect(queryParam("expires_at", startsWith("gt.")))
                .andRespond(withSuccess("[{\"invitee_id\": \"" + invitee + "\"}]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(USERS)))
                .andRespond(withSuccess("[{\"id\": \"" + invitee + "\", \"full_name\": \"B\", \"fcm_token\": \"tok-b\"},"
                        + "{\"id\": \"" + CAREGIVER + "\", \"full_name\": \"Mẹ Lan\", \"fcm_token\": \"tok-a\"}]",
                        MediaType.APPLICATION_JSON));
        when(fcm.send(any())).thenReturn(true);

        mvc.perform(post("/family/invites/" + id + "/notify").header("Authorization", signedIn()))
                .andExpect(status().isAccepted())
                .andExpect(content().json("{\"sent\": true}"));
        server.verify();

        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("tok-b", sent.getValue().token());
        assertTrue(sent.getValue().body().startsWith("Mẹ Lan mời bạn vào nhóm gia đình"), sent.getValue().body());
        assertEquals(Map.of("type", FamilyInviteService.TYPE), sent.getValue().data());
        assertEquals(FamilyInviteService.CHANNEL, sent.getValue().channel());
    }

    @Test
    void aSecondCallWithinTenMinutesDoesNotRingAgain() throws Exception {
        String id = invite(), invitee = invite();
        MockRestServiceServer server = postgrest();
        server.expect(twice(), requestTo(startsWith(INVITES)))
                .andRespond(withSuccess("[{\"invitee_id\": \"" + invitee + "\"}]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(USERS)))
                .andRespond(withSuccess("[{\"id\": \"" + invitee + "\", \"fcm_token\": \"tok-b\"}]", MediaType.APPLICATION_JSON));
        when(fcm.send(any())).thenReturn(true);
        String auth = signedIn();

        mvc.perform(post("/family/invites/" + id + "/notify").header("Authorization", auth))
                .andExpect(content().json("{\"sent\": true}"));
        mvc.perform(post("/family/invites/" + id + "/notify").header("Authorization", auth))
                .andExpect(status().isAccepted())
                .andExpect(content().json("{\"sent\": false}"));
        server.verify();
        verify(fcm, times(1)).send(any());
    }

    /** Before 045 a caller could insert invite rows directly; many invites to one person still ring once. */
    @Test
    void manyInvitesToOnePersonRingOnce() throws Exception {
        String invitee = invite();
        MockRestServiceServer server = postgrest();
        server.expect(org.springframework.test.web.client.ExpectedCount.times(3), requestTo(startsWith(INVITES)))
                .andRespond(withSuccess("[{\"invitee_id\": \"" + invitee + "\"}]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(USERS)))
                .andRespond(withSuccess("[{\"id\": \"" + invitee + "\", \"fcm_token\": \"tok-b\"}]", MediaType.APPLICATION_JSON));
        when(fcm.send(any())).thenReturn(true);
        String auth = signedIn();

        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/family/invites/" + invite() + "/notify").header("Authorization", auth))
                    .andExpect(status().isAccepted());
        }
        server.verify();
        verify(fcm, times(1)).send(any());
    }

    @Test
    void someoneElsesOrAnAnsweredInviteIsNotFound() throws Exception {
        MockRestServiceServer server = postgrest();
        // caregiver_id = caller, then invited_by = caller (130): neither finds it.
        server.expect(twice(), requestTo(startsWith(INVITES))).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/family/invites/" + invite() + "/notify").header("Authorization", signedIn()))
                .andExpect(status().isNotFound());
        server.verify();
        verify(fcm, never()).send(any());
    }

    @Test
    void aCodeInviteHasNobodyToRing() throws Exception {
        MockRestServiceServer server = postgrest();
        server.expect(twice(), requestTo(startsWith(INVITES)))
                .andRespond(withSuccess("[{\"invitee_id\": null}]", MediaType.APPLICATION_JSON));

        mvc.perform(post("/family/invites/" + invite() + "/notify").header("Authorization", signedIn()))
                .andExpect(status().isNotFound());
        server.verify();
    }

    /** 130 (DFOI-439): a deputy's email invite belongs to the host; it is found by invited_by = caller. */
    @Test
    void ringsTheInviteeOfAnInviteTheDeputySent() throws Exception {
        String id = invite(), invitee = invite();
        MockRestServiceServer server = postgrest();
        server.expect(once(), requestTo(startsWith(INVITES)))
                .andExpect(queryParam("caregiver_id", "eq." + CAREGIVER))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(INVITES)))
                .andExpect(queryParam("id", "eq." + id))
                .andExpect(queryParam("invited_by", "eq." + CAREGIVER))
                .andExpect(queryParam("status", "eq.pending"))
                .andRespond(withSuccess("[{\"invitee_id\": \"" + invitee + "\"}]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(USERS)))
                .andRespond(withSuccess("[{\"id\": \"" + invitee + "\", \"fcm_token\": \"tok-b\"},"
                        + "{\"id\": \"" + CAREGIVER + "\", \"full_name\": \"Anh Minh\"}]", MediaType.APPLICATION_JSON));
        when(fcm.send(any())).thenReturn(true);

        mvc.perform(post("/family/invites/" + id + "/notify").header("Authorization", signedIn()))
                .andExpect(status().isAccepted())
                .andExpect(content().json("{\"sent\": true}"));
        server.verify();
        ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertTrue(sent.getValue().body().startsWith("Anh Minh mời bạn"), sent.getValue().body());
    }

    /** Before migration 130 there is no invited_by column: PostgREST's 400 is just "not found". */
    @Test
    void withoutMigration130TheDeputyLookupIsNotFound() throws Exception {
        MockRestServiceServer server = postgrest();
        server.expect(once(), requestTo(startsWith(INVITES)))
                .andExpect(queryParam("caregiver_id", "eq." + CAREGIVER))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(INVITES)))
                .andExpect(queryParam("invited_by", "eq." + CAREGIVER))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest()
                        .body("{\"code\":\"42703\",\"message\":\"column family_invites.invited_by does not exist\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        mvc.perform(post("/family/invites/" + invite() + "/notify").header("Authorization", signedIn()))
                .andExpect(status().isNotFound());
        server.verify();
        verify(fcm, never()).send(any());
    }

    @Test
    void anIdThatIsNotAUuidNeverReachesPostgrest() throws Exception {
        MockRestServiceServer server = postgrest();
        String auth = signedIn();
        // "1-2-3-4-5" passes UUID.fromString; PostgREST would reject it with a 500.
        for (String bad : new String[] {"x,y)", "1-2-3-4-5"}) {
            mvc.perform(post("/family/invites/" + bad + "/notify").header("Authorization", auth))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().string(containsString("invalid invite id")));
        }
        server.verify();
    }

    @Test
    void noDeviceOrABrokenSenderIsStillAccepted() throws Exception {
        String noDevice = invite(), broken = invite();
        MockRestServiceServer server = postgrest();
        server.expect(once(), requestTo(startsWith(INVITES))).andExpect(queryParam("id", "eq." + noDevice))
                .andRespond(withSuccess("[{\"invitee_id\": \"" + noDevice + "\"}]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(INVITES))).andExpect(queryParam("id", "eq." + broken))
                .andRespond(withSuccess("[{\"invitee_id\": \"" + broken + "\"}]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(USERS)))
                .andRespond(withSuccess("[{\"id\": \"" + noDevice + "\", \"fcm_token\": null}]", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(startsWith(USERS)))
                .andRespond(withSuccess("[{\"id\": \"" + broken + "\", \"fcm_token\": \"tok-b\"}]", MediaType.APPLICATION_JSON));
        when(fcm.send(any())).thenThrow(new IllegalStateException("FCM_SERVICE_ACCOUNT_JSON is not set"));
        String auth = signedIn();

        mvc.perform(post("/family/invites/" + noDevice + "/notify").header("Authorization", auth))
                .andExpect(status().isAccepted())
                .andExpect(content().json("{\"sent\": false}"));
        mvc.perform(post("/family/invites/" + broken + "/notify").header("Authorization", auth))
                .andExpect(status().isAccepted())
                .andExpect(content().json("{\"sent\": false}"));
        server.verify();
    }
}
