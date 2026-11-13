package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.call.ZegoCallback;
import com.dfoi.drfamilyoi.call.ZegoProperties;
import com.dfoi.drfamilyoi.call.ZegoRecordingClient;
import com.dfoi.drfamilyoi.call.ZegoRecordingProperties;
import com.dfoi.drfamilyoi.consultation.ConsultationRpc;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** fix #3 — ghi âm cuộc gọi: bắt đầu một lần, callback có chữ ký, không bao giờ làm hỏng cuộc gọi. */
class CallRecordingServiceTest {

    static final String CALL = "10000000-0000-0000-0000-000000000001";
    static final String CALLEE = "00000000-0000-0000-0000-0000000000a1";
    static final String SECRET = "callback-secret";
    static final ObjectMapper JSON = JsonMapper.builder().build();
    static final ZegoProperties ZEGO = new ZegoProperties(1L, "0123456789abcdef0123456789abcdef", SECRET);
    static final ZegoRecordingProperties REC = new ZegoRecordingProperties(
            "https://ref.storage.supabase.co/storage/v1/s3", "ap-southeast-1", "key", "secret", null, null, null);

    private static CallRecordingService service(ConsultationRpc rpc, ZegoRecordingClient client, ZegoRecordingProperties rec) {
        return new CallRecordingService(rpc, null, null, ZEGO, rec, client, Runnable::run);
    }

    @Test
    void withoutS3KeysNothingHappens() {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        ZegoRecordingClient client = mock(ZegoRecordingClient.class);
        service(rpc, client, new ZegoRecordingProperties(null, null, null, null, null, null, null))
                .startQuietly(CALL, CALLEE);
        verifyNoInteractions(rpc, client);
    }

    @Test
    void calleeJoinStartsOneRecording() throws Exception {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        ZegoRecordingClient client = mock(ZegoRecordingClient.class);
        when(rpc.call(eq("call_recording_start"), any())).thenReturn(JSON.readTree("\"rec-1\""));
        when(client.start(ZEGO, REC, CALL)).thenReturn("TASK123");
        service(rpc, client, REC).startQuietly(CALL, CALLEE);
        verify(rpc).call(eq("call_recording_started"),
                argThat(m -> CALL.equals(m.get("p_call")) && "TASK123".equals(m.get("p_task"))));
    }

    @Test
    void alreadyClaimedOrCallerSkipsZego() throws Exception {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        ZegoRecordingClient client = mock(ZegoRecordingClient.class);
        when(rpc.call(eq("call_recording_start"), any())).thenReturn(JSON.readTree("null"));
        service(rpc, client, REC).startQuietly(CALL, CALLEE);
        verifyNoInteractions(client);
    }

    @Test
    void zegoFailureIsRecordedNotThrown() throws Exception {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        ZegoRecordingClient client = mock(ZegoRecordingClient.class);
        when(rpc.call(eq("call_recording_start"), any())).thenReturn(JSON.readTree("\"rec-1\""));
        when(client.start(ZEGO, REC, CALL)).thenThrow(new IllegalStateException("StartRecord 52000101 denied"));
        service(rpc, client, REC).startQuietly(CALL, CALLEE);
        verify(rpc).call(eq("call_recording_failed"), argThat(m -> CALL.equals(m.get("p_call"))));
        verify(rpc, never()).call(eq("call_recording_started"), any());
    }

    @Test
    void uploadCallbackNeedsAValidSignatureAndStoresThePath() throws Exception {
        ConsultationRpc rpc = mock(ConsultationRpc.class);
        CallRecordingService s = service(rpc, mock(ZegoRecordingClient.class), REC);
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String body = """
                {"app_id":1,"task_id":"TASK123","room_id":"%s","event_type":1,"nonce":"42","timestamp":"%s",
                 "signature":"%s","detail":{"upload_status":1,"file_info":[{"file_id":"TASK123_mix.mp3",
                 "file_size":240000,"duration":61000}]}}""";
        JsonNode bad = JSON.readTree(body.formatted(CALL, ts, "nope"));
        assertEquals(HttpStatus.UNAUTHORIZED, s.callback(bad));
        verifyNoInteractions(rpc);

        JsonNode good = JSON.readTree(body.formatted(CALL, ts, ZegoCallback.signature(SECRET, ts, "42")));
        assertEquals(HttpStatus.OK, s.callback(good));
        verify(rpc).call(eq("call_recording_uploaded"), argThat(m -> "TASK123".equals(m.get("p_task"))
                && (CALL + "/TASK123_mix.mp3").equals(m.get("p_path"))
                && Long.valueOf(240000).equals(m.get("p_bytes")) && Long.valueOf(61000).equals(m.get("p_duration_ms"))));
    }

    @Test
    void startBodyIsMixedAudioOnlyMp3AtLowBitrateIntoSupabaseS3() {
        Map<String, Object> body = ZegoRecordingClient.startBody(REC, CALL);
        @SuppressWarnings("unchecked") Map<String, Object> in = (Map<String, Object>) body.get("RecordInputParams");
        @SuppressWarnings("unchecked") Map<String, Object> out = (Map<String, Object>) body.get("RecordOutputParams");
        @SuppressWarnings("unchecked") Map<String, Object> storage = (Map<String, Object>) out.get("StorageParams");
        @SuppressWarnings("unchecked") Map<String, Object> mix = (Map<String, Object>) in.get("MixConfig");
        assertEquals(CALL, body.get("RoomId"));
        assertEquals(2, in.get("RecordMode"));
        assertEquals(1, in.get("StreamType"));
        assertEquals(Map.of("Bitrate", 32000), mix.get("MixOutputAudioConfig"));
        assertFalse(mix.containsKey("MixOutputVideoConfig"));
        assertEquals("mp3", out.get("OutputFileFormat"));
        assertEquals(CALL + "/", out.get("OutputFolder"));
        assertEquals(10, storage.get("Vendor"));
        assertEquals("call-recordings", storage.get("Bucket"));
        assertEquals(true, storage.get("S3ForcePathStyle"));
        assertTrue(String.valueOf(out.get("CallbackUrl")).endsWith("/zego/recording-callback"));
    }

    @Test
    void signatureIsMd5OfAppNonceSecretTimestamp() {
        // md5("1" + "abcd" + "s" + "100") = md5("1abcds100")
        assertEquals("7ffaa9ee1dcd808b5df3c62c57b1fd05", ZegoRecordingClient.signature(1L, "abcd", "s", 100L));
    }
}
