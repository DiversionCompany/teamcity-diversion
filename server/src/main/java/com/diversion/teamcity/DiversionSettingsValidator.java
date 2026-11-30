package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import jetbrains.buildServer.parameters.ReferencesResolverUtil;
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
        } else if (!isReference(repoId) && !repoId.startsWith(DiversionSettings.REPOSITORY_ID_PREFIX)) {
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
        } else if (!isReference(token) && !DiversionSettings.isHeaderSafe(token)) {
            errors.add(new InvalidProperty(DiversionSettings.API_TOKEN,
                    "The API token holds a space or a character that is not allowed. Copy the token again."));
        }

        String apiUrl = DiversionSettings.get(properties, DiversionSettings.API_URL);
        if (apiUrl != null && !isReference(apiUrl) && !isHttpUrl(apiUrl)) {
            errors.add(new InvalidProperty(DiversionSettings.API_URL,
                    "The API URL must start with https:// or http://"));
        }
        // The API URL may be set alone (a test deployment). A server address with the cloud API URL
        // would send a self-hosted customer's token to Diversion cloud, so it must come with its own.
        String serverAddress = DiversionSettings.get(properties, DiversionSettings.SERVER_ADDRESS);
        if (serverAddress != null && !isReference(serverAddress) && (apiUrl == null || !isReference(apiUrl))
                && DiversionSettings.apiUrl(apiUrl).equals(DiversionSettings.apiUrl(null))) {
            errors.add(new InvalidProperty(DiversionSettings.API_URL,
                    "Set the API URL of your Diversion deployment too, so the token goes to your deployment"
                            + " and not to Diversion cloud"));
        }
        String secret = DiversionSettings.get(properties, DiversionSettings.WEBHOOK_SECRET);
        if (secret != null && !isReference(secret) && !WebhookSignature.isWellFormedSecret(secret)) {
            errors.add(new InvalidProperty(DiversionSettings.WEBHOOK_SECRET,
                    "The webhook secret must be the whsec_... value that Diversion shows for the webhook"));
        }
        return errors;
    }

    /** A value with a %parameter% reference is resolved per build configuration, so its format is unknown here. */
    private static boolean isReference(@NotNull String value) {
        return ReferencesResolverUtil.containsReference(value);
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
