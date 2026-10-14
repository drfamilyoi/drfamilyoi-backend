package com.dfoi.drfamilyoi.call;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ZegoCallbackTest {

    static final String SECRET = "fake-callback-secret";
    static final String ROOM = "40000000-0000-0000-0000-000000000001";
    static final String USER = "00000000-0000-0000-0000-0000000000a1";

    static Map<String, String> signed(long timestamp, Map<String, String> body) {
        Map<String, String> f = new HashMap<>(body);
        f.put("timestamp", String.valueOf(timestamp));
        f.put("nonce", "350176");
        f.put("signature", ZegoCallback.signature(SECRET, String.valueOf(timestamp), "350176"));
        return f;
    }

    @Test
    void signatureIsSha1OfTheSortedSecretTimestampAndNonce() {
        // sort(["fake-callback-secret", "1499676978", "350176"]) = 1499676978, 350176, fake-callback-secret
        // sha1("1499676978350176fake-callback-secret"), computed independently with `sha1sum`
        assertEquals("4a096ab0536db66fb1c0885143d889ff285599e4",
                ZegoCallback.signature(SECRET, "1499676978", "350176"));
        assertEquals(ZegoCallback.signature(SECRET, "1499676978", "350176"),
                ZegoCallback.signature(SECRET, "350176", "1499676978")); // order-independent by construction
    }

    @Test
    void verifiesOnlyAFreshCorrectSignature() {
        Instant now = Instant.ofEpochSecond(1_800_000_000L);
        Map<String, String> ok = signed(now.getEpochSecond() - 30, Map.of());
        assertTrue(ZegoCallback.verify(SECRET, ok, now));

        Map<String, String> upper = new HashMap<>(ok);
        upper.put("signature", ok.get("signature").toUpperCase());
        assertTrue(ZegoCallback.verify(SECRET, upper, now));

        assertFalse(ZegoCallback.verify("another-secret", ok, now));
        Map<String, String> tampered = new HashMap<>(ok);
        tampered.put("nonce", "350177");
        assertFalse(ZegoCallback.verify(SECRET, tampered, now));
        assertFalse(ZegoCallback.verify(SECRET, signed(now.getEpochSecond() - 3600, Map.of()), now)); // replayed later
        Map<String, String> missing = new HashMap<>(ok);
        missing.remove("signature");
        assertFalse(ZegoCallback.verify(SECRET, missing, now));
        assertFalse(ZegoCallback.verify(null, ok, now));
    }

    @Test
    void mapsRoomLoginAndLogoutToCallEvents() {
        var login = ZegoCallback.event(Map.of("event", "room_login", "room_id", ROOM, "user_account", USER,
                "login_time", "1499676978027")).orElseThrow();
        assertEquals(new ZegoCallback.Event(ROOM, USER, "login", Instant.ofEpochMilli(1499676978027L)), login);

        var logout = ZegoCallback.event(Map.of("event", "room_logout", "room_id", ROOM, "user_account", USER,
                "login_time", "1663740623660", "logout_time", "1663740627986", "reason", "0")).orElseThrow();
        assertEquals(new ZegoCallback.Event(ROOM, USER, "logout", Instant.ofEpochMilli(1663740627986L)), logout);

        // a missing time: call_event uses its own clock
        var untimed = ZegoCallback.event(Map.of("event", "room_login", "room_id", ROOM.toUpperCase(),
                "user_account", USER)).orElseThrow();
        assertEquals(ROOM, untimed.callId());
        assertEquals(null, untimed.at());
    }

    @Test
    void ignoresRoomsAndUsersThatAreNotOurs() {
        assertTrue(ZegoCallback.event(Map.of("event", "room_login", "room_id", "rid_1242649",
                "user_account", USER)).isEmpty());
        assertTrue(ZegoCallback.event(Map.of("event", "room_login", "room_id", ROOM,
                "user_account", "888120154")).isEmpty());
        assertTrue(ZegoCallback.event(Map.of("event", "stream_create", "room_id", ROOM,
                "user_account", USER)).isEmpty());
        assertTrue(ZegoCallback.event(Map.of()).isEmpty());
    }
}
