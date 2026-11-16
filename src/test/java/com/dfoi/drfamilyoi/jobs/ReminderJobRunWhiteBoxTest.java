package com.dfoi.drfamilyoi.jobs;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import com.dfoi.drfamilyoi.supabase.SupabaseProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * White-box tests (Report 5, F144): {@code ReminderJob.run} and its {@code push_allowed} check, which no test
 * reached before (0 of 8 branches). Each loop branch: sent, dead token, muted (inbox only), send that throws,
 * and the preference lookup that fails open.
 */
class ReminderJobRunWhiteBoxTest {

    static final String RPC = "https://example.supabase.co/rest/v1/rpc/";
    MockRestServiceServer db;
    FcmClient fcm = mock(FcmClient.class);
    Inbox inbox = mock(Inbox.class);
    ReminderJob job;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        db = MockRestServiceServer.bindTo(builder).build();
        SupabaseClients supabase = new SupabaseClients(
                new SupabaseProperties("https://example.supabase.co", "sb_publishable_test", "sb_secret_test"),
                builder, JsonMapper.builder().build());
        job = new ReminderJob(supabase, fcm, new JobsProperties("s", 15, ""), inbox);
    }

    private void claim(String json) {
        db.expect(once(), requestTo(RPC + "claim_due_reminders"))
                .andExpect(jsonPath("$.p_window_minutes").value(15))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private void allowed(String answer) {
        db.expect(once(), requestTo(RPC + "push_allowed"))
                .andExpect(jsonPath("$.p_pref").value("medication_reminders"))
                .andRespond(withSuccess(answer, MediaType.APPLICATION_JSON));
    }

    private static String dose(String log, String token, String medicine, String dosage) {
        return "{\"log_id\":\"" + log + "\",\"patient_id\":\"pt-" + log + "\",\"fcm_token\":\"" + token + "\","
                + "\"medicine\":" + (medicine == null ? "null" : "\"" + medicine + "\"") + ","
                + "\"dosage\":" + (dosage == null ? "null" : "\"" + dosage + "\"") + ",\"due_time\":\"20:00:00\"}";
    }

    @Test
    void nothingDueSendsNothing() {
        claim("[]");
        assertEquals(new ReminderJob.Outcome(0, 0, 0, 0), job.run());
        verifyNoInteractions(fcm, inbox);
        db.verify();
    }

    @Test
    void everyBranchOfTheLoopIsCountedSeparately() {
        claim("[" + String.join(",",
                dose("1", "tok-ok", "Metformin", "1 viên"),
                dose("2", "tok-dead", "Amlodipin", null),
                dose("3", "tok-muted", null, null),
                dose("4", "tok-boom", "Aspirin", "1 viên")) + "]");
        allowed("true");
        allowed("true");
        allowed("false"); // the patient turned "Nhắc uống thuốc" off
        allowed("true");
        when(fcm.send(any())).thenAnswer(i -> switch (((Notification) i.getArgument(0)).token()) {
            case "tok-ok" -> true;
            case "tok-dead" -> false;
            default -> throw new IllegalStateException("FCM 500");
        });

        assertEquals(new ReminderJob.Outcome(4, 1, 1, 1), job.run());

        verify(inbox).record(eq("pt-3"), eq(null), eq("Đến giờ uống thuốc"), eq("20:00"),
                eq(Map.of("log_id", "3", "type", "MEDICATION_REMINDER")));
        verify(fcm, times(3)).send(any());
        db.verify();
    }

    @Test
    void aFailedPreferenceLookupStillSendsTheReminder() {
        claim("[" + dose("1", "tok-ok", "Metformin", "1 viên") + "]");
        db.expect(once(), requestTo(RPC + "push_allowed")).andRespond(withStatus(HttpStatus.NOT_FOUND));
        when(fcm.send(any())).thenReturn(true);

        assertEquals(new ReminderJob.Outcome(1, 1, 0, 0), job.run());
        verifyNoInteractions(inbox);
        db.verify();
    }

    @Test
    void aNullPreferenceIsNotAMute() {
        claim("[" + dose("1", "tok-ok", "Metformin", "1 viên") + "]");
        allowed("null");
        when(fcm.send(any())).thenReturn(true);

        assertEquals(1, job.run().sent());
        db.verify();
    }

    @Test
    void reminderTextKeepsAShortTimeAsItIs() {
        ReminderJob.Text t = ReminderJob.reminderText(
                new ReminderJob.DueReminder("1", "pt", "tok", "Metformin", null, "07:30"));
        assertEquals("07:30", t.body());
    }
}
