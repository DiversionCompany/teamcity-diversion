package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.VcsFileNotFoundException;
import jetbrains.buildServer.vcs.VcsRoot;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

/** Calls the Diversion API with the VCS root's API token, like the Jenkins plugin's DiversionApiClient. */
final class DiversionApiClient implements DiversionApi {

    private static final int CONNECT_TIMEOUT_MILLIS = 10_000;
    private static final int READ_TIMEOUT_MILLIS = 30_000;
    // The server builds a large compare in full before it sends the first byte.
    private static final int LONG_READ_TIMEOUT_MILLIS = 300_000;
    /** A larger answer is not read: the TeamCity server would hold all of it in memory. */
    static final int MAX_ANSWER_BYTES = 20 * 1024 * 1024;
    /** TeamCity shows file contents in its diff view; a larger file is not read into memory. */
    static final int MAX_FILE_CONTENT_BYTES = 20 * 1024 * 1024;
    private static final int MAX_ERROR_BYTES = 4096;
    private static final int MAX_ERROR_DETAIL_CHARS = 300;
    private static final int MAX_REDIRECTS = 3;
    private static final int MAX_LISTED_BRANCHES = 20;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonFactory JSON_FACTORY = JSON.getFactory();

    private final String apiUrl;
    private final String token;
    private final HostResolver resolver;
    /** For the compare and file contents; tests make it short. */
    int longReadTimeoutMillis = LONG_READ_TIMEOUT_MILLIS;

    /** Finds the addresses of a host name; tests replace it. */
    interface HostResolver {
        @NotNull
        InetAddress[] resolve(@NotNull String host) throws UnknownHostException;
    }

    /** @param apiUrl the API URL as the VCS root holds it; empty means Diversion cloud */
    DiversionApiClient(@Nullable String apiUrl, @NotNull String token) throws VcsException {
        this(apiUrl, token, InetAddress::getAllByName);
    }

    DiversionApiClient(@Nullable String apiUrl, @NotNull String token, @NotNull HostResolver resolver)
            throws VcsException {
        if (!DiversionSettings.isHeaderSafe(token)) {
            throw new VcsException("The Diversion API token holds a character that an HTTP header cannot hold."
                    + " Copy the token again into the VCS root settings.");
        }
        this.apiUrl = DiversionSettings.apiUrl(apiUrl);
        this.token = token;
        this.resolver = resolver;
    }

    @NotNull
    static DiversionApiClient forRoot(@NotNull VcsRoot root) throws VcsException {
        String apiUrl = root.getProperty(DiversionSettings.API_URL);
        // The settings form skips this check for %parameter% values, so it runs again on the resolved ones.
        if (DiversionSettings.trimToNull(root.getProperty(DiversionSettings.SERVER_ADDRESS)) != null
                && DiversionSettings.apiUrl(apiUrl).equals(DiversionSettings.DEFAULT_API_URL)) {
            throw new VcsException("The VCS root has a self-hosted server address but the Diversion cloud API URL,"
                    + " so TeamCity would send the token to Diversion cloud. Set the API URL of your deployment.");
        }
        return new DiversionApiClient(apiUrl, DiversionSettings.token(root));
    }

    @NotNull
    @Override
    public String branchHead(@NotNull String repoId, @NotNull String branchName) throws VcsException {
        JsonNode answer = getJson("/repos/" + encode(repoId) + "/branches");
        List<String> names = new ArrayList<>();
        for (JsonNode branch : answer.path("items")) {
            String name = branch.path("branch_name").asText(null);
            // Exact match: a near miss would silently poll the wrong branch.
            if (branchName.equals(name)) {
                String commitId = branch.path("commit_id").asText(null);
                if (commitId == null || commitId.isEmpty()) {
                    throw new VcsException("The Diversion API sent branch '" + branchName + "' without a commit.");
                }
                return commitId;
            }
            if (name != null && names.size() < MAX_LISTED_BRANCHES) {
                names.add(name);
            }
        }
        throw new VcsException("The repository " + repoId + " has no branch named '" + branchName + "'."
                + " Some of its branches: " + names);
    }

    @NotNull
    @Override
    public List<ApiCommit> commits(@NotNull String repoId, @NotNull String startCommitId, int skip, int limit)
            throws VcsException {
        // ref_ids starts the walk at the commit itself, so the list is that commit's history even
        // when the branch moved since.
        String path = "/repos/" + encode(repoId) + "/commits?ref_ids=" + encode(startCommitId)
                + "&skip=" + skip + "&limit=" + limit;
        JsonNode answer = getJson(path);
        List<ApiCommit> commits = new ArrayList<>();
        for (JsonNode item : answer.path("items")) {
            commits.add(commit(item));
        }
        return commits;
    }

