package com.diversion.teamcity.common;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/** Names and defaults of the VCS root settings. The server and the agent both read them. */
public final class DiversionSettings {

    public static final String VCS_NAME = "diversion";

    /** For example dv.repo.f7445f1c-4508-4bdb-984e-fd430be37258 */
    public static final String REPOSITORY_ID = "repositoryId";
    public static final String BRANCH_NAME = "branchName";
    /** A Diversion API token (dvk_...). The "secure:" prefix makes TeamCity store it as a password. */
    public static final String API_TOKEN = "secure:apiToken";
    /** Base URL of the Diversion API. Empty means Diversion cloud. */
    public static final String API_URL = "apiUrl";
    /** Address of a self-hosted Diversion deployment for the dv sign-in. Empty means Diversion cloud. */
    public static final String SERVER_ADDRESS = "serverAddress";
    /** Name or full path of dv, on the server and on the agents. The name is kept from older versions. */
    public static final String DV_EXECUTABLE = "dvExecutablePath";
    /** The secret (whsec_...) of the Diversion webhook that announces new commits. */
    public static final String WEBHOOK_SECRET = "secure:webhookSecret";

    public static final String DEFAULT_BRANCH_NAME = "main";
    public static final String DEFAULT_API_URL = "https://api.diversion.dev/v0";
    public static final String DEFAULT_DV_EXECUTABLE = "dv";

    public static final String REPOSITORY_ID_PREFIX = "dv.repo.";

    private DiversionSettings() {
    }

    /** Base URL of the Diversion API, without a slash at the end. */
    @NotNull
    public static String apiUrl(@Nullable String value) {
        String url = trimToNull(value);
        if (url == null) {
            return DEFAULT_API_URL;
        }
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    @NotNull
    public static String dvExecutable(@Nullable String value) {
        String executable = trimToNull(value);
        return executable == null ? DEFAULT_DV_EXECUTABLE : executable;
    }

    @Nullable
    public static String get(@NotNull Map<String, String> properties, @NotNull String name) {
        return trimToNull(properties.get(name));
    }

    @Nullable
    public static String trimToNull(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
