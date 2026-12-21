package com.dfoi.drfamilyoi.call;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ZegoCloud token04, ported from the official {@code ZEGOCLOUD/zego_server_assistant}
 * ({@code token/java/token04/.../TokenServerAssistant.java} and {@code token/go/src/token04/token04.go}):
 *
 * <pre>
 * json   = {app_id, user_id, ctime, expire, nonce, payload}            (seconds; payload is a JSON string)
 * cipher = AES/CBC/PKCS5Padding(json, key = serverSecret bytes, iv = 16 random bytes)
 * token  = "04" + base64( int64 expire | int16 len + iv | int16 len + cipher )   (big-endian)
 * </pre>
 *
 * The payload is the "authorization" form of the token: it only logs in to {@code room_id}, so a token for one
 * call cannot join another. Privilege keys 1 (login) and 2 (publish) are both on.
 */
public final class ZegoToken {

    public static final long LIFETIME_SECONDS = 3600;
    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final SecureRandom RANDOM = new SecureRandom();

    private ZegoToken() {
    }

    /** A one-hour token for {@code userId} that can enter room {@code roomId} only. */
    public static String forRoom(long appId, String serverSecret, String userId, String roomId) {
        Map<String, Object> privilege = new LinkedHashMap<>();
        privilege.put("1", 1);
        privilege.put("2", 1);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("room_id", roomId);
        payload.put("privilege", privilege);
        payload.put("stream_id_list", null);
        return generate04(appId, userId, serverSecret, LIFETIME_SECONDS, JSON.writeValueAsString(payload),
                System.currentTimeMillis() / 1000, RANDOM);
    }

    static String generate04(long appId, String userId, String secret, long effectiveSeconds, String payload,
                             long nowSeconds, SecureRandom random) {
        if (appId <= 0) throw new IllegalArgumentException("appId");
        if (userId == null || userId.isEmpty() || userId.length() > 64) throw new IllegalArgumentException("userId");
        if (secret == null || secret.length() != 32) throw new IllegalArgumentException("secret must be 32 characters");
        if (effectiveSeconds <= 0) throw new IllegalArgumentException("effectiveSeconds");

        long expire = nowSeconds + effectiveSeconds;
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("app_id", appId);
        info.put("user_id", userId);
        info.put("ctime", nowSeconds);
        info.put("expire", expire);
        info.put("nonce", random.nextInt(Integer.MAX_VALUE)); // Go's rand.Int31: non-negative
        info.put("payload", payload);

        byte[] iv = new byte[16];
        random.nextBytes(iv);
        byte[] cipher;
        try {
            Cipher aes = Cipher.getInstance("AES/CBC/PKCS5Padding");
            aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "AES"),
                    new IvParameterSpec(iv));
            cipher = aes.doFinal(JSON.writeValueAsString(info).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("token04 encryption failed", e);
        }

        ByteBuffer out = ByteBuffer.allocate(8 + 2 + iv.length + 2 + cipher.length).order(ByteOrder.BIG_ENDIAN);
        out.putLong(expire);
        out.putShort((short) iv.length).put(iv);
        out.putShort((short) cipher.length).put(cipher);
        return "04" + Base64.getEncoder().encodeToString(out.array());
    }
}
