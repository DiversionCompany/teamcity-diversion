package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import jetbrains.buildServer.serverSide.InvalidProperty;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DiversionSettingsValidatorTest {

    @Test
    public void aCompleteCloudRootIsValid() {
        assertTrue(DiversionSettingsValidator.validate(valid()).isEmpty());
    }

    @Test
    public void anOldRootWithAWorkingDirectoryAndNoTokenNeedsAToken() {
        Map<String, String> properties = valid();
        properties.remove(DiversionSettings.API_TOKEN);
        properties.put("workingDirectory", "C:\\dv\\clone");
        assertEquals(listOf(DiversionSettings.API_TOKEN), invalid(properties));
    }

    @Test
    public void requiredFieldsAreChecked() {
        Map<String, String> properties = new HashMap<>();
        properties.put(DiversionSettings.REPOSITORY_ID, "repo-1");
        properties.put(DiversionSettings.BRANCH_NAME, " ");
        properties.put(DiversionSettings.API_TOKEN, "dvk_has space");
        assertEquals(listOf(DiversionSettings.REPOSITORY_ID, DiversionSettings.BRANCH_NAME, DiversionSettings.API_TOKEN),
                invalid(properties));
    }

    @Test
    public void aSelfHostedRootNeedsBothTheApiUrlAndTheServerAddress() {
        Map<String, String> onlyServer = valid();
        onlyServer.put(DiversionSettings.SERVER_ADDRESS, "dv.example.com");
        assertEquals(listOf(DiversionSettings.API_URL), invalid(onlyServer));

        Map<String, String> onlyApi = valid();
        onlyApi.put(DiversionSettings.API_URL, "https://dv.example.com/api/v0");
        assertEquals(listOf(DiversionSettings.SERVER_ADDRESS), invalid(onlyApi));

        Map<String, String> both = valid();
        both.put(DiversionSettings.API_URL, "https://dv.example.com/api/v0/");
        both.put(DiversionSettings.SERVER_ADDRESS, "dv.example.com");
        assertTrue(invalid(both).isEmpty());

        Map<String, String> cloudUrl = valid();
        cloudUrl.put(DiversionSettings.API_URL, DiversionSettings.DEFAULT_API_URL + "/");
        assertTrue(invalid(cloudUrl).isEmpty());
    }

    @Test
    public void theApiUrlMustBeHttp() {
        Map<String, String> properties = valid();
        properties.put(DiversionSettings.API_URL, "file:///etc/passwd");
        properties.put(DiversionSettings.SERVER_ADDRESS, "dv.example.com");
        assertEquals(listOf(DiversionSettings.API_URL), invalid(properties));
    }

    @Test
    public void theWebhookSecretMustBeAWhsecValue() {
        Map<String, String> properties = valid();
        properties.put(DiversionSettings.WEBHOOK_SECRET, "whsec_AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=");
        assertTrue(invalid(properties).isEmpty());
        properties.put(DiversionSettings.WEBHOOK_SECRET, "not a secret!");
        assertEquals(listOf(DiversionSettings.WEBHOOK_SECRET), invalid(properties));
    }

    private static Map<String, String> valid() {
        Map<String, String> properties = new HashMap<>();
        properties.put(DiversionSettings.REPOSITORY_ID, "dv.repo.1");
        properties.put(DiversionSettings.BRANCH_NAME, "main");
        properties.put(DiversionSettings.API_TOKEN, "dvk_abc123");
        return properties;
    }

    private static List<String> invalid(Map<String, String> properties) {
        List<String> names = new ArrayList<>();
        for (InvalidProperty property : DiversionSettingsValidator.validate(properties)) {
            names.add(property.getPropertyName());
        }
        return names;
    }

    private static List<String> listOf(String... names) {
        List<String> list = new ArrayList<>();
        for (String name : names) {
            list.add(name);
        }
        return list;
    }
}
