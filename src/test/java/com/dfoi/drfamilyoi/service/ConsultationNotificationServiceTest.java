package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRepository;
import com.dfoi.drfamilyoi.jobs.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

class ConsultationNotificationServiceTest {
    final ConsultationRepository repository = mock(ConsultationRepository.class);
    final FcmClient fcm = mock(FcmClient.class);
    final Inbox inbox = mock(Inbox.class);
    final ObjectMapper json = new ObjectMapper();
    final ConsultationNotificationService service = new ConsultationNotificationService(repository, fcm, inbox);
    final UUID session = UUID.randomUUID();
    void events(String status) {
        when(repository.call(eq("claim_events"),isNull(),anyMap())).thenReturn(json.valueToTree(Map.of("code",0,"data",List.of(
                Map.of("id","event-1","leaseId","lease-1","sessionId",session,"status",status,"token","fake-device",
                        "recipientRole","PHARMACIST","routeId","pharmacist.consultationRequests")))));
        when(repository.call(eq("ack_event"),isNull(),anyMap())).thenReturn(json.valueToTree(Map.of("code",0,"data",Map.of("acknowledged",1))));
    }
    @Test void creationPushHasStringRoutingFieldsAndSeparateChannel() {
        events("PENDING"); when(fcm.send(any())).thenReturn(true); service.trySession(session);
        var push = ArgumentCaptor.forClass(Notification.class); verify(fcm).send(push.capture());
        assertEquals("consultation_requests",push.getValue().channel());
        assertEquals("CONSULTATION_REQUEST",push.getValue().data().get("type"));
        assertEquals(session.toString(),push.getValue().data().get("session_id"));
        assertFalse(push.getValue().data().containsKey("request_note"));
        verify(repository).call("ack_event",null,Map.of("id","event-1","leaseId","lease-1","outcome","SENT"));
    }
    @Test void fcmFailureDoesNotEscapeAndLeavesEventUnacknowledgedForRetry() {
        events("PENDING"); when(fcm.send(any())).thenThrow(new IllegalStateException("provider details"));
        assertDoesNotThrow(() -> service.trySession(session));
        verify(repository,never()).call(eq("ack_event"),any(),anyMap());
    }
    @Test void claimFailureCannotTurnDurableCreateIntoFailure() {
        when(repository.call(anyString(),any(),anyMap())).thenThrow(new IllegalStateException());
        assertDoesNotThrow(() -> service.trySession(session)); verifyNoInteractions(fcm);
    }
    @Test void expirySweepClaimsDurableEventsAndUsesStatePayload() {
        events("EXPIRED"); when(fcm.send(any())).thenReturn(true);
        when(repository.call("sweep",null,Map.of("limit",100)))
                .thenReturn(json.valueToTree(Map.of("code",0,"data",Map.of("expired",1))));
        assertEquals(Map.of("expired",1,"delivered",1),service.sweep());
        var push = ArgumentCaptor.forClass(Notification.class); verify(fcm).send(push.capture());
        assertEquals("CONSULTATION_STATE",push.getValue().data().get("type"));
        assertEquals("EXPIRED",push.getValue().data().get("status"));
    }
    @Test void activeAndRejectedEventsNotifyPatientUsingSharedContract() {
        for (String status : List.of("ACTIVE","REJECTED")) {
            reset(repository,fcm);
            String route=status.equals("ACTIVE") ? "patient.consultationChat" : "patient.consultationRequest";
            when(repository.call(eq("claim_events"),isNull(),anyMap())).thenReturn(json.valueToTree(Map.of("code",0,"data",List.of(
                    Map.of("id","event-1","leaseId","lease-1","sessionId",session,"status",status,"token","fake-device",
                            "recipientRole","PATIENT","routeId",route)))));
            when(repository.call(eq("ack_event"),isNull(),anyMap())).thenReturn(json.valueToTree(Map.of("code",0)));
            when(fcm.send(any())).thenReturn(true);
            service.trySession(session);
            var push=ArgumentCaptor.forClass(Notification.class); verify(fcm).send(push.capture());
            assertEquals(Map.of("type","CONSULTATION_STATE","session_id",session.toString(),"event_id","event-1",
                    "status",status,"recipient_role","PATIENT","route_id",route),push.getValue().data());
            assertEquals("consultation_requests",push.getValue().channel());
            verify(repository).call("ack_event",null,Map.of("id","event-1","leaseId","lease-1","outcome","SENT"));
        }
    }
    @Test void decisionProviderFailureLeavesBothStatesRetryableWithoutFailingTheRequest() {
        for (String status : List.of("ACTIVE", "REJECTED")) {
            reset(repository, fcm);
            events(status);
            when(fcm.send(any())).thenThrow(new IllegalStateException("sanitized provider failure"));
            assertDoesNotThrow(() -> service.trySession(session));
            verify(repository, never()).call(eq("ack_event"), any(), anyMap());
        }
    }
    @Test void explicitlyDeadDecisionTokenIsAcknowledgedWithoutClaimingDelivery() {
        for (String status : List.of("ACTIVE", "REJECTED")) {
            reset(repository, fcm);
            events(status);
            when(fcm.send(any())).thenReturn(false);
            assertDoesNotThrow(() -> service.trySession(session));
            verify(repository).call("ack_event", null,
                    Map.of("id", "event-1", "leaseId", "lease-1", "outcome", "DEAD_TOKEN"));
        }
    }
    @Test void decisionWithoutDeviceIsAcknowledgedWithoutCallingFirebase() {
        for (String status : List.of("ACTIVE", "REJECTED")) {
            reset(repository, fcm);
            when(repository.call(eq("claim_events"), isNull(), anyMap())).thenReturn(json.valueToTree(
                    Map.of("code", 0, "data", List.of(Map.of("id", "event-1", "leaseId", "lease-1",
                            "sessionId", session, "status", status, "token", " ")))));
            when(repository.call(eq("ack_event"), isNull(), anyMap()))
                    .thenReturn(json.valueToTree(Map.of("code", 0)));
            assertDoesNotThrow(() -> service.trySession(session));
            verifyNoInteractions(fcm);
            verify(repository).call("ack_event", null,
                    Map.of("id", "event-1", "leaseId", "lease-1", "outcome", "NO_DEVICE"));
        }
    }
    @Test void requestWithoutTokenRecordsInInbox() {
        Map<String, Object> row = new HashMap<>();
        row.put("id", "event-1"); row.put("leaseId", "lease-1"); row.put("sessionId", session);
        row.put("status", "PENDING"); row.put("token", null);
        row.put("recipientRole", "PHARMACIST"); row.put("routeId", "pharmacist.consultationRequests");
        when(repository.call(eq("claim_events"), isNull(), anyMap()))
                .thenReturn(json.valueToTree(Map.of("code", 0, "data", List.of(row))));
        when(repository.call(eq("ack_event"), isNull(), anyMap()))
                .thenReturn(json.valueToTree(Map.of("code", 0)));
        service.trySession(session);
        verify(inbox).record(isNull(), isNull(), eq("DrFamilyOi"), eq("Bạn có yêu cầu tư vấn mới."),
                argThat(m -> "CONSULTATION_REQUEST".equals(m.get("type"))));
        verifyNoInteractions(fcm);
        verify(repository).call("ack_event", null,
                Map.of("id", "event-1", "leaseId", "lease-1", "outcome", "NO_DEVICE"));
    }
    @Test void decisionAckFailureAllowsLaterLeaseRecoveryAndPossiblePhysicalDuplicate() {
        for (String status : List.of("ACTIVE", "REJECTED")) {
            reset(repository, fcm);
            events(status);
            when(fcm.send(any())).thenReturn(true);
            when(repository.call(eq("ack_event"), isNull(), anyMap()))
                    .thenThrow(new IllegalStateException("store unavailable"))
                    .thenReturn(json.valueToTree(Map.of("code", 0)));
            assertDoesNotThrow(() -> service.trySession(session));
            // A later claim after lease expiry is simulated; hosted lease behavior uses existing SQL evidence.
            assertDoesNotThrow(() -> service.trySession(session));
            verify(fcm, times(2)).send(any());
            verify(repository, times(2)).call("ack_event", null,
                    Map.of("id", "event-1", "leaseId", "lease-1", "outcome", "SENT"));
        }
    }
}
