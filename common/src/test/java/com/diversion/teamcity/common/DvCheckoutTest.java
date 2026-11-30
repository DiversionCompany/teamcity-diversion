package com.diversion.teamcity.common;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DvCheckoutTest {

    private static final String TOKEN = "dvk_secret123";

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void noAccountInTheSignInOutputStopsBeforeTheDownload() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        DvCheckout.Runner runner = (command, dir, env, secrets, output, what) -> {
            commands.add(command);
            return "Some other output\n";
        };
        try {
            DvCheckout.signInAndDownload(runner, "dv", TOKEN, null, new File(temp.getRoot(), "checkout"), "dv.repo.1",
                    "dv.commit.9", Collections.singletonList("..."), false, false, line -> { });
            fail("expected VcsException");
        } catch (jetbrains.buildServer.vcs.VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("did not say which account"));
        }
        assertEquals(1, commands.size());
    }

    @Test
    public void signsInThenDownloadsAsTheSignedInAccount() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        List<Map<String, String>> envs = new ArrayList<>();
        List<String> logged = new ArrayList<>();
        DvCheckout.Runner runner = (command, dir, env, secrets, output, what) -> {
            commands.add(command);
            envs.add(new HashMap<>(env));
            assertEquals(Collections.singletonList(TOKEN), secrets);
            return command.get(1).equals("authenticate") ? "Logged in as acc-42\n" : "";
        };
        File dir = new File(temp.getRoot(), "checkout");

        DvCheckout.signInAndDownload(runner, "dv", TOKEN, "dv.example.com", dir, "dv.repo.1", "dv.commit.9",
                Collections.singletonList("..."), true, false, logged::add);

        assertTrue(dir.isDirectory());
        assertEquals(DvCli.authenticate("dv", TOKEN, "dv.example.com"), commands.get(0));
        assertEquals(DvCli.download("dv", dir, "dv.repo.1", "dv.commit.9", Collections.singletonList("..."), true, false),
                commands.get(1));
        assertTrue(envs.get(0).isEmpty());
        assertEquals("acc-42", envs.get(1).get("DIVERSION_ACCOUNT_ID"));
        for (String line : logged) {
            assertFalse(line, line.contains(TOKEN));
        }
        assertEquals("Running: dv authenticate --server dv.example.com -- *****", logged.get(0));
    }
}
