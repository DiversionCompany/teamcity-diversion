package com.diversion.teamcity;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.VcsFileNotFoundException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DiversionApiClientTest {

    private static final String TOKEN = "dvk_clienttoken";

    private HttpServer server;
    /** Another origin, like the storage that a blob redirect points to. */
    private HttpServer storage;
    private String url;
    private String storageUrl;
    /** Answers by request path (without the query). */
    private final Map<String, Answer> answers = new ConcurrentHashMap<>();
    private final List<String> requests = new ArrayList<>();
    private final Map<String, String> authorizationByPath = new ConcurrentHashMap<>();

    private static final class Answer {
        final int status;
        final byte[] body;
        final String location;

        Answer(int status, String body, String location) {
            this.status = status;
            this.body = body.getBytes(StandardCharsets.UTF_8);
            this.location = location;
        }
    }

    @Before
    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::serve);
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v0";
        storage = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        storage.createContext("/", this::serve);
        storage.start();
        storageUrl = "http://127.0.0.1:" + storage.getAddress().getPort();
    }

    @After
    public void stop() {
        server.stop(0);
        storage.stop(0);
    }

    private void serve(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        String query = exchange.getRequestURI().getRawQuery();
        synchronized (requests) {
            requests.add(exchange.getRequestMethod() + " " + path + (query == null ? "" : "?" + query));
        }
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        String pathAndQuery = path + (query == null ? "" : "?" + query);
        authorizationByPath.put(pathAndQuery, authorization == null ? "none" : authorization);
        Answer answer = answers.containsKey(pathAndQuery) ? answers.get(pathAndQuery) : answers.get(path);
        if (answer == null) {
            answer = new Answer(404, "{\"detail\":\"No such path\"}", null);
        }
        if (answer.location != null) {
            exchange.getResponseHeaders().add("Location", answer.location);
        }
        exchange.sendResponseHeaders(answer.status, answer.body.length == 0 ? -1 : answer.body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(answer.body);
        }
    }

    /** The test servers listen on 127.0.0.1, so the redirect check sees a public address instead. */
    private DiversionApiClient client() throws VcsException {
        return new DiversionApiClient(url + "/", TOKEN,
                host -> new InetAddress[]{InetAddress.getByName("203.0.113.10")});
    }

    @Test
    public void branchHeadMatchesTheNameExactlyAndSendsTheToken() throws Exception {
        answers.put("/v0/repos/dv.repo.1/branches", new Answer(200, "{\"object\":\"Branch\",\"items\":["
                + "{\"branch_name\":\"Main\",\"branch_id\":\"dv.branch.2\",\"commit_id\":\"dv.commit.9\"},"
                + "{\"branch_name\":\"main\",\"branch_id\":\"dv.branch.1\",\"commit_id\":\"dv.commit.7\"}]}", null));

        assertEquals("dv.commit.7", client().branchHead("dv.repo.1", "main"));
        assertEquals("Bearer " + TOKEN, authorizationByPath.get("/v0/repos/dv.repo.1/branches"));
        try {
            client().branchHead("dv.repo.1", "dev");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("no branch named 'dev'"));
            assertTrue(e.getMessage().contains("Main"));
        }
    }

    @Test
    public void commitsStartAtTheGivenCommit() throws Exception {
        answers.put("/v0/repos/dv.repo.1/commits", new Answer(200, "{\"object\":\"Commit\",\"items\":["
                + "{\"commit_id\":\"dv.commit.30\",\"commit_message\":\"third\",\"created_ts\":1700000000,"
                + "\"branch_id\":\"dv.branch.1\",\"parents\":[\"dv.commit.21\",\"dv.commit.25\"],"
                + "\"author\":{\"id\":\"u1\",\"name\":\"dev\",\"full_name\":\"Dev One\",\"email\":\"dev@example.com\"}},"
                + "{\"commit_id\":\"dv.commit.1\",\"created_ts\":1600000000,\"branch_id\":\"dv.branch.1\","
                + "\"parents\":[],\"author\":{\"id\":\"u2\"}}]}", null));

        List<ApiCommit> commits = client().commits("dv.repo.1", "dv.commit.30", 100, 50);

        assertEquals("GET /v0/repos/dv.repo.1/commits?ref_ids=dv.commit.30&skip=100&limit=50",
                requests.get(0));
        assertEquals(2, commits.size());
        ApiCommit first = commits.get(0);
        assertEquals(30L, first.number);
        assertEquals("dv.commit.21", first.firstParent());
        assertEquals("third", first.message);
        assertEquals("Dev One <dev@example.com>", first.author);
        assertEquals(1700000000000L, first.date.getTime());
        assertNull(commits.get(1).firstParent());
        assertEquals("u2", commits.get(1).author);
    }

    @Test
    public void compareStreamsItemsAndReportsRestrictedFiles() throws Exception {
        answers.put("/v0/repos/dv.repo.1/compare", new Answer(200, "{\"items\":["
                + "{\"status\":2,\"other_item\":{\"path\":\"new.txt\",\"mode\":33188,\"blob\":{\"size\":3}}},"
                + "{\"status\":3,\"base_item\":{\"path\":\"a.txt\",\"mode\":33188},"
                + "\"other_item\":{\"path\":\"b.txt\",\"prev_path\":\"a.txt\",\"mode\":33188}},"
                + "{\"status\":4,\"base_item\":{\"path\":\"dir\",\"mode\":16877}}],"
                + "\"object\":\"ComparisonItem\",\"cascaded_changes_count\":0,\"has_restricted_files\":true}", null));
        List<ApiChange> changes = new ArrayList<>();

        boolean restricted = client().compare("dv.repo.1", "dv.commit.4", "dv.commit.9", changes::add);

        assertTrue(restricted);
        assertEquals("GET /v0/repos/dv.repo.1/compare?other_id=dv.commit.9&recurse=all_changes&base_id=dv.commit.4",
                requests.get(0));
        assertEquals(Arrays.asList("ADD new.txt", "REMOVE a.txt", "ADD b.txt", "REMOVE folder dir"),
                describeInOrder(changes));
    }

    private static List<String> describeInOrder(List<ApiChange> changes) {
        List<String> result = new ArrayList<>();
        for (ApiChange change : changes) {
            result.addAll(ChangeMapperTest.describe(ChangeMapper.edits(Collections.singletonList(change))));
        }
        return result;
    }

    @Test
    public void compareCanStopEarlyAndOmitsTheBaseForTheEmptyTree() throws Exception {
        answers.put("/v0/repos/dv.repo.1/compare", new Answer(200, "{\"items\":["
                + "{\"status\":2,\"other_item\":{\"path\":\"a\",\"mode\":33188}},"
                + "{\"status\":2,\"other_item\":{\"path\":\"b\",\"mode\":33188}}]}", null));
        List<ApiChange> changes = new ArrayList<>();

        client().compare("dv.repo.1", null, "dv.commit.1", change -> changes.add(change) && false);

        assertEquals(1, changes.size());
        assertEquals("GET /v0/repos/dv.repo.1/compare?other_id=dv.commit.1&recurse=all_changes", requests.get(0));
    }

    @Test
    public void errorsNameTheStatusAndNeverTheToken() throws Exception {
        answers.put("/v0/repos/dv.repo.1/branches", new Answer(429, "{\"title\":\"Too Many Requests\"}", null));
        answers.put("/v0/repos/dv.repo.2/branches", new Answer(401, "{\"detail\":\"Bad token\\nline\"}", null));
        answers.put("/v0/repos/dv.repo.3/branches", new Answer(500, "not json", null));

        assertError("dv.repo.1", "answered 429", "TeamCity tries again later");
        assertError("dv.repo.2", "answered 401", "Check the API token");
        assertError("dv.repo.2", "Details: Bad token line", null);
        assertError("dv.repo.3", "answered 500", "Diversion had an error");
    }

    private void assertError(String repoId, String part, String hint) throws VcsException {
        try {
            client().branchHead(repoId, "main");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(part));
            if (hint != null) {
                assertTrue(e.getMessage(), e.getMessage().contains(hint));
            }
            assertFalse(e.getMessage().contains(TOKEN));
        }
    }

    @Test
    public void aTooLargeAnswerIsNotRead() throws Exception {
        StringBuilder big = new StringBuilder("{\"items\":[], \"pad\":\"");
        while (big.length() <= DiversionApiClient.MAX_ANSWER_BYTES) {
            big.append("xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx");
        }
        big.append("\"}");
        answers.put("/v0/repos/dv.repo.1/branches", new Answer(200, big.toString(), null));
        try {
            client().branchHead("dv.repo.1", "main");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("larger than"));
        }
    }

    private static final String BLOBS = "/v0/repos/dv.repo.1/blobs/dv.commit.3/";

    @Test
    public void fileContentFollowsA204RedirectToStorageWithoutTheToken() throws Exception {
        answers.put(BLOBS + "Source/My%20File.cpp", new Answer(204, "", storageUrl + "/storage/blob1?sig=abc"));
        answers.put("/storage/blob1", new Answer(200, "content", null));

        assertArrayEquals(bytes("content"), client().fileContent("dv.repo.1", "dv.commit.3", "Source/My File.cpp"));
        assertEquals("Bearer " + TOKEN, authorizationByPath.get(BLOBS + "Source/My%20File.cpp"));
        assertEquals("none", authorizationByPath.get("/storage/blob1?sig=abc"));
    }

    @Test
    public void fileContentKeepsTheTokenForARedirectBackToTheApi() throws Exception {
        // A grouped blob redirects to the same endpoint with force_blob_embedding=true.
        String embedded = BLOBS + "grouped.bin?force_blob_embedding=true";
        answers.put(BLOBS + "grouped.bin", new Answer(204, "", url.replace("/v0", "") + embedded));
        answers.put(embedded, new Answer(200, "grouped", null));

        assertArrayEquals(bytes("grouped"), client().fileContent("dv.repo.1", "dv.commit.3", "grouped.bin"));
        assertEquals("Bearer " + TOKEN, authorizationByPath.get(embedded));
    }

    @Test
    public void aRedirectToAnotherHostOnAnInternalAddressIsRefused() throws Exception {
        String storage = storageUrl.replace("127.0.0.1", "localhost");
        answers.put(BLOBS + "internal.txt", new Answer(204, "", storage + "/storage/internal"));
        answers.put("/storage/internal", new Answer(200, "secret", null));
        // A public API host; the storage host resolves to an internal address.
        DiversionApiClient client = new DiversionApiClient(url, TOKEN, host -> new InetAddress[]{
                InetAddress.getByName(host.equals("127.0.0.1") ? "203.0.113.10" : "10.0.0.7")});
        try {
            client.fileContent("dv.repo.1", "dv.commit.3", "internal.txt");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("internal address"));
        }
        assertEquals(1, requests.size());
    }

    @Test
    public void anOnPremApiMayRedirectToInternalStorage() throws Exception {
        String storage = storageUrl.replace("127.0.0.1", "localhost");
        answers.put(BLOBS + "onprem.txt", new Answer(204, "", storage + "/storage/onprem"));
        answers.put("/storage/onprem", new Answer(200, "onprem", null));
        // The API host itself is internal, so this is an on-prem deployment.
        DiversionApiClient client = new DiversionApiClient(url, TOKEN, host -> new InetAddress[]{
                InetAddress.getByName(host.equals("127.0.0.1") ? "10.0.0.5" : "10.0.0.6")});

        assertArrayEquals(bytes("onprem"), client.fileContent("dv.repo.1", "dv.commit.3", "onprem.txt"));
        assertEquals("none", authorizationByPath.get("/storage/onprem"));
    }

    @Test
    public void aTargetThatDoesNotResolveHereIsLeftToTheProxy() throws Exception {
        String storage = storageUrl.replace("127.0.0.1", "localhost");
        answers.put(BLOBS + "proxied.txt", new Answer(204, "", storage + "/storage/proxied"));
        answers.put("/storage/proxied", new Answer(200, "proxied", null));
        // Behind a proxy without outside DNS: no host resolves on the TeamCity server.
        DiversionApiClient client = new DiversionApiClient(url, TOKEN, host -> {
            throw new java.net.UnknownHostException(host);
        });

        assertArrayEquals(bytes("proxied"), client.fileContent("dv.repo.1", "dv.commit.3", "proxied.txt"));
    }

    @Test
    public void aRedirectBackToTheApiIsFollowedAlsoOnAnInternalAddress() throws Exception {
        String embedded = BLOBS + "grouped.bin?force_blob_embedding=true";
        answers.put(BLOBS + "grouped.bin", new Answer(204, "", url.replace("/v0", "") + embedded));
        answers.put(embedded, new Answer(200, "grouped", null));
        assertArrayEquals(bytes("grouped"),
                new DiversionApiClient(url, TOKEN).fileContent("dv.repo.1", "dv.commit.3", "grouped.bin"));
    }

    @Test
    public void internalAddressesAreRecognized() throws Exception {
        for (String address : new String[]{"127.0.0.1", "::1", "10.1.2.3", "172.16.0.1", "192.168.1.1",
                "169.254.169.254", "fe80::1", "fd00::1", "fc00::1", "0.0.0.0", "::", "224.0.0.1", "ff02::1"}) {
            assertTrue(address, DiversionApiClient.isInternal(InetAddress.getByName(address)));
        }
        for (String address : new String[]{"203.0.113.10", "8.8.8.8", "2001:4860:4860::8888", "172.32.0.1"}) {
            assertFalse(address, DiversionApiClient.isInternal(InetAddress.getByName(address)));
        }
    }

    @Test
    public void aRedirectToAHostThatResolvesInternallyIsRefused() throws Exception {
        answers.put(BLOBS + "meta.txt", new Answer(204, "", "http://metadata.example/latest"));
        DiversionApiClient client = new DiversionApiClient(url, TOKEN, host -> host.equals("127.0.0.1")
                ? new InetAddress[]{InetAddress.getByName("203.0.113.10")}
                : new InetAddress[]{InetAddress.getByName("203.0.113.10"), InetAddress.getByName("169.254.169.254")});
        try {
            client.fileContent("dv.repo.1", "dv.commit.3", "meta.txt");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("169.254.169.254"));
        }
    }

    @Test
    public void fileContentAlsoFollowsA302() throws Exception {
        answers.put(BLOBS + "old.txt", new Answer(302, "", storageUrl + "/storage/old"));
        answers.put("/storage/old", new Answer(200, "old", null));
        assertArrayEquals(bytes("old"), client().fileContent("dv.repo.1", "dv.commit.3", "old.txt"));
        assertEquals("none", authorizationByPath.get("/storage/old"));
    }

    @Test
    public void fileContentRefusesARedirectThatIsNotHttp() throws Exception {
        answers.put(BLOBS + "evil.txt", new Answer(204, "", "file:///etc/passwd"));
        try {
            client().fileContent("dv.repo.1", "dv.commit.3", "evil.txt");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("not HTTP"));
        }
        assertEquals(1, requests.size());
    }

    @Test
    public void fileContentStopsAfterTooManyRedirects() throws Exception {
        answers.put(BLOBS + "loop.txt", new Answer(204, "", url + "/repos/dv.repo.1/blobs/dv.commit.3/loop.txt"));
        try {
            client().fileContent("dv.repo.1", "dv.commit.3", "loop.txt");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("too many redirects"));
        }
    }

    @Test
    public void fileContentReadsAnInlineAnswerAndReportsMissingOrPendingFiles() throws Exception {
        answers.put(BLOBS + "inline.txt", new Answer(200, "inline", null));
        answers.put(BLOBS + "pending.bin", new Answer(202, "{\"status\":\"fetching\"}", null));

        assertArrayEquals(bytes("inline"), client().fileContent("dv.repo.1", "dv.commit.3", "inline.txt"));
        try {
            client().fileContent("dv.repo.1", "dv.commit.3", "pending.bin");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("still preparing"));
        }
        try {
            client().fileContent("dv.repo.1", "dv.commit.3", "missing.txt");
            fail("expected VcsFileNotFoundException");
        } catch (VcsFileNotFoundException e) {
            assertTrue(e.getMessage().contains("missing.txt"));
        }
    }

    @Test
    public void readAtMostStopsAtTheLimit() throws Exception {
        assertArrayEquals(bytes("abc"), DiversionApiClient.readAtMost(new java.io.ByteArrayInputStream(bytes("abc")), 3));
        assertNull(DiversionApiClient.readAtMost(new java.io.ByteArrayInputStream(bytes("abcd")), 3));
    }

    @Test
    public void sameOriginComparesSchemeHostAndPort() throws Exception {
        DiversionApiClient client = new DiversionApiClient("https://api.example.com/v0", TOKEN);
        assertTrue(client.isSameOrigin(new java.net.URL("https://API.example.com:443/v0/repos/x")));
        assertFalse(client.isSameOrigin(new java.net.URL("http://api.example.com/v0/repos/x")));
        assertFalse(client.isSameOrigin(new java.net.URL("https://api.example.com:8443/v0")));
        assertFalse(client.isSameOrigin(new java.net.URL("https://storage.example.com/v0")));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void aReadTimeoutIsAnApiTimeoutException() throws Exception {
        java.net.ServerSocket silent = new java.net.ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        try {
            DiversionApiClient client = new DiversionApiClient("http://127.0.0.1:" + silent.getLocalPort() + "/v0", TOKEN);
            client.longReadTimeoutMillis = 300;
            client.compare("dv.repo.1", null, "dv.commit.1", change -> true);
            fail("expected ApiTimeoutException");
        } catch (ApiTimeoutException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("SocketTimeoutException"));
        } finally {
            silent.close();
        }
    }

    @Test
    public void aResolvedServerAddressWithTheCloudApiUrlIsRefused() throws Exception {
        jetbrains.buildServer.vcs.impl.VcsRootImpl root = DiversionCollectChangesPolicyTest.root();
        root.addProperty(com.diversion.teamcity.common.DiversionSettings.SERVER_ADDRESS, "dv.example.com");
        try {
            DiversionApiClient.forRoot(root);
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Diversion cloud"));
            assertFalse(e.getMessage().contains("dvk_servertoken"));
        }
        root.addProperty(com.diversion.teamcity.common.DiversionSettings.API_URL, "https://dv.example.com/api/v0");
        assertNotNull(DiversionApiClient.forRoot(root));
    }

    @Test
    public void createTagPostsTheNameAndCommit() throws Exception {
        answers.put("/v0/repos/dv.repo.1/tags", new Answer(201, "{\"id\":\"dv.tag.1\"}", null));
        client().createTag("dv.repo.1", "release_1", "dv.commit.3");
        assertEquals("POST /v0/repos/dv.repo.1/tags", requests.get(0));
    }

    @Test
    public void aTokenWithALineBreakIsRefusedWithoutShowingIt() {
        try {
            new DiversionApiClient(url, "dvk_abc\r\nX-Evil: 1");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertFalse(e.getMessage().contains("dvk_abc"));
        }
    }

    @Test
    public void anUnreachableServerIsAVcsException() throws Exception {
        String deadUrl = url;
        server.stop(0);
        try {
            new DiversionApiClient(deadUrl, TOKEN).branchHead("dv.repo.1", "main");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Could not read /repos/dv.repo.1/branches"));
            assertFalse(e.getMessage().contains(TOKEN));
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
    }
}
