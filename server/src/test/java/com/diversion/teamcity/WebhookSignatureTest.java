package com.diversion.teamcity;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The test vectors of the Jenkins plugin's WebhookSignatureTest. */
public class WebhookSignatureTest {
    // Made with the backend's webhook signing (Svix scheme)
    static final String SECRET = "whsec_AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";
    static final String ID = "dv.whd.1";
    static final String TIMESTAMP = "1700000000";
    static final long NOW = 1700000010L;
    static final byte[] BODY = "{\"type\":\"v1.repo.review.created\",\"data\":{\"repository_id\":\"dv.repo.test\"}}"
            .getBytes(StandardCharsets.UTF_8);
    static final String SIGNATURE = "v1,oC6Q7j5orrJlmFtI3OANHlGoPY5B6wk1LhHc0YZFwlU=";

    @Test
    public void acceptsTheSignatureTheBackendMakes() {
        assertTrue(WebhookSignature.isValid(SECRET, ID, TIMESTAMP, BODY, SIGNATURE, NOW));
    }

    @Test
    public void acceptsASecretWithoutThePrefixAndOneOfSeveralSignatures() {
        String bare = SECRET.substring("whsec_".length());
        assertTrue(WebhookSignature.isValid(bare, ID, TIMESTAMP, BODY, "v1,AAAA " + SIGNATURE, NOW));
    }

    @Test
    public void rejectsAChangedBodyIdOrSecret() {
        byte[] changed = "{\"type\":\"v1.repo.review.merged\"}".getBytes(StandardCharsets.UTF_8);
        assertFalse(WebhookSignature.isValid(SECRET, ID, TIMESTAMP, changed, SIGNATURE, NOW));
        assertFalse(WebhookSignature.isValid(SECRET, "dv.whd.2", TIMESTAMP, BODY, SIGNATURE, NOW));
        String other = "whsec_AQECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";
        assertFalse(WebhookSignature.isValid(other, ID, TIMESTAMP, BODY, SIGNATURE, NOW));
    }

    @Test
    public void rejectsAnOldRequestAndMissingOrBrokenValues() {
        long late = NOW + WebhookSignature.TOLERANCE_SECONDS + 60;
        assertFalse(WebhookSignature.isValid(SECRET, ID, TIMESTAMP, BODY, SIGNATURE, late));
        assertFalse(WebhookSignature.isValid(null, ID, TIMESTAMP, BODY, SIGNATURE, NOW));
        assertFalse(WebhookSignature.isValid(SECRET, ID, TIMESTAMP, BODY, null, NOW));
        assertFalse(WebhookSignature.isValid(SECRET, ID, "soon", BODY, SIGNATURE, NOW));
        assertFalse(WebhookSignature.isValid("not base64!", ID, TIMESTAMP, BODY, SIGNATURE, NOW));
        assertFalse(WebhookSignature.isValid(SECRET, ID, TIMESTAMP, BODY, "v2," + SIGNATURE.substring(3), NOW));
    }

    @Test
    public void aTimestampThatWouldOverflowIsNotFresh() {
        // now - (now + Long.MIN_VALUE) overflows to Long.MIN_VALUE, and Math.abs of that is negative.
        assertFalse(WebhookSignature.isFresh(Long.toString(NOW + Long.MIN_VALUE), NOW));
        assertFalse(WebhookSignature.isFresh(Long.toString(Long.MAX_VALUE), NOW));
        assertFalse(WebhookSignature.isFresh(Long.toString(Long.MIN_VALUE), NOW));
        assertTrue(WebhookSignature.isFresh(Long.toString(NOW - WebhookSignature.TOLERANCE_SECONDS), NOW));
        assertTrue(WebhookSignature.isFresh(Long.toString(NOW + WebhookSignature.TOLERANCE_SECONDS), NOW));
        assertFalse(WebhookSignature.isFresh(Long.toString(NOW + WebhookSignature.TOLERANCE_SECONDS + 1), NOW));
        assertTrue(WebhookSignature.isFresh(Long.toString(Long.MAX_VALUE), Long.MAX_VALUE));
        assertTrue(WebhookSignature.isFresh(Long.toString(Long.MIN_VALUE), Long.MIN_VALUE));
    }

    @Test
    public void wellFormedSecretsDecodeToAKey() {
        assertTrue(WebhookSignature.isWellFormedSecret(SECRET));
        assertTrue(WebhookSignature.isWellFormedSecret(SECRET.substring("whsec_".length())));
        assertFalse(WebhookSignature.isWellFormedSecret("whsec_"));
        assertFalse(WebhookSignature.isWellFormedSecret("not base64!"));
    }
}
