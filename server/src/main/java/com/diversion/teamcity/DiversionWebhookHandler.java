package com.diversion.teamcity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.intellij.openapi.diagnostic.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Handles a Diversion webhook request, like the Jenkins plugin's DiversionWebhookAction. A
 * {@code v1.repo.commit.created} event makes TeamCity check for changes now in the build
 * configurations whose VCS root has the event's repo and branch and a webhook secret that signs
 * the request. Polling stays the fallback.
 */
final class DiversionWebhookHandler {

    static final String COMMIT_CREATED = "v1.repo.commit.created";
    static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final int REMEMBERED_DELIVERIES = 1000;

    private static final Logger LOG = Logger.getInstance(DiversionWebhookHandler.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();

    /** A build configuration that uses a Diversion VCS root with a webhook secret. */
    interface Listener {
        @NotNull
        String secret();

        @Nullable
        String repoId();

        @Nullable
        String branchName();

        /** Names the build configuration in the answer and the log. */
        @NotNull
        String name();

        void checkForChanges();
    }

    static final class Answer {
        final int status;
        @NotNull
        final String body;

        Answer(int status, @NotNull String body) {
            this.status = status;
            this.body = body;
        }
    }

    /** Diversion sends a delivery again when it gets no answer; a second copy needs no second check. */
    private final Map<String, Boolean> seenDeliveries =
            Collections.synchronizedMap(new LinkedHashMap<String, Boolean>() {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > REMEMBERED_DELIVERIES;
                }
            });

    /**
     * @param header    a request header by name, or null
     * @param listeners read only after the headers pass, so a request without them costs nothing
     */
    @NotNull
    Answer handle(@NotNull Function<String, String> header, @NotNull InputStream bodyStream,
                  @NotNull Supplier<Collection<Listener>> listeners, long nowSeconds) throws IOException {
        String deliveryId = svixHeader(header, "id");
        String timestamp = svixHeader(header, "timestamp");
        String signature = svixHeader(header, "signature");
        if (deliveryId == null || signature == null || !WebhookSignature.isFresh(timestamp, nowSeconds)) {
            LOG.warn("Rejected a Diversion webhook: a header is missing, or its time is more than "
                    + WebhookSignature.TOLERANCE_SECONDS + " seconds from this server's clock");
            return error(401, "The signature does not match");
        }
        byte[] body = DiversionApiClient.readAtMost(bodyStream, MAX_BODY_BYTES);
        if (body == null) {
            return error(413, "The request body is too large");
        }

        // The signature is checked before the body is parsed, so only Diversion can make TeamCity parse it.
        List<Listener> verified = new ArrayList<>();
        Map<String, Boolean> validBySecret = new HashMap<>();
        for (Listener listener : listeners.get()) {
            Boolean valid = validBySecret.get(listener.secret());
            if (valid == null) {
                valid = WebhookSignature.isValid(listener.secret(), deliveryId, timestamp, body, signature, nowSeconds);
                validBySecret.put(listener.secret(), valid);
            }
            if (valid) {
                verified.add(listener);
            }
        }
        if (verified.isEmpty()) {
            LOG.warn("Rejected a Diversion webhook: no VCS root has a webhook secret that matches");
            return error(401, "The signature does not match");
        }

        JsonNode payload;
        try {
            payload = JSON.readTree(body);
        } catch (IOException e) {
            return error(400, "The request body is not a JSON object");
        }
        String eventType = text(payload, "type");
        JsonNode data = payload == null ? null : payload.get("data");
        String repoId = text(data, "repository_id");
        if (eventType == null || repoId == null) {
            return error(400, "The event has no type or no repository_id");
        }
        if (seenDeliveries.putIfAbsent(deliveryId, Boolean.TRUE) != null) {
            return new Answer(200, JSON.createObjectNode().put("duplicate", true).toString());
        }
        Set<String> checked = new LinkedHashSet<>();
        if (COMMIT_CREATED.equals(eventType)) {
            String branchName = text(data, "branch_name");
            for (Listener listener : verified) {
                // An event without a branch name checks every root of the repo: one check too many beats a missed build.
                if (repoId.equals(listener.repoId())
                        && (branchName == null || branchName.equals(listener.branchName()))
                        && checked.add(listener.name())) {
                    listener.checkForChanges();
                }
            }
        }
        LOG.info("Diversion event " + eventType + " for " + repoId + " checks for changes in " + checked);
        ObjectNode answer = JSON.createObjectNode();
        ArrayNode list = answer.putArray("checked");
        for (String name : checked) {
            list.add(name);
        }
        return new Answer(200, answer.toString());
    }

    /** Diversion sends each header under two names, "webhook-..." and "svix-...". */
    @Nullable
    private static String svixHeader(@NotNull Function<String, String> header, @NotNull String name) {
        String value = header.apply("webhook-" + name);
        return value != null ? value : header.apply("svix-" + name);
    }

    @Nullable
    private static String text(@Nullable JsonNode node, @NotNull String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    @NotNull
    private static Answer error(int status, @NotNull String message) {
        return new Answer(status, JSON.createObjectNode().put("error", message).toString());
    }
}
