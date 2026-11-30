package com.diversion.teamcity;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DiversionWebhookHandlerTest {

    private static final String SECRET = WebhookSignatureTest.SECRET;
    private static final String OTHER_SECRET = "whsec_AQECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";
    private static final long NOW = 1700000010L;
    private static final String TIMESTAMP = "1700000000";

    private final DiversionWebhookHandler handler = new DiversionWebhookHandler();
    private final List<String> checked = new ArrayList<>();
    private final AtomicInteger listenerReads = new AtomicInteger();

    private final List<DiversionWebhookHandler.Listener> listeners = Arrays.asList(
            listener("Main_Build", SECRET, "dv.repo.1", "main"),
            listener("Main_Tests", SECRET, "dv.repo.1", "main"),
            listener("Dev_Build", SECRET, "dv.repo.1", "dev"),
            listener("Other_Repo", OTHER_SECRET, "dv.repo.2", "main"),
            // Signed with the other repo's secret, but names dv.repo.1: it must not run for dv.repo.2's events.
            listener("Wrong_Secret", OTHER_SECRET, "dv.repo.1", "main"));

    @Test
    public void aCommitChecksTheRootsOfItsRepoAndBranch() throws Exception {
        DiversionWebhookHandler.Answer answer = send("d1", commit("dv.repo.1", "main"), SECRET);

        assertEquals(200, answer.status);
        assertEquals(Arrays.asList("Main_Build", "Main_Tests"), checked);
        assertEquals("{\"checked\":[\"Main_Build\",\"Main_Tests\"]}", answer.body);
    }

    @Test
    public void aRepeatedDeliveryIdChecksAgain() throws Exception {
        // Diversion sends one message per repo to every endpoint with the same id, and retries
        // after an error; one more check for changes costs little.
        send("d1", commit("dv.repo.1", "main"), SECRET);
        checked.clear();

        DiversionWebhookHandler.Answer answer = send("d1", commit("dv.repo.1", "main"), SECRET);

        assertEquals(200, answer.status);
        assertEquals(Arrays.asList("Main_Build", "Main_Tests"), checked);
    }

    @Test
    public void aSecretOnlyChecksRootsThatHoldIt() throws Exception {
        send("d1", commit("dv.repo.2", "main"), OTHER_SECRET);
        assertEquals(Collections.singletonList("Other_Repo"), checked);
    }

    @Test
    public void anEventWithoutABranchChecksEveryRootOfTheRepo() throws Exception {
        String body = "{\"type\":\"v1.repo.commit.created\",\"data\":{\"repository_id\":\"dv.repo.1\",\"branch_name\":null}}";
        send("d1", body, SECRET);
        assertEquals(Arrays.asList("Main_Build", "Main_Tests", "Dev_Build"), checked);
    }

    @Test
    public void otherEventsCheckNothing() throws Exception {
        String body = "{\"type\":\"v1.repo.review.created\",\"data\":{\"repository_id\":\"dv.repo.1\"}}";
        DiversionWebhookHandler.Answer answer = send("d1", body, SECRET);
        assertEquals(200, answer.status);
        assertEquals("{\"checked\":[]}", answer.body);
        assertTrue(checked.isEmpty());
    }

    @Test
    public void aWrongOrMissingSignatureIsRejected() throws Exception {
        String body = commit("dv.repo.1", "main");
        assertEquals(401, send("d1", body, "whsec_" + Base64.getEncoder().encodeToString(new byte[32])).status);

        Map<String, String> headers = headers("d2", body, SECRET);
        headers.remove("webhook-signature");
        assertEquals(401, handler.handle(headers::get, stream(body), this::listeners, NOW).status);
        assertTrue(checked.isEmpty());
    }

    @Test
    public void aStaleRequestIsRejectedBeforeTheBodyOrTheRootsAreRead() throws Exception {
        String body = commit("dv.repo.1", "main");
        Map<String, String> headers = headers("d1", body, SECRET);
        DiversionWebhookHandler.Answer answer = handler.handle(headers::get, stream(body), this::listeners,
                NOW + WebhookSignature.TOLERANCE_SECONDS + 60);
        assertEquals(401, answer.status);
        assertEquals(0, listenerReads.get());
    }

    @Test
    public void svixHeaderNamesWorkToo() throws Exception {
        String body = commit("dv.repo.1", "dev");
        Map<String, String> svix = new HashMap<>();
        for (Map.Entry<String, String> header : headers("d1", body, SECRET).entrySet()) {
            svix.put(header.getKey().replace("webhook-", "svix-"), header.getValue());
        }
        assertEquals(200, handler.handle(svix::get, stream(body), this::listeners, NOW).status);
        assertEquals(Collections.singletonList("Dev_Build"), checked);
    }

    @Test
    public void aTooLargeBodyIsRejected() throws Exception {
        byte[] big = new byte[DiversionWebhookHandler.MAX_BODY_BYTES + 1];
        Map<String, String> headers = headers("d1", "{}", SECRET);
        assertEquals(413, handler.handle(headers::get, new ByteArrayInputStream(big), this::listeners, NOW).status);
    }

    @Test
    public void aSignedBodyThatIsNotAnEventIsABadRequest() throws Exception {
        assertEquals(400, send("d1", "not json", SECRET).status);
        assertEquals(400, send("d2", "{\"type\":\"v1.repo.commit.created\",\"data\":{}}", SECRET).status);
        assertTrue(checked.isEmpty());
    }

    @Test
    public void theTestVectorOfTheJenkinsPluginIsAccepted() throws Exception {
        Map<String, String> headers = new HashMap<>();
        headers.put("webhook-id", WebhookSignatureTest.ID);
        headers.put("webhook-timestamp", WebhookSignatureTest.TIMESTAMP);
        headers.put("webhook-signature", WebhookSignatureTest.SIGNATURE);
        DiversionWebhookHandler.Answer answer = handler.handle(headers::get,
                new ByteArrayInputStream(WebhookSignatureTest.BODY), this::listeners, WebhookSignatureTest.NOW);
        assertEquals(200, answer.status);
    }

    private DiversionWebhookHandler.Answer send(String id, String body, String secret) throws Exception {
        Map<String, String> headers = headers(id, body, secret);
        return handler.handle(headers::get, stream(body), this::listeners, NOW);
    }

    private Collection<DiversionWebhookHandler.Listener> listeners() {
        listenerReads.incrementAndGet();
        return listeners;
    }

    private static Map<String, String> headers(String id, String body, String secret) throws Exception {
        byte[] signature = WebhookSignature.sign(secret, id, TIMESTAMP, body.getBytes(StandardCharsets.UTF_8));
        Map<String, String> headers = new HashMap<>();
        headers.put("webhook-id", id);
        headers.put("webhook-timestamp", TIMESTAMP);
        headers.put("webhook-signature", "v1," + Base64.getEncoder().encodeToString(signature));
        return headers;
    }

    private static ByteArrayInputStream stream(String body) {
        return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
    }

    private static String commit(String repoId, String branch) {
        return "{\"type\":\"v1.repo.commit.created\",\"data\":{\"repository_id\":\"" + repoId + "\","
                + "\"commit_id\":\"dv.commit.9\",\"branch_id\":\"dv.branch.1\",\"branch_name\":\"" + branch + "\"}}";
    }

    private DiversionWebhookHandler.Listener listener(String name, String secret, String repoId, String branch) {
        return new DiversionWebhookHandler.Listener() {
            @Override
            public String secret() {
                return secret;
            }

            @Override
            public String repoId() {
                return repoId;
            }

            @Override
            public String branchName() {
                return branch;
            }

            @Override
            public String name() {
                return name;
            }

            @Override
            public void checkForChanges() {
                checked.add(name);
            }
        };
    }
}
