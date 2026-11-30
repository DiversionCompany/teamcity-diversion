package com.diversion.teamcity;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Checks the signature that Diversion puts on each webhook request. Same as the Jenkins plugin. */
final class WebhookSignature {
    /** A request older or newer than this is rejected, so a captured request cannot be sent again later. */
    static final long TOLERANCE_SECONDS = 300;

    private static final String SECRET_PREFIX = "whsec_";

    private WebhookSignature() {
    }

    /**
     * True when {@code signatureHeader} holds a valid signature of this request.
     *
     * <p>The key is the base64-decoded secret (without its {@code whsec_} prefix). The signed
     * content is {@code id.timestamp.body}. The header holds one or more {@code v1,<base64>} values
     * separated by spaces.
     */
    static boolean isValid(
            String secret, String id, String timestamp, byte[] body, String signatureHeader, long nowSeconds) {
        if (secret == null || id == null || timestamp == null || signatureHeader == null) {
            return false;
        }
        if (!isFresh(timestamp, nowSeconds)) {
            return false;
        }
        byte[] expected;
        try {
            expected = sign(secret, id, timestamp.trim(), body);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
        for (String value : signatureHeader.trim().split("\\s+")) {
            if (!value.startsWith("v1,")) {
                continue;
            }
            byte[] given;
            try {
                given = Base64.getDecoder().decode(value.substring(3));
            } catch (IllegalArgumentException e) {
                continue;
            }
            if (MessageDigest.isEqual(expected, given)) {
                return true;
            }
        }
        return false;
    }

    /** True when the request's timestamp is a number at most {@link #TOLERANCE_SECONDS} from now. */
    static boolean isFresh(String timestamp, long nowSeconds) {
        if (timestamp == null) {
            return false;
        }
        try {
            long sent = Long.parseLong(timestamp.trim());
            // Bounds without subtracting the two values: a huge timestamp would overflow.
            long earliest = nowSeconds < Long.MIN_VALUE + TOLERANCE_SECONDS ? Long.MIN_VALUE : nowSeconds - TOLERANCE_SECONDS;
            long latest = nowSeconds > Long.MAX_VALUE - TOLERANCE_SECONDS ? Long.MAX_VALUE : nowSeconds + TOLERANCE_SECONDS;
            return sent >= earliest && sent <= latest;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** True when the secret decodes to a key: base64, with or without the whsec_ prefix. */
    static boolean isWellFormedSecret(String secret) {
        try {
            return key(secret).length > 0;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static byte[] sign(String secret, String id, String timestamp, byte[] body) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key(secret), "HmacSHA256"));
        mac.update((id + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8));
        return mac.doFinal(body);
    }

    private static byte[] key(String secret) {
        String trimmed = secret.trim();
        if (trimmed.startsWith(SECRET_PREFIX)) {
            trimmed = trimmed.substring(SECRET_PREFIX.length());
        }
        return Base64.getDecoder().decode(trimmed);
    }
}
