package com.dfoi.drfamilyoi.call;

import com.dfoi.drfamilyoi.consultation.ConsultationRpc;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;

/**
 * ZegoCloud's room callbacks ("Callback configuration description", "User logged in" / "User logged out",
 * zegocloud.com/docs/real-time-video-server/callback/...): a POST whose fields are all strings — {@code event}
 * ({@code room_login} / {@code room_logout}), {@code timestamp} (seconds), {@code nonce}, {@code signature},
 * {@code room_id}, {@code user_account} (the user id the client logged in with), {@code login_time} /
 * {@code logout_time} (milliseconds). The docs say "JSON, UrlDecode it" while their sample reads
 * {@code $_POST}, so the controller accepts both and values are URL-decoded here.
 *
 * Signature: {@code sha1(join(sort([callbackSecret, timestamp, nonce])))}, lowercase hex. It covers only
 * those three values, not the body — hence the freshness window: a captured signature is useless after it.
 */
public final class ZegoCallback {

    /** ZegoCloud retries for about a minute (2+4+8+16+32 s); the rest is clock skew. */
    static final long MAX_AGE_SECONDS = 600;

    /** What {@code call_event} needs: a room that is a call id and a user that is a user id. */
    public record Event(String callId, String userId, String kind, Instant at) {
    }

    private ZegoCallback() {
    }

    public static boolean verify(String secret, Map<String, String> fields, Instant now) {
        String timestamp = field(fields, "timestamp");
        String nonce = field(fields, "nonce");
        String signature = field(fields, "signature");
        if (secret == null || secret.isBlank() || timestamp == null || nonce == null || signature == null) return false;
        try {
            if (Math.abs(now.getEpochSecond() - Long.parseLong(timestamp)) > MAX_AGE_SECONDS) return false;
        } catch (NumberFormatException e) {
            return false;
        }
        String expected = signature(secret, timestamp, nonce);
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                signature.toLowerCase().getBytes(StandardCharsets.US_ASCII));
    }

    static String signature(String secret, String timestamp, String nonce) {
        String[] parts = {secret, timestamp, nonce};
        Arrays.sort(parts); // PHP sort(SORT_STRING): byte order, the same as String order for ASCII
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1")
                    .digest(String.join("", parts).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 unavailable", e);
        }
    }

    /** Empty for an event we don't record or a room that is not one of our calls. */
    public static Optional<Event> event(Map<String, String> fields) {
        String kind = switch (String.valueOf(field(fields, "event"))) {
            case "room_login" -> "login";
            case "room_logout" -> "logout";
            default -> null;
        };
        String room = field(fields, "room_id");
        String user = field(fields, "user_account");
        if (kind == null || !isUuid(room) || !isUuid(user)) return Optional.empty();
        Instant at = millis(field(fields, kind.equals("login") ? "login_time" : "logout_time"));
        return Optional.of(new Event(room.toLowerCase(), user.toLowerCase(), kind, at));
    }

    private static boolean isUuid(String s) {
        return s != null && ConsultationRpc.UUID_TEXT.matcher(s).matches();
    }

    /** Missing or garbled → null; {@code call_event} then uses its own clock. */
    private static Instant millis(String value) {
        try {
            return value == null ? null : Instant.ofEpochMilli(Long.parseLong(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String field(Map<String, String> fields, String name) {
        String v = fields.get(name);
        if (v == null) return null;
        try {
            return URLDecoder.decode(v, StandardCharsets.UTF_8).strip();
        } catch (IllegalArgumentException e) {
            return v.strip();
        }
    }
}
