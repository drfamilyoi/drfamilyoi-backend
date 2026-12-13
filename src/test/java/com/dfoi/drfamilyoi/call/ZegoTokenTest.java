package com.dfoi.drfamilyoi.call;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** token04 layout, decrypted back with the same (fake) secret — the way ZegoCloud reads it. */
public class ZegoTokenTest {

    static final String SECRET = "0123456789abcdef0123456789abcdef"; // fake, 32 characters
    static final String USER = "00000000-0000-0000-0000-00000000000a";
    static final String ROOM = "40000000-0000-0000-0000-000000000001";

    public record Unpacked(long expire, byte[] iv, byte[] cipher) { }

    public static Unpacked unpack(String token) {
        assertTrue(token.startsWith("04"));
        ByteBuffer b = ByteBuffer.wrap(Base64.getDecoder().decode(token.substring(2))); // big-endian by default
        long expire = b.getLong();
        byte[] iv = new byte[b.getShort()];
        b.get(iv);
        byte[] cipher = new byte[b.getShort()];
        b.get(cipher);
        assertEquals(0, b.remaining(), "nothing after the cipher text");
        return new Unpacked(expire, iv, cipher);
    }

    public static JsonNode decrypt(Unpacked u, String secret) throws Exception {
        Cipher aes = Cipher.getInstance("AES/CBC/PKCS5Padding");
        aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "AES"),
                new IvParameterSpec(u.iv()));
        return JsonMapper.builder().build().readTree(new String(aes.doFinal(u.cipher()), StandardCharsets.UTF_8));
    }

    @Test
    void packsExpireIvAndCipherAndDecryptsToTheTokenInfo() throws Exception {
        String token = ZegoToken.generate04(1234567890L, USER, SECRET, 3600, "{\"room_id\":\"r\"}",
                1_700_000_000L, new SecureRandom());
        Unpacked u = unpack(token);
        assertEquals(1_700_003_600L, u.expire());
        assertEquals(16, u.iv().length);
        assertEquals(0, u.cipher().length % 16);

        JsonNode info = decrypt(u, SECRET);
        assertEquals(1234567890L, info.path("app_id").asLong());
        assertEquals(USER, info.path("user_id").asString());
        assertEquals(1_700_000_000L, info.path("ctime").asLong());
        assertEquals(1_700_003_600L, info.path("expire").asLong());
        assertTrue(info.path("nonce").asLong() >= 0);
        assertEquals("{\"room_id\":\"r\"}", info.path("payload").asString());
    }

    @Test
    void forRoomLocksTheTokenToOneRoomForOneHour() throws Exception {
        long before = System.currentTimeMillis() / 1000;
        JsonNode info = decrypt(unpack(ZegoToken.forRoom(1L, SECRET, USER, ROOM)), SECRET);
        assertEquals(info.path("ctime").asLong() + 3600, info.path("expire").asLong());
        assertTrue(info.path("ctime").asLong() >= before);
        JsonNode payload = JsonMapper.builder().build().readTree(info.path("payload").asString());
        assertEquals(ROOM, payload.path("room_id").asString());
        assertEquals(1, payload.path("privilege").path("1").asInt());
        assertEquals(1, payload.path("privilege").path("2").asInt());
        assertTrue(payload.has("stream_id_list") && payload.path("stream_id_list").isNull());
    }

    @Test
    void refusesWhatTheReferenceRefuses() {
        SecureRandom r = new SecureRandom();
        assertThrows(IllegalArgumentException.class, () -> ZegoToken.generate04(0, USER, SECRET, 60, "", 1, r));
        assertThrows(IllegalArgumentException.class, () -> ZegoToken.generate04(1, "", SECRET, 60, "", 1, r));
        assertThrows(IllegalArgumentException.class, () -> ZegoToken.generate04(1, USER, "short", 60, "", 1, r));
        assertThrows(IllegalArgumentException.class, () -> ZegoToken.generate04(1, USER, SECRET, 0, "", 1, r));
    }
}
