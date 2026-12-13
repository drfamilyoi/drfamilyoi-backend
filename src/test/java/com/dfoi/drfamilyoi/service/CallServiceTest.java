package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.call.ZegoCallback;
import com.dfoi.drfamilyoi.call.ZegoProperties;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import com.dfoi.drfamilyoi.exception.HttpError;
import com.dfoi.drfamilyoi.jobs.FcmClient;
import com.dfoi.drfamilyoi.jobs.Inbox;
import com.dfoi.drfamilyoi.jobs.Notification;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

/** Without ZegoCloud keys: 503 before the database is touched, so no call row exists that nobody can join. */
class CallServiceTest {

    static final String PAT = "00000000-0000-0000-0000-00000000000a";
    static final String PH = "00000000-0000-0000-0000-0000000000a1";
    static final String ID = "10000000-0000-0000-0000-000000000001";
    static final String SECRET = "callback-secret";
    static final ObjectMapper JSON = JsonMapper.builder().build();

    @Test
    void unconfiguredAnswers503AndWritesNothing() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        CallService calls = new CallService(rpc, fcm, new ZegoProperties(null, null, null), mock(Inbox.class));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(HttpError.class,
                () -> calls.start(PAT, ID, "VOICE")).getStatus());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(HttpError.class,
                () -> calls.join(PAT, ID, null)).getStatus());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(HttpError.class,
                () -> calls.callback(Map.of("event", "room_login"))).getStatus());
        verifyNoInteractions(rpc, fcm);
    }

    // A callee with no push address (or a dead one) can never ring: 422 at once, and the row is closed so the
    // session isn't blocked for 90 s. A sender failure still lets the call go ahead.
    @Test
    void startAnswers422AndClosesTheCallWhenTheCalleeCannotRing() {
        ZegoProperties zego = new ZegoProperties(1L, "0123456789abcdef0123456789abcdef", null);
        for (String token : new String[]{"null", "\"tok-dead\""}) {
            ConsultationRpc rpc = mock(ConsultationRpc.class);
            FcmClient fcm = mock(FcmClient.class);
            when(rpc.call(eq("call_start"), any())).thenReturn(JSON.readTree(
                    "{\"call_id\":\"" + ID + "\",\"session_id\":\"" + ID + "\",\"type\":\"VOICE\",\"callee_token\":" + token + "}"));
            when(fcm.send(any())).thenReturn(false);
            CallService calls = new CallService(rpc, fcm, zego, mock(Inbox.class));

            assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, assertThrows(HttpError.class,
                    () -> calls.start(PAT, ID, "VOICE")).getStatus());
            verify(rpc).call(eq("call_end"), any());
        }

        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        when(rpc.call(eq("call_start"), any())).thenReturn(JSON.readTree(
                "{\"call_id\":\"" + ID + "\",\"session_id\":\"" + ID + "\",\"type\":\"VOICE\",\"callee_token\":\"tok\"}"));
        when(fcm.send(any())).thenThrow(new IllegalStateException("FCM down"));
        assertEquals(ID, new CallService(rpc, fcm, zego, mock(Inbox.class)).start(PAT, ID, "VOICE").get("callId"));
        verify(rpc, never()).call(eq("call_end"), any());
    }

    // DFOI-362 / migration 091: every device rings, a dead one doesn't stop the others; the first answer tells the
    // rest; the end notice reaches every device; old apps (no device) keep the pre-091 RPC shape.
    @Test
    void everyDeviceRingsAndHearsTheAnswerAndTheEnd() {
        ZegoProperties zego = new ZegoProperties(1L, "0123456789abcdef0123456789abcdef", null);
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        when(rpc.call(eq("call_start"), any())).thenReturn(JSON.readTree("{\"call_id\":\"" + ID + "\",\"session_id\":\"" + ID
                + "\",\"type\":\"VIDEO\",\"callee_id\":\"" + PH + "\",\"callee_token\":\"tok-old\","
                + "\"callee_tokens\":[\"tok-a\",\"tok-dead\",\"tok-b\",\"tok-a\"]}"));
        when(fcm.send(any())).thenAnswer(i -> !((Notification) i.getArgument(0)).token().equals("tok-dead"));
        CallService calls = new CallService(rpc, fcm, zego, mock(Inbox.class));
        calls.start(PAT, ID, "VIDEO");
        // Registered devices: data only, with the callee so a signed-out device stays silent.
        verify(fcm, times(3)).send(argThat(n -> n != null && n.isDataOnly() && "INCOMING_CALL".equals(n.data().get("type"))
                && PH.equals(n.data().get("calleeId"))));
        // A pre-091 app (token not among the devices): the tray notification Android shows itself.
        verify(fcm).send(argThat(n -> n != null && !n.isDataOnly() && n.token().equals("tok-old")));
        verify(rpc, never()).call(eq("call_end"), any());

        when(rpc.call(eq("call_join"), argThat(a -> a != null && "device-a1".equals(a.get("p_device")))))
                .thenReturn(JSON.readTree("{\"call_id\":\"" + ID + "\",\"session_id\":\"" + ID
                        + "\",\"type\":\"VIDEO\",\"device\":\"device-a1\",\"answered_tokens\":[\"tok-a\",\"tok-b\"]}"));
        calls.join(PAT, ID, "device-a1");
        verify(fcm, times(2)).send(argThat(n -> n != null && n.isDataOnly()
                && "CALL_ANSWERED".equals(n.data().get("type")) && "device-a1".equals(n.data().get("deviceId"))));

        when(rpc.call(eq("call_end"), argThat(a -> a != null && !a.containsKey("p_device"))))
                .thenReturn(JSON.readTree("{\"call_id\":\"" + ID + "\",\"ended\":true,\"other_token\":\"tok-pat\","
                        + "\"end_tokens\":[\"tok-pat\",\"tok-a\",\"tok-b\"]}"));
        calls.end(PAT, ID, null);
        verify(fcm, times(3)).send(argThat(n -> n != null && "CALL_ENDED".equals(n.data().get("type"))));

        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(HttpError.class,
                () -> calls.end(PAT, ID, "bad id!")).getStatus());
    }

    @Test
    void aSecretOfTheWrongLengthIsNotConfigured() {
        assertEquals(false, new ZegoProperties(1L, "too-short", "x").configured());
        assertEquals(true, new ZegoProperties(1L, "0123456789abcdef0123456789abcdef", null).configured());
    }

    // DFOI-306: call_end and ZegoCloud's room-logout callback race to close an unanswered call. Whichever
    // claims end_notified_at (migration 074) returns other_token; the push follows the token, not "ended".

    @Test
    void logoutCallbackThatClaimsTheNoticePushesCallEnded() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        when(rpc.call(eq("call_event"), any())).thenReturn(JSON.readTree("{\"other_token\":\"tok-ph\"}"));
        CallService calls = new CallService(rpc, fcm, new ZegoProperties(null, null, SECRET), mock(Inbox.class));

        assertEquals(HttpStatus.OK, calls.callback(logout()));
        verify(fcm).send(Notification.dataOnly("tok-ph", Map.of("type", CallService.ENDED, "callId", ID)));
    }

    @Test
    void endAfterTheLogoutCallbackDoesNotPushAgain() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        when(rpc.call(eq("call_event"), any())).thenReturn(JSON.readTree("{\"other_token\":null}"));
        when(rpc.call(eq("call_end"), any())).thenReturn(JSON.readTree(
                "{\"call_id\":\"" + ID + "\",\"ended\":false,\"other_token\":null}"));
        CallService calls = new CallService(rpc, fcm, new ZegoProperties(null, null, SECRET), mock(Inbox.class));

        calls.callback(logout());
        calls.end(PAT, ID, null);
        verify(fcm, never()).send(any());
    }

    @Test
    void endPushesWheneverItClaimsTheNoticeEvenIfLogoutClosedTheCall() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        when(rpc.call(eq("call_end"), any())).thenReturn(JSON.readTree(
                "{\"call_id\":\"" + ID + "\",\"ended\":false,\"other_token\":\"tok-ph\"}"));
        CallService calls = new CallService(rpc, fcm, new ZegoProperties(null, null, null), mock(Inbox.class));

        calls.end(PAT, ID, null);
        verify(fcm).send(Notification.dataOnly("tok-ph", Map.of("type", CallService.ENDED, "callId", ID)));
    }

    @Test
    void loginCallbackPushesNothing() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        when(rpc.call(eq("call_event"), any())).thenReturn(JSON.readTree("{}"));
        CallService calls = new CallService(rpc, fcm, new ZegoProperties(null, null, SECRET), mock(Inbox.class));

        Map<String, String> fields = new java.util.HashMap<>(logout());
        fields.put("event", "room_login");
        calls.callback(fields);
        verify(fcm, never()).send(any());
    }

    @Test
    void idleEndWritesOneInboxRowPerPersonNotPerDevice() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        FcmClient fcm = mock(FcmClient.class);
        Inbox inbox = mock(Inbox.class);
        // Patient on one device, pharmacist on two (the 03/12 duplicate), plus a session whose patient has none.
        when(rpc.call(eq("claim_plan_call_timeouts"), any())).thenReturn(JSON.readTree("""
                {"endedCalls": [], "endedSessions": [
                  {"sessionId": "%s", "reason": "FREE_IDLE_TIMEOUT",
                   "patientTokens": ["tok-pat"], "pharmacistTokens": ["tok-ph-1", "tok-ph-2"]},
                  {"sessionId": "%s", "patientTokens": [], "pharmacistTokens": ["tok-ph-1"]}]}
                """.formatted(ID, PAT)));
        CallService calls = new CallService(rpc, fcm, new ZegoProperties(null, null, null), inbox);

        calls.timeouts();

        String idle = "Phiên tư vấn tự động kết thúc sau 5 phút không có cuộc gọi hoặc tin nhắn.";
        String quota = "Đã hết thời gian của lượt gọi.";
        verify(inbox).record(null, null, CallService.SESSION_ENDED_TITLE, idle,
                Map.of("type", ConsultationWorkspaceService.ENDED, "sessionId", ID, "role", "PATIENT"));
        verify(inbox).record(null, null, CallService.SESSION_ENDED_TITLE, idle,
                Map.of("type", ConsultationWorkspaceService.ENDED, "sessionId", ID, "role", "PHARMACIST"));
        // No device still gets the inbox row.
        verify(inbox).record(null, null, CallService.SESSION_ENDED_TITLE, quota,
                Map.of("type", ConsultationWorkspaceService.ENDED, "sessionId", PAT, "role", "PATIENT"));
        verify(inbox).record(null, null, CallService.SESSION_ENDED_TITLE, quota,
                Map.of("type", ConsultationWorkspaceService.ENDED, "sessionId", PAT, "role", "PHARMACIST"));
        verify(inbox, times(4)).record(any(), any(), any(), any(), any());
        // Every device still gets its push, none of them writes a second inbox row.
        verify(fcm, times(4)).send(argThat(n -> n != null && !n.isDataOnly()), eq(false));
        verify(fcm, never()).send(argThat(n -> n != null && !n.isDataOnly()));
    }

    private static Map<String, String> logout() {
        String ts = String.valueOf(Instant.now().getEpochSecond());
        return Map.of("event", "room_logout", "room_id", ID, "user_account", PAT,
                "timestamp", ts, "nonce", "n1", "signature", ZegoCallback.signature(SECRET, ts, "n1"));
    }
}
