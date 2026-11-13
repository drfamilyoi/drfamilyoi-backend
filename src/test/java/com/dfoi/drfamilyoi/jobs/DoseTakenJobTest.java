package com.dfoi.drfamilyoi.jobs;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class DoseTakenJobTest {

    private static String row(String caregiver, String token, boolean push, String dosage) {
        return "{\"log_id\":\"L1\",\"patient_id\":\"P1\",\"patient_name\":\"Mẹ\",\"caregiver_id\":\"" + caregiver + "\","
                + "\"caregiver_fcm\":" + (token == null ? "null" : "\"" + token + "\"") + ",\"push\":" + push + ","
                + "\"medicine\":\"Warfarin\",\"dosage\":" + (dosage == null ? "null" : "\"" + dosage + "\"") + ","
                + "\"schedule_id\":\"S1\",\"taken_hhmm\":\"20:05\"}";
    }

    private final FcmClient fcm = mock(FcmClient.class);
    private final Inbox inbox = mock(Inbox.class);
    private MockRestServiceServer server;

    private DoseTakenJob job(String response) {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://unused.invalid");
        server = MockRestServiceServer.bindTo(builder).build();
        var clients = mock(SupabaseClients.class);
        when(clients.asAdmin()).thenReturn(builder.build());
        server.expect(requestTo("https://unused.invalid/rest/v1/rpc/claim_dose_taken_alerts"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        return new DoseTakenJob(clients, fcm, inbox);
    }

    @Test
    void pushesTheTicketTextOnTheGeneralChannel() {
        when(fcm.send(any())).thenReturn(true);
        assertEquals(new DoseTakenJob.Outcome(1, 1, 0, 0, 0), job("[" + row("C1", "tok", true, "1 viên") + "]").run());
        server.verify();
        ArgumentCaptor<Notification> n = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(n.capture());
        assertEquals("tok", n.getValue().token());
        assertEquals("general", n.getValue().channel());
        assertEquals("Đã uống Warfarin", n.getValue().title());
        assertEquals("Mẹ đã uống Warfarin 1 viên lúc 20:05.", n.getValue().body());
        assertEquals(Map.of("type", "DOSE_TAKEN", "patientId", "P1", "scheduleId", "S1", "logId", "L1", "recipientId", "C1"),
                n.getValue().data());
        verify(inbox, never()).record(anyString(), any(), anyString(), anyString(), any());
    }

    @Test
    void medicationRemindersOffOrNoTokenStillGoesToTheInbox() {
        var j = job("[" + row("C1", "tok", false, "1 viên") + "," + row("C2", null, true, null) + "]");
        assertEquals(new DoseTakenJob.Outcome(2, 0, 2, 0, 0), j.run());
        verify(fcm, never()).send(any());
        verify(inbox).record(eq("C1"), eq(null), eq("Đã uống Warfarin"), eq("Mẹ đã uống Warfarin 1 viên lúc 20:05."), any());
        // No dosage: no double space before "lúc".
        verify(inbox).record(eq("C2"), eq(null), eq("Đã uống Warfarin"), eq("Mẹ đã uống Warfarin lúc 20:05."), any());
    }

    @Test
    void aDeadTokenIsCountedNotRetried() {
        when(fcm.send(any())).thenReturn(false);
        assertEquals(new DoseTakenJob.Outcome(1, 0, 0, 1, 0), job("[" + row("C1", "tok", true, "1 viên") + "]").run());
    }

    @Test
    void nothingClaimedSendsNothing() {
        assertEquals(new DoseTakenJob.Outcome(0, 0, 0, 0, 0), job("[]").run());
        verify(fcm, never()).send(any());
    }
}