    @NotNull
    static ApiCommit commit(@NotNull JsonNode item) throws VcsException {
        String id = item.path("commit_id").asText("");
        List<String> parents = new ArrayList<>();
        for (JsonNode parent : item.path("parents")) {
            parents.add(parent.asText());
        }
        JsonNode author = item.path("author");
        String name = author.path("full_name").asText("");
        if (name.isEmpty()) {
            name = author.path("name").asText("");
        }
        if (name.isEmpty()) {
            name = author.path("id").asText("");
        }
        String email = author.path("email").asText("");
        return new ApiCommit(id, DiversionPaths.commitNumber(id), Collections.unmodifiableList(parents),
                new Date(item.path("created_ts").asLong(0) * 1000L), item.path("commit_message").asText(""),
                email.isEmpty() ? name : name + " <" + email + ">");
    }

    @Override
    public boolean compare(@NotNull String repoId, @Nullable String baseId, @NotNull String otherId,
                           @NotNull ChangeSink sink) throws VcsException {
        String path = "/repos/" + encode(repoId) + "/compare?other_id=" + encode(otherId) + "&recurse=all_changes"
                + (baseId == null ? "" : "&base_id=" + encode(baseId));
        HttpURLConnection connection = open(apiUrl(path), true, "GET", longReadTimeoutMillis);
        try {
            connection.connect();
        } catch (IOException e) {
            // Only a slow answer may be skipped by polling; an unreachable API must fail the check.
            connection.disconnect();
            throw new VcsException(unreachable(path, e).getMessage(), e);
        }
        try {
            checkStatus(connection, path);
            // Read item by item: a large compare must not be held in memory as a whole.
            try (InputStream in = connection.getInputStream(); JsonParser parser = JSON_FACTORY.createParser(in)) {
                return readCompare(parser, sink);
            }
        } catch (IOException e) {
            throw unreachable(path, e);
        } finally {
            connection.disconnect();
        }
    }

