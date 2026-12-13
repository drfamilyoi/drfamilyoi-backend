package com.dfoi.drfamilyoi.payment;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Hex HMAC and the constant-time compare that goes with it. */
final class Hmac {

    private Hmac() {
    }

    static String hex(String algorithm, String secret, String data) {
        try {
            Mac mac = Mac.getInstance(algorithm);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), algorithm));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(algorithm + " unavailable", e);
        }
    }

    /** Case-insensitive on the hex, constant-time on the bytes (length included). */
    static boolean sameSignature(String expected, String received) {
        byte[] a = expected.toLowerCase().getBytes(StandardCharsets.UTF_8);
        byte[] b = received.toLowerCase().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(a, b);
    }
}
