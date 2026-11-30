package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import jetbrains.buildServer.serverSide.SBuildType;
import jetbrains.buildServer.vcs.OperationRequestor;
import jetbrains.buildServer.vcs.SVcsRoot;
import jetbrains.buildServer.vcs.VcsManager;
import jetbrains.buildServer.vcs.VcsRootInstance;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DiversionWebhookControllerTest {

    private static final String SECRET = WebhookSignatureTest.SECRET;
    private static final String TIMESTAMP = "1700000000";
    private static final long NOW = 1700000010L;

    /** Like TeamCity: a request without a user sees no build configurations. */
    private final ThreadLocal<Boolean> system = ThreadLocal.withInitial(() -> false);
    private final List<String> checks = new ArrayList<>();

    @Test
    public void aSignedCommitEventChecksTheBuildConfigurationAsTheSystem() throws Exception {
        DiversionWebhookController controller = new DiversionWebhookController(vcsManager(), this::asSystem);

        DiversionWebhookHandler.Answer answer = send(controller);

        assertEquals(200, answer.status);
        assertEquals(Collections.singletonList("Main_Build by COMMIT_HOOK as system=true"), checks);
        assertTrue(!system.get());
    }

    @Test
    public void withoutTheSystemNoRootIsFound() throws Exception {
        // What the live test saw before the fix.
        DiversionWebhookController controller = new DiversionWebhookController(vcsManager(), DiversionWebhookControllerTest::asRequestUser);
        assertEquals(401, send(controller).status);
        assertTrue(checks.isEmpty());
    }

    private DiversionWebhookHandler.Answer send(DiversionWebhookController controller) throws Exception {
        String body = "{\"type\":\"v1.repo.commit.created\",\"data\":{\"repository_id\":\"dv.repo.1\",\"branch_name\":\"main\"}}";
        byte[] signature = WebhookSignature.sign(SECRET, "d1", TIMESTAMP, body.getBytes(StandardCharsets.UTF_8));
        Map<String, String> headers = new HashMap<>();
        headers.put("webhook-id", "d1");
        headers.put("webhook-timestamp", TIMESTAMP);
        headers.put("webhook-signature", "v1," + Base64.getEncoder().encodeToString(signature));
        return controller.answer(headers::get, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)), NOW);
    }

    private static <T> T asRequestUser(java.util.concurrent.Callable<T> work) throws Exception {
        return work.call();
    }

    private <T> T asSystem(java.util.concurrent.Callable<T> work) throws Exception {
        system.set(true);
        try {
            return work.call();
        } finally {
            system.set(false);
        }
    }

    private VcsManager vcsManager() {
        Map<String, String> properties = new HashMap<>();
        properties.put(DiversionSettings.REPOSITORY_ID, "dv.repo.1");
        properties.put(DiversionSettings.BRANCH_NAME, "main");
        properties.put(DiversionSettings.WEBHOOK_SECRET, SECRET);
        VcsRootInstance instance = proxy(VcsRootInstance.class, (method, args) ->
                method.equals("getProperty") ? properties.get((String) args[0]) : null);
        SBuildType buildType = proxy(SBuildType.class, (method, args) -> {
            switch (method) {
                case "getVcsRootInstanceForParent":
                    return instance;
                case "getExternalId":
                    return "Main_Build";
                case "forceCheckingForChanges":
                    checks.add("Main_Build by " + ((OperationRequestor) args[0]).name() + " as system=" + system.get());
                    return null;
                default:
                    throw new UnsupportedOperationException(method);
            }
        });
        SVcsRoot root = proxy(SVcsRoot.class, (method, args) -> {
            if (method.equals("getUsagesInConfigurations")) {
                return system.get() ? Collections.singletonList(buildType) : Collections.emptyList();
            }
            throw new UnsupportedOperationException(method);
        });
        return proxy(VcsManager.class, (method, args) -> {
            if (method.equals("findRootsByVcsName")) {
                return Collections.singletonList(root);
            }
            throw new UnsupportedOperationException(method);
        });
    }

    private interface Handler {
        Object handle(String method, Object[] args);
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Handler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (self, method, args) -> handler.handle(method.getName(), args));
    }
}