    static boolean readCompare(@NotNull JsonParser parser, @NotNull ChangeSink sink) throws IOException, VcsException {
        boolean restricted = false;
        if (parser.nextToken() != JsonToken.START_OBJECT) {
            throw new VcsException("The Diversion API sent a compare that is not a JSON object.");
        }
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            String field = parser.getCurrentName();
            JsonToken value = parser.nextToken();
            if ("items".equals(field) && value == JsonToken.START_ARRAY) {
                while (parser.nextToken() == JsonToken.START_OBJECT) {
                    ApiChange change = change(parser.readValueAsTree());
                    if (change != null && !sink.accept(change)) {
                        return restricted;
                    }
                }
            } else if ("has_restricted_files".equals(field)) {
                restricted = value == JsonToken.VALUE_TRUE;
            } else {
                parser.skipChildren();
            }
        }
        return restricted;
    }

    @Nullable
    static ApiChange change(@NotNull JsonNode item) {
        if (!item.path("status").canConvertToInt()) {
            return null;
        }
        return new ApiChange(item.path("status").asInt(), entry(item.get("base_item")), entry(item.get("other_item")));
    }

    @Nullable
    private static ApiChange.Entry entry(@Nullable JsonNode node) {
        if (node == null || !node.isObject() || !node.path("path").isTextual()) {
            return null;
        }
        JsonNode prevPath = node.get("prev_path");
        return new ApiChange.Entry(node.get("path").asText(),
                prevPath != null && prevPath.isTextual() ? prevPath.asText() : null,
                node.path("mode").asInt(ApiChange.MODE_UNKNOWN));
    }

    @NotNull
    @Override
    public byte[] fileContent(@NotNull String repoId, @NotNull String commitId, @NotNull String filePath)
            throws VcsException {
        StringBuilder path = new StringBuilder("/repos/").append(encode(repoId)).append("/blobs/").append(encode(commitId));
        for (String segment : filePath.split("/", -1)) {
            path.append('/').append(encode(segment));
        }
        HttpURLConnection connection = open(apiUrl(path.toString()), true, "GET", longReadTimeoutMillis);
        try {
            for (int redirects = 0; ; redirects++) {
                int status = connection.getResponseCode();
                if (status == HttpURLConnection.HTTP_NOT_FOUND) {
                    throw new VcsFileNotFoundException("File " + filePath + " not found in " + commitId);
                }
                if (status == HttpURLConnection.HTTP_ACCEPTED) {
                    throw new VcsException("Diversion is still preparing " + filePath + ". Try again in a minute.");
                }
                // The API answers 204 with a Location header when the content is somewhere else.
                String location = connection.getHeaderField("Location");
                if ((status / 100 == 2 || status / 100 == 3) && location != null) {
                    if (redirects == MAX_REDIRECTS) {
                        throw new VcsException("The Diversion API sent " + filePath + " through too many redirects.");
                    }
                    URL target = new URL(connection.getURL(), location);
                    if (!"https".equals(target.getProtocol()) && !"http".equals(target.getProtocol())) {
                        throw new VcsException("The Diversion API sent " + filePath + " to a link that is not HTTP.");
                    }
                    connection.disconnect();
                    // A grouped blob comes back to the API itself; storage must not get the token.
                    boolean sameOrigin = isSameOrigin(target);
                    if (!sameOrigin) {
                        refuseInternalAddress(target, filePath);
                    }
                    connection = open(target, sameOrigin, "GET", longReadTimeoutMillis);
                    continue;
                }
                checkStatus(connection, path.toString());
                try (InputStream in = connection.getInputStream()) {
                    byte[] content = readAtMost(in, MAX_FILE_CONTENT_BYTES);
                    if (content == null) {
                        throw new VcsException("The file " + filePath + " is larger than "
                                + MAX_FILE_CONTENT_BYTES / (1024 * 1024) + " MB, so TeamCity does not show it.");
                    }
                    return content;
                }
            }
        } catch (IOException e) {
            throw unreachable(path.toString(), e);
        } finally {
            connection.disconnect();
        }
    }

    /**
     * A redirect to another host must not reach the TeamCity server's own network: the server
     * would fetch an internal URL for whoever controls the answer. An on-prem deployment, whose API
     * host is itself internal, may keep its storage internal too. A host that does not resolve here
     * is left to the proxy, which resolves it outside.
     */
    private void refuseInternalAddress(@NotNull URL target, @NotNull String filePath) throws VcsException {
        if (isApiHostInternal()) {
            return;
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(target.getHost());
        } catch (UnknownHostException e) {
            return;
        }
        for (InetAddress address : addresses) {
            if (isInternal(address)) {
                throw new VcsException("The Diversion API sent " + filePath + " to " + target.getHost()
                        + ", which is an internal address (" + address.getHostAddress() + "). TeamCity does not follow it.");
            }
        }
    }

    private boolean isApiHostInternal() {
        try {
            for (InetAddress address : resolver.resolve(new URL(apiUrl).getHost())) {
                if (isInternal(address)) {
                    return true;
                }
            }
        } catch (IOException e) {
            // Not resolvable here (a proxy resolves it): treat it as a public host.
        }
        return false;
    }

    static boolean isInternal(@NotNull InetAddress address) {
        byte[] bytes = address.getAddress();
        // fc00::/7, the IPv6 unique local addresses; Java has no check for them.
        boolean uniqueLocal = address instanceof Inet6Address && (bytes[0] & 0xfe) == 0xfc;
        return address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isAnyLocalAddress() || address.isMulticastAddress() || uniqueLocal;
    }

    /** Same scheme, host and port as the API URL. */
    boolean isSameOrigin(@NotNull URL target) throws IOException {
        URL api = new URL(apiUrl);
        return api.getProtocol().equalsIgnoreCase(target.getProtocol())
                && api.getHost().equalsIgnoreCase(target.getHost())
                && port(api) == port(target);
    }

    private static int port(@NotNull URL url) {
        return url.getPort() == -1 ? url.getDefaultPort() : url.getPort();
    }

    @Override
    public void createTag(@NotNull String repoId, @NotNull String name, @NotNull String commitId) throws VcsException {
        String path = "/repos/" + encode(repoId) + "/tags";
        ObjectNode body = JSON.createObjectNode().put("name", name).put("commit_id", commitId);
        HttpURLConnection connection = open(apiUrl(path), true, "POST", READ_TIMEOUT_MILLIS);
        try {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = connection.getOutputStream()) {
                out.write(JSON.writeValueAsBytes(body));
            }
            checkStatus(connection, path);
        } catch (IOException e) {
            throw unreachable(path, e);
        } finally {
            connection.disconnect();
        }
    }

    @NotNull
    private JsonNode getJson(@NotNull String path) throws VcsException {
        HttpURLConnection connection = open(apiUrl(path), true, "GET", READ_TIMEOUT_MILLIS);
        try {
            checkStatus(connection, path);
            byte[] body;
            try (InputStream in = connection.getInputStream()) {
                body = readAtMost(in, MAX_ANSWER_BYTES);
            }
            if (body == null) {
                throw new VcsException("The Diversion API answer for " + pathOnly(path) + " is larger than "
                        + MAX_ANSWER_BYTES / (1024 * 1024) + " MB.");
            }
            try {
                return JSON.readTree(body);
            } catch (IOException e) {
                throw new VcsException("The Diversion API answer for " + pathOnly(path) + " is not valid JSON.");
            }
        } catch (IOException e) {
            throw unreachable(path, e);
        } finally {
            connection.disconnect();
        }
    }

    @NotNull
    private URL apiUrl(@NotNull String path) throws VcsException {
        try {
            return new URL(apiUrl + path);
        } catch (IOException e) {
            throw unreachable(path, e);
        }
    }

    @NotNull
    private HttpURLConnection open(@NotNull URL url, boolean withToken, @NotNull String method, int readTimeoutMillis)
            throws VcsException {
        try {
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
            connection.setReadTimeout(readTimeoutMillis);
            // Redirects are followed by hand, so the token goes only to the API's own host.
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod(method);
            if (withToken) {
                connection.setRequestProperty("Authorization", "Bearer " + token);
            }
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "diversion-teamcity-plugin");
            return connection;
        } catch (IOException e) {
            throw unreachable(url.getPath(), e);
        }
    }

    /** Throws for any answer but 2xx. A 429 or 5xx fails the check, and TeamCity tries again later. */
    private void checkStatus(@NotNull HttpURLConnection connection, @NotNull String path)
            throws IOException, VcsException {
        int status = connection.getResponseCode();
        if (status / 100 == 2) {
            return;
        }
        String detail = errorDetail(connection);
        StringBuilder message = new StringBuilder("The Diversion API at ").append(connection.getURL().getHost())
                .append(" answered ").append(status).append(" for ").append(pathOnly(path)).append('.');
        if (status == 401 || status == 403) {
            message.append(" Check the API token of the VCS root, and that its user can read the repository.");
        } else if (status == 404) {
            message.append(" Check the repository ID of the VCS root, and that the token's user can read it.");
        } else if (status == 429) {
            message.append(" Diversion has too many requests now. TeamCity tries again later.");
        } else if (status / 100 == 5) {
            message.append(" Diversion had an error. TeamCity tries again later.");
        }
        if (detail != null) {
            message.append(" Details: ").append(detail);
        }
        throw new VcsException(message.toString());
    }

    /** The server's short error text, or null. It goes into an error message, so it is cut and cleaned. */
    @Nullable
    private static String errorDetail(@NotNull HttpURLConnection connection) {
        try (InputStream in = connection.getErrorStream()) {
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while (bytes.size() < MAX_ERROR_BYTES && (count = in.read(buffer)) >= 0) {
                bytes.write(buffer, 0, count);
            }
            JsonNode error = JSON.readTree(bytes.toByteArray());
            String detail = error.path("detail").asText("");
            if (detail.isEmpty()) {
                detail = error.path("title").asText("");
            }
            detail = detail.replaceAll("[\\p{Cntrl}]", " ").trim();
            if (detail.isEmpty()) {
                return null;
            }
            return detail.length() > MAX_ERROR_DETAIL_CHARS ? detail.substring(0, MAX_ERROR_DETAIL_CHARS) + "..." : detail;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    @NotNull
    private VcsException unreachable(@NotNull String path, @NotNull IOException e) {
        String message = "Could not read " + pathOnly(path) + " from the Diversion API at " + apiUrl + ": "
                + e.getClass().getSimpleName() + " " + e.getMessage();
        return e instanceof SocketTimeoutException ? new ApiTimeoutException(message, e) : new VcsException(message, e);
    }

    /** @return the bytes, or null when the stream holds more than maxBytes */
    @Nullable
    static byte[] readAtMost(@NotNull InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) >= 0) {
            if ((long) bytes.size() + count > maxBytes) {
                return null;
            }
            bytes.write(buffer, 0, count);
        }
        return bytes.toByteArray();
    }

    @NotNull
    private static String pathOnly(@NotNull String path) {
        int query = path.indexOf('?');
        return query < 0 ? path : path.substring(0, query);
    }

    @NotNull
    static String encode(@NotNull String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
