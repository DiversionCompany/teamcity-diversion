package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import jetbrains.buildServer.serverSide.InvalidProperty;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Checks the VCS root settings form. */
final class DiversionSettingsValidator {

    private DiversionSettingsValidator() {
    }

    @NotNull
    static List<InvalidProperty> validate(@NotNull Map<String, String> properties) {
        List<InvalidProperty> errors = new ArrayList<>();

        String repoId = DiversionSettings.get(properties, DiversionSettings.REPOSITORY_ID);
        if (repoId == null) {
            errors.add(new InvalidProperty(DiversionSettings.REPOSITORY_ID, "Repository ID is required"));
        } else if (!repoId.startsWith(DiversionSettings.REPOSITORY_ID_PREFIX)) {
            errors.add(new InvalidProperty(DiversionSettings.REPOSITORY_ID,
                    "Repository ID must start with '" + DiversionSettings.REPOSITORY_ID_PREFIX + "'"));
        }

        if (DiversionSettings.get(properties, DiversionSettings.BRANCH_NAME) == null) {
            errors.add(new InvalidProperty(DiversionSettings.BRANCH_NAME, "Branch name is required"));
        }

        String token = DiversionSettings.get(properties, DiversionSettings.API_TOKEN);
        if (token == null) {
            errors.add(new InvalidProperty(DiversionSettings.API_TOKEN,
                    "API token is required. Create one in Diversion (dvk_...)."));
        } else if (!isHeaderSafe(token)) {
            errors.add(new InvalidProperty(DiversionSettings.API_TOKEN,
                    "The API token holds a space or a character that is not allowed. Copy the token again."));
        }

        String apiUrl = DiversionSettings.get(properties, DiversionSettings.API_URL);
        String serverAddress = DiversionSettings.get(properties, DiversionSettings.SERVER_ADDRESS);
        if (apiUrl != null && !isHttpUrl(apiUrl)) {
            errors.add(new InvalidProperty(DiversionSettings.API_URL,
                    "The API URL must start with https:// or http://"));
        }
        // A self-hosted deployment needs both. With only one, the token goes to the wrong deployment.
        boolean cloudApi = DiversionSettings.DEFAULT_API_URL.equals(DiversionSettings.apiUrl(apiUrl));
        if (serverAddress != null && cloudApi) {
            errors.add(new InvalidProperty(DiversionSettings.API_URL, "The self-hosted server address is set,"
                    + " so set the API URL of that deployment too. Otherwise TeamCity sends the API token to Diversion cloud."));
        }
        if (serverAddress == null && !cloudApi) {
            errors.add(new InvalidProperty(DiversionSettings.SERVER_ADDRESS, "The API URL is not Diversion cloud,"
                    + " so set the server address too. Otherwise dv signs in to Diversion cloud."));
        }

        String secret = DiversionSettings.get(properties, DiversionSettings.WEBHOOK_SECRET);
        if (secret != null && !WebhookSignature.isWellFormedSecret(secret)) {
            errors.add(new InvalidProperty(DiversionSettings.WEBHOOK_SECRET,
                    "The webhook secret must be the whsec_... value that Diversion shows for the webhook"));
        }
        return errors;
    }

    private static boolean isHeaderSafe(@NotNull String token) {
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c <= ' ' || c > '~') {
                return false;
            }
        }
        return true;
    }

    private static boolean isHttpUrl(@Nullable String value) {
        if (value == null || !(value.startsWith("https://") || value.startsWith("http://"))) {
            return false;
        }
        try {
            return !new URL(value).getHost().isEmpty();
        } catch (MalformedURLException e) {
            return false;
        }
    }
}
