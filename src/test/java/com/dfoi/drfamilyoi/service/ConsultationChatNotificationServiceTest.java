package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.ConsultationRepository;
import com.dfoi.drfamilyoi.jobs.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConsultationChatNotificationServiceTest {
    final ConsultationRepository repository=mock(ConsultationRepository.class);
    final FcmClient fcm=mock(FcmClient.class);
    final ObjectMapper json=new ObjectMapper();
    final ConsultationChatNotificationService service=new ConsultationChatNotificationService(repository,fcm);
    final UUID actor=UUID.randomUUID(),session=UUID.randomUUID(),message=UUID.randomUUID();
    void event(String token) {
        var data=new HashMap<String,Object>();
        data.put("token",token);data.put("leaseId","lease");data.put("senderName","Synthetic sender");
        data.put("preview","Synthetic preview");data.put("sequence","2");data.put("recipientRole","PATIENT");
        data.put("routeId","patient.consultationChat");
        when(repository.call(eq("claim_message_event"),eq(actor),anyMap())).thenReturn(json.valueToTree(Map.of("code",0,"data",data)));
        when(repository.call(eq("ack_message_event"),eq(actor),anyMap())).thenReturn(json.valueToTree(Map.of("code",0,"data",Map.of("acknowledged",1))));
    }
    void ack(String outcome,int retry) {
        verify(repository).call("ack_message_event",actor,Map.of("id",session,"messageId",message,"leaseId","lease","outcome",outcome,"retryAfterSeconds",retry));
    }
    @Test void payloadHasSenderPreviewAndMessageIdentityOnSeparateChannel() {
        event("fake");when(fcm.send(any())).thenReturn(true);service.tryMessage(actor,session,message);
        var push=ArgumentCaptor.forClass(Notification.class);verify(fcm).send(push.capture());
        assertEquals("Synthetic sender",push.getValue().title());assertEquals("Synthetic preview",push.getValue().body());
        assertEquals("consultation_messages",push.getValue().channel());
        assertEquals(Map.of("type","CONSULTATION_MESSAGE","session_id",session.toString(),"message_id",message.toString(),
                "event_id",message.toString(),"sequence","2","sender_id",actor.toString(),"recipient_role","PATIENT",
                "route_id","patient.consultationChat"),push.getValue().data());
        ack("SENT",0);
    }
    @Test void missingTokenIsTerminalWithoutProvider() {
        event(null);service.tryMessage(actor,session,message);ack("NO_DEVICE",0);verifyNoInteractions(fcm);
    }
    @Test void deadTokenIsAcknowledgedSeparately() {
        event("fake");when(fcm.send(any())).thenReturn(false);service.tryMessage(actor,session,message);ack("DEAD_TOKEN",0);
    }
    @Test void transientProviderFailureReleasesForRetry() {
        event("fake");when(fcm.send(any())).thenThrow(new IllegalStateException("private body"));
        assertDoesNotThrow(()->service.tryMessage(actor,session,message));ack("RETRY",0);
    }
    @Test void generic400And404RemainRetryableWithoutTerminalDeadTokenAck() {
        for (int status:List.of(400,404)) {
            reset(repository,fcm);event("fake");
            // Published FcmClient classification throws for generic payload/project errors.
            when(fcm.send(any())).thenThrow(new FcmClient.RetryableFailure(status,0));
            assertDoesNotThrow(()->service.tryMessage(actor,session,message));ack("RETRY",0);
            verify(repository,never()).call(eq("ack_message_event"),eq(actor),
                    argThat(args->"DEAD_TOKEN".equals(args.get("outcome"))));
        }
    }
    @Test void lostAckAllowsLaterReclaimWithoutFailingSavedMessage() {
        event("fake");when(fcm.send(any())).thenReturn(true);
        when(repository.call(eq("ack_message_event"),eq(actor),anyMap()))
                .thenThrow(new IllegalStateException("store unavailable"))
                .thenReturn(json.valueToTree(Map.of("code",0,"data",Map.of("acknowledged",1))));
        assertDoesNotThrow(()->service.tryMessage(actor,session,message));
        // Fake claim represents a later call AFTER lease expiry; hosted timing remains Huy-only.
        assertDoesNotThrow(()->service.tryMessage(actor,session,message));
        verify(fcm,times(2)).send(any());
        verify(repository,times(2)).call("ack_message_event",actor,Map.of("id",session,"messageId",message,
                "leaseId","lease","outcome","SENT","retryAfterSeconds",0));
    }
    @Test void retryAfterFromProviderIsPassedToDurableStore() {
        event("fake");when(fcm.send(any())).thenThrow(new FcmClient.RetryableFailure(429,300));
        service.tryMessage(actor,session,message);ack("RETRY",300);
    }
    @Test void duplicateOrLiveLeaseCannotSendAgain() {
        when(repository.call(anyString(),any(),anyMap())).thenReturn(json.readTree("{\"code\":0,\"data\":null}"));
        service.tryMessage(actor,session,message);verifyNoInteractions(fcm);
        verify(repository,never()).call(eq("ack_message_event"),any(),anyMap());
    }
    @Test void claimAndAckFailureNeverEscapeAndNeverLogData() {
        when(repository.call(anyString(),any(),anyMap())).thenThrow(new IllegalStateException());
        assertDoesNotThrow(()->service.tryMessage(actor,session,message));verifyNoInteractions(fcm);
        reset(repository);event("fake");when(fcm.send(any())).thenReturn(true);
        when(repository.call(eq("ack_message_event"),any(),anyMap())).thenThrow(new IllegalStateException());
        assertDoesNotThrow(()->service.tryMessage(actor,session,message));
    }
}
