package com.dfoi.drfamilyoi.jobs;

import com.dfoi.drfamilyoi.supabase.SupabaseClients;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MissedDoseJobTest {

    private static final String ROW = """
            {"log_id":"L1","patient_id":"P1","patient_name":"Bà Lan","caregiver_id":"C1","caregiver_fcm":"tok",
             "medicine":"Metformin","dosage":"1 viên","due_date":"2026-10-14","due_time":"20:00:00","minutes_late":35}""";

    private final FcmClient fcm = mock(FcmClient.class);
    private MockRestServiceServer server;
    private MissedDoseJob job;

    private void setUp(String response, int status) {
        setUp(response, status, response.contains("departed") ? "null" : "\"tok\"", 200);
    }

    private void setUp(String response, int status, String target, int targetStatus) {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://unused.invalid");
        server = MockRestServiceServer.bindTo(builder).build();
        var clients = mock(SupabaseClients.class);
        when(clients.asAdmin()).thenReturn(builder.build());
        server.expect(requestTo("https://unused.invalid/rest/v1/rpc/claim_missed_dose_alerts"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"p_overdue_minutes\":30}"))
                .andRespond(withStatus(org.springframework.http.HttpStatusCode.valueOf(status))
                        .contentType(MediaType.APPLICATION_JSON).body(response));
        if (status == 200 && !response.equals("[]")) {
            int count = response.contains("L2") ? 2 : 1;
            for (int i=0;i<count;i++) server.expect(requestTo("https://unused.invalid/rest/v1/rpc/family_alert_target"))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(content().json("{\"p_caregiver\":\"C1\",\"p_patient\":\"P1\",\"p_log\":\"L" + (i+1) + "\"}"))
                    .andRespond(withStatus(org.springframework.http.HttpStatusCode.valueOf(targetStatus))
                            .contentType(MediaType.APPLICATION_JSON).body(target));
        }
        job = new MissedDoseJob(clients, fcm);
    }

    @Test
    void sendsOnePushPerRowOnTheMissedDoseChannel() {
        setUp("[" + ROW + "]", 200);
        when(fcm.send(any())).thenReturn(true);
        assertEquals(new MissedDoseJob.Outcome(1, 1, 0, 0), job.run());
        ArgumentCaptor<Notification> n = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(n.capture());
        server.verify();
        assertEquals("tok", n.getValue().token());
        assertEquals("missed_doses", n.getValue().channel());
        assertEquals("Nhắc nhở gia đình", n.getValue().title());
        assertEquals("Mở ứng dụng để xem nhắc nhở của nhóm hiện tại.", n.getValue().body());
        assertEquals(java.util.Map.of("type", "MISSED_DOSE", "patientId", "P1", "logId", "L1", "recipientId", "C1"), n.getValue().data());
    }

    @Test
    void noRowsSendsNothing() {
        setUp("[]", 200);
        assertEquals(new MissedDoseJob.Outcome(0, 0, 0, 0), job.run());
        verify(fcm, never()).send(any());
    }

    @Test
    void aFailedSendIsCountedAndDoesNotStopTheBatch() {
        setUp("[" + ROW + "," + ROW.replace("L1", "L2") + "]", 200);
        when(fcm.send(any())).thenThrow(new IllegalStateException("boom")).thenReturn(false);
        assertEquals(new MissedDoseJob.Outcome(2, 0, 1, 1), job.run());
    }

    @Test
    void bodyOmitsAMissingDosage() {
        var r = new MissedDoseJob.MissedDose("l", "p", "An", "c", "t", "Aspirin", null, "08:30:00", 31);
        assertEquals("An chưa uống Aspirin lúc 08:30, đã trễ 31 phút.", MissedDoseJob.body(r));
    }

    @Test
    void departedCaregiverNeverReceivesAnAlreadyClaimedAlert() {
        setUp("[" + ROW.replace("Bà Lan", "departed") + "]", 200);
        assertEquals(new MissedDoseJob.Outcome(1, 0, 0, 0), job.run());
        verify(fcm, never()).send(any());
        server.verify();
    }

    @Test
    void recheckFailureNeverFallsBackToCachedHealthAlert() {
        setUp("[" + ROW + "]", 200, "{}", 500);
        assertEquals(new MissedDoseJob.Outcome(1, 0, 0, 1), job.run());
        verify(fcm, never()).send(any());
        server.verify();
    }

    @Test
    void usesCurrentDeviceTokenRatherThanClaimedToken() {
        setUp("[" + ROW + "]", 200, "\"new-token\"", 200);
        when(fcm.send(any())).thenReturn(true);
        assertEquals(new MissedDoseJob.Outcome(1, 1, 0, 0), job.run());
        var sent = ArgumentCaptor.forClass(Notification.class);
        verify(fcm).send(sent.capture());
        assertEquals("new-token", sent.getValue().token());
        server.verify();
    }
}
