package com.diversion.teamcity.agent;

import com.diversion.teamcity.common.DiversionSettings;
import com.diversion.teamcity.common.DvCheckout;
import com.diversion.teamcity.common.DvCli;
import jetbrains.buildServer.agent.AgentRunningBuild;
import jetbrains.buildServer.agent.BuildProgressLogger;
import jetbrains.buildServer.util.PasswordReplacer;
import jetbrains.buildServer.vcs.CheckoutRules;
import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.impl.VcsRootImpl;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DiversionAgentVcsSupportTest {

    private static final String TOKEN = "dvk_agenttoken";

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private final List<List<String>> commands = new ArrayList<>();
    private final List<String> logged = new ArrayList<>();
    private final Set<String> passwords = new HashSet<>();

    private final DvCheckout.Runner runner = (command, dir, env, secrets, output, what) -> {
        commands.add(command);
        output.line("dv output for " + command.get(1));
        return command.get(1).equals("authenticate") ? "Logged in as acc-1\n" : "";
    };

    @Test
    public void updateSourcesSignsInAndDownloadsTheCommit() throws Exception {
        File checkout = temp.newFolder("checkout");
        new DiversionAgentVcsSupport(runner).updateSources(root(), new CheckoutRules("+:Source"), "dv.commit.12",
                checkout, build(), false);

        assertEquals(2, commands.size());
        assertEquals(DvCli.authenticate("/opt/dv", TOKEN, "dv.example.com"), commands.get(0));
        assertEquals(DvCli.download("/opt/dv", checkout, "dv.repo.1", "dv.commit.12",
                Arrays.asList("Source", "Source/..."), false, false), commands.get(1));
        assertTrue(passwords.contains(TOKEN));
        assertFalse(logged.isEmpty());
        for (String line : logged) {
            assertFalse(line, line.contains(TOKEN));
        }
    }

    @Test
    public void cleanCheckoutEmptiesTheDirAndRepairs() throws Exception {
        File checkout = temp.newFolder("checkout");
        File old = new File(checkout, "sub/old.txt");
        assertTrue(old.getParentFile().mkdirs());
        Files.write(old.toPath(), new byte[]{1});

        new DiversionAgentVcsSupport(runner).updateSources(root(), CheckoutRules.DEFAULT, "dv.commit.12",
                checkout, build(), true);

        assertTrue(checkout.isDirectory());
        assertFalse(new File(checkout, "sub").exists());
        assertTrue(commands.get(1).contains("--repair"));
        assertEquals("...", commands.get(1).get(commands.get(1).size() - 1));
    }

    @Test
    public void anOldClonedWorkspaceIsReplacedAlsoWithoutACleanCheckout() throws Exception {
        // The first build after the upgrade is usually not a clean checkout.
        File checkout = temp.newFolder("checkout");
        File config = new File(checkout, ".diversion/dv.ws.1234");
        assertTrue(config.getParentFile().mkdirs());
        Files.write(config.toPath(), new byte[]{1});
        // A file that the commit does not have: dv download alone would leave it.
        Files.write(new File(checkout, "old.txt").toPath(), new byte[]{1});

        new DiversionAgentVcsSupport(runner).updateSources(root(), CheckoutRules.DEFAULT, "dv.commit.12",
                checkout, build(), false);

        assertEquals(Arrays.asList("/opt/dv", "unregister", "-f"), commands.get(0));
        assertEquals("authenticate", commands.get(1).get(1));
        assertTrue(commands.get(2).contains("--repair"));
        assertFalse(new File(checkout, "old.txt").exists());
        assertFalse(config.exists());
    }

    @Test
    public void theDeleteAfterUnregisterIsTriedAgainWhileTheDirIsInUse() throws Exception {
        File checkout = temp.newFolder("checkout");
        File config = new File(checkout, ".diversion/dv.ws.1234");
        assertTrue(config.getParentFile().mkdirs());
        Files.write(config.toPath(), new byte[]{1});
        int[] attempts = {0};
        DiversionAgentVcsSupport.DirEmptier busyTwice = dir -> {
            if (++attempts[0] <= 2) {
                throw new VcsException("file in use");
            }
            com.diversion.teamcity.common.DirCleaner.deleteContents(dir);
        };

        new DiversionAgentVcsSupport(runner, busyTwice).updateSources(root(), CheckoutRules.DEFAULT, "dv.commit.12",
                checkout, build(), false);

        assertEquals(3, attempts[0]);
        assertFalse(config.exists());
        assertTrue(commands.get(2).contains("--repair"));
    }

    @Test
    public void aFailedUnregisterStillCleansAndDownloads() throws Exception {
        File checkout = temp.newFolder("checkout");
        File config = new File(checkout, ".diversion/dv.ws.1234");
        assertTrue(config.getParentFile().mkdirs());
        Files.write(config.toPath(), new byte[]{1});
        DvCheckout.Runner failingUnregister = (command, dir, env, secrets, output, what) -> {
            if (command.get(1).equals("unregister")) {
                throw new VcsException("no agent");
            }
            return runner.run(command, dir, env, secrets, output, what);
        };

        new DiversionAgentVcsSupport(failingUnregister).updateSources(root(), CheckoutRules.DEFAULT, "dv.commit.12",
                checkout, build(), false);

        assertFalse(config.exists());
        assertTrue(commands.get(1).contains("--repair"));
    }

    @Test
    public void aDownloadDirIsNotAnOldWorkspace() throws Exception {
        // dv download keeps its temp files in .diversion too.
        File checkout = temp.newFolder("checkout");
        assertTrue(new File(checkout, ".diversion").mkdirs());
        Files.write(new File(checkout, ".diversion/tmp-123").toPath(), new byte[]{1});
        assertFalse(DiversionAgentVcsSupport.isOldWorkspace(checkout));

        new DiversionAgentVcsSupport(runner).updateSources(root(), CheckoutRules.DEFAULT, "dv.commit.12",
                checkout, build(), false);

        assertEquals(2, commands.size());
        assertFalse(commands.get(1).contains("--repair"));
    }

    @Test
    public void updateSourcesNeedsAToken() throws Exception {
        VcsRootImpl root = root();
        root.addProperty(DiversionSettings.API_TOKEN, " ");
        try {
            new DiversionAgentVcsSupport(runner).updateSources(root, CheckoutRules.DEFAULT, "dv.commit.1",
                    temp.newFolder(), build(), false);
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("API token"));
        }
        assertTrue(commands.isEmpty());
    }

    @Test
    public void canCheckoutRejectsRulesThatMoveFiles() {
        DiversionAgentVcsSupport support = new DiversionAgentVcsSupport(runner);
        assertNotNull(support.canCheckout(root(), new CheckoutRules("+:Source=>src"), build()).getCanNotCheckoutReason());
        assertNull(support.canCheckout(root(), new CheckoutRules("+:Source"), build()).getCanNotCheckoutReason());
        assertEquals(Arrays.asList("/opt/dv", "--help"), commands.get(0));
    }

    @Test
    public void canCheckoutReportsAMissingCli() {
        DvCheckout.Runner failing = (command, dir, env, secrets, output, what) -> {
            throw new VcsException("cannot run");
        };
        assertNotNull(new DiversionAgentVcsSupport(failing).canCheckout(root(), CheckoutRules.DEFAULT, build())
                .getCanNotCheckoutReason());
    }

    private static VcsRootImpl root() {
        VcsRootImpl root = new VcsRootImpl(1, DiversionSettings.VCS_NAME);
        root.addProperty(DiversionSettings.REPOSITORY_ID, "dv.repo.1");
        root.addProperty(DiversionSettings.BRANCH_NAME, "main");
        root.addProperty(DiversionSettings.API_TOKEN, TOKEN);
        root.addProperty(DiversionSettings.SERVER_ADDRESS, "dv.example.com");
        root.addProperty(DiversionSettings.DV_EXECUTABLE, "/opt/dv");
        return root;
    }

    private AgentRunningBuild build() {
        BuildProgressLogger logger = proxy(BuildProgressLogger.class, (method, args) -> {
            if (args != null && args.length == 1 && args[0] instanceof String) {
                logged.add((String) args[0]);
            }
            return null;
        });
        PasswordReplacer replacer = proxy(PasswordReplacer.class, (method, args) -> {
            if (method.equals("addPassword")) {
                return passwords.add((String) args[0]);
            }
            return null;
        });
        return proxy(AgentRunningBuild.class, (method, args) -> {
            switch (method) {
                case "getBuildLogger":
                    return logger;
                case "getPasswordReplacer":
                    return replacer;
                default:
                    throw new UnsupportedOperationException(method);
            }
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
