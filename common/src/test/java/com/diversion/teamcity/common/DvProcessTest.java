package com.diversion.teamcity.common;

import jetbrains.buildServer.vcs.VcsException;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DvProcessTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void readLinesSplitsOnlyOnNewline() throws Exception {
        List<String> lines = new ArrayList<>();
        byte[] output = "first\r\nsecond\rfake line\nlast é".getBytes(StandardCharsets.UTF_8);
        DvProcess.readLines(new ByteArrayInputStream(output), lines::add);
        assertEquals(Arrays.asList("first", "second\rfake line", "last é"), lines);
    }

    @Test
    public void runHidesSecretsAndReportsTheExitCode() throws Exception {
        Assume.assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"));
        List<String> logged = new ArrayList<>();
        String output = DvProcess.run(Arrays.asList("sh", "-c", "echo Logged in as acc-1; echo token dvk_abc"),
                new File("."), Collections.<String, String>emptyMap(), Collections.singletonList("dvk_abc"),
                logged::add, "sign in");
        assertEquals("Logged in as acc-1\ntoken *****\n", output);
        assertEquals(Arrays.asList("Logged in as acc-1", "token *****"), logged);

        try {
            DvProcess.run(Arrays.asList("sh", "-c", "echo bad dvk_abc; exit 3"), new File("."),
                    Collections.<String, String>emptyMap(), Collections.singletonList("dvk_abc"), line -> { }, "sign in");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("exit code 3"));
            assertTrue(e.getMessage().contains("bad *****"));
            assertFalse(e.getMessage().contains("dvk_abc"));
        }
    }

    @Test
    public void aCommandPastTheTimeLimitIsKilled() throws Exception {
        assumeShell();
        File pidFile = temp.newFile("pid");
        long start = System.currentTimeMillis();
        try {
            DvProcess.run(sleeper(pidFile), temp.getRoot(), Collections.<String, String>emptyMap(),
                    Collections.<String>emptyList(), line -> { }, "download dv.commit.1", 1_000);
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("within 1000 ms, so it was stopped"));
        }
        assertTrue(System.currentTimeMillis() - start < 20_000);
        assertDies(pidFile);
    }

    @Test
    public void anInterruptKillsTheCommand() throws Exception {
        assumeShell();
        File pidFile = temp.newFile("pid");
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicBoolean interruptKept = new AtomicBoolean();
        Thread build = new Thread(() -> {
            try {
                DvProcess.run(sleeper(pidFile), temp.getRoot(), Collections.<String, String>emptyMap(),
                        Collections.<String>emptyList(), line -> { }, "download dv.commit.1");
            } catch (Throwable t) {
                thrown.set(t);
                interruptKept.set(Thread.currentThread().isInterrupted());
            }
        });
        build.start();
        long deadline = System.currentTimeMillis() + 10_000;
        while (pidFile.length() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        build.interrupt();
        build.join(20_000);

        assertFalse(build.isAlive());
        assertTrue(String.valueOf(thrown.get()), thrown.get() instanceof VcsException);
        assertTrue(thrown.get().getMessage().contains("Stopped while waiting for dv"));
        assertTrue(interruptKept.get());
        assertDies(pidFile);
    }

    private static List<String> sleeper(File pidFile) {
        return Arrays.asList("sh", "-c", "echo $$ > '" + pidFile.getAbsolutePath() + "'; exec sleep 60");
    }

    private static void assumeShell() {
        Assume.assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"));
    }

    private static void assertDies(File pidFile) throws Exception {
        String pid = new String(Files.readAllBytes(pidFile.toPath()), StandardCharsets.UTF_8).trim();
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (new ProcessBuilder("kill", "-0", pid).start().waitFor() != 0) {
                return;
            }
            Thread.sleep(100);
        }
        fail("dv process " + pid + " still runs");
    }

    @Test
    public void runExplainsAMissingExecutable() {
        try {
            DvProcess.run(Collections.singletonList("/no/such/dv-executable"), new File("."),
                    Collections.<String, String>emptyMap(), Collections.<String>emptyList(), line -> { }, "sign in");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("Diversion executable"));
        }
    }
}
