package com.dfoi.drfamilyoi.call;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ZegoCloud Cloud Recording server API ({@code https://cloudrecord-api.zego.im/?Action=StartRecord}). Ký theo
 * "Accessing server APIs" bản 2.0: {@code Signature = md5(AppId + SignatureNonce + ServerSecret + Timestamp)}.
 *
 * Ghi âm trộn (RecordMode 2), chỉ âm thanh (StreamType 1), mp3 ở {@link ZegoRecordingProperties#bitrate()}; phòng
 * trống 15 giây thì Zego tự dừng và tải tệp lên (không cần StopRecord). Tệp nằm ở {@code <bucket>/<callId>/…mp3}.
 */
@Component
public class ZegoRecordingClient {

    static final String API = "https://cloudrecord-api.zego.im/";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RestClient http;

    public ZegoRecordingClient(RestClient.Builder builder) {
        this.http = builder.build();
    }

    /** Trả TaskId; ném lỗi khi Zego từ chối (Code ≠ 0) hoặc không gọi được. */
    public String start(ZegoProperties zego, ZegoRecordingProperties rec, String callId) {
        Map<String, Object> body = startBody(rec, callId);
        long ts = System.currentTimeMillis() / 1000;
        String nonce = nonce();
        JsonNode r = http.post()
                .uri(API + "?Action=StartRecord&AppId={a}&SignatureNonce={n}&Timestamp={t}&SignatureVersion=2.0&Signature={s}",
                        zego.appId(), nonce, ts, signature(zego.appId(), nonce, zego.serverSecret(), ts))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve().body(JsonNode.class);
        if (r == null || r.path("Code").asLong(-1) != 0) {
            throw new IllegalStateException("StartRecord " + (r == null ? "no body" : r.path("Code").asLong(-1) + " "
                    + r.path("Message").asString("")));
        }
        return r.path("Data").path("TaskId").asString();
    }

    public static Map<String, Object> startBody(ZegoRecordingProperties rec, String callId) {
        Map<String, Object> mix = new LinkedHashMap<>();
        mix.put("MixMode", 2);
        mix.put("MixOutputStreamId", "rec_" + callId.replace("-", ""));
        mix.put("MixOutputAudioConfig", Map.of("Bitrate", rec.bitrate()));
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("RecordMode", 2);
        input.put("StreamType", 1);
        input.put("MaxIdleTime", 15);
        input.put("MaxRecordTime", 3600);
        input.put("MixConfig", mix);
        Map<String, Object> storage = new LinkedHashMap<>();
        storage.put("Vendor", 10);
        storage.put("Region", rec.s3Region());
        storage.put("Bucket", rec.bucketName());
        storage.put("AccessKeyId", rec.s3AccessKeyId());
        storage.put("AccessKeySecret", rec.s3SecretAccessKey());
        storage.put("EndPoint", rec.s3Endpoint());
        storage.put("S3ForcePathStyle", true);
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("OutputFileFormat", "mp3");
        output.put("OutputFolder", callId + "/");
        output.put("OutputFileRule", 1);
        output.put("CallbackUrl", rec.callback());
        output.put("StorageParams", storage);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("RoomId", callId);
        body.put("RecordInputParams", input);
        body.put("RecordOutputParams", output);
        return body;
    }

    public static String signature(long appId, String nonce, String serverSecret, long timestamp) {
        try {
            byte[] d = MessageDigest.getInstance("MD5")
                    .digest((appId + nonce + serverSecret + timestamp).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 unavailable", e);
        }
    }

    private static String nonce() {
        byte[] b = new byte[8];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
