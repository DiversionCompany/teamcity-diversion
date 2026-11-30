package com.diversion.teamcity.common;

import jetbrains.buildServer.vcs.VcsException;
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
        List<String> logged = new ArrayList<>();
        String output = DvProcess.run(shell("echo Logged in as acc-1; echo token dvk_abc"),
                new File("."), Collections.<String, String>emptyMap(), Collections.singletonList("dvk_abc"),
                logged::add, "sign in");
        assertEquals("Logged in as acc-1\ntoken *****\n", output);
        assertEquals(Arrays.asList("Logged in as acc-1", "token *****"), logged);

        try {
            DvProcess.run(shell("echo bad dvk_abc; exit 3"), new File("."),
                    Collections.<String, String>emptyMap(), Collections.singletonList("dvk_abc"), line -> { }, "sign in");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("exit code 3"));
            assertTrue(e.getMessage().contains("bad *****"));
            assertFalse(e.getMessage().contains("dvk_abc"));
        }
    }

    @Test
    public void aCommandPastTheTimeLimitIsKilledWithItsChildren() throws Exception {
        File pids = temp.newFolder("pids");
        long start = System.currentTimeMillis();
        try {
            DvProcess.run(parentAndChild(pids), temp.getRoot(), Collections.<String, String>emptyMap(),
                    Collections.<String>emptyList(), line -> { }, "download dv.commit.1", 10_000);
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("within 10000 ms, so it was stopped"));
        }
        assertTrue(System.currentTimeMillis() - start < 30_000);
        assertDies(new File(pids, "parent"));
        assertDies(new File(pids, "child"));
    }

    @Test
    public void anInterruptKillsTheCommandWithItsChildren() throws Exception {
        File pids = temp.newFolder("pids");
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicBoolean interruptKept = new AtomicBoolean();
        Thread build = new Thread(() -> {
            try {
                DvProcess.run(parentAndChild(pids), temp.getRoot(), Collections.<String, String>emptyMap(),
                        Collections.<String>emptyList(), line -> { }, "download dv.commit.1");
            } catch (Throwable t) {
                thrown.set(t);
                interruptKept.set(Thread.currentThread().isInterrupted());
            }
        });
        build.start();
        File child = new File(pids, "child");
        long deadline = System.currentTimeMillis() + 30_000;
        while (child.length() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        build.interrupt();
        build.join(20_000);

        assertFalse(build.isAlive());
        assertTrue(String.valueOf(thrown.get()), thrown.get() instanceof VcsException);
        assertTrue(thrown.get().getMessage().contains("Stopped while waiting for dv"));
        assertTrue(interruptKept.get());
        assertDies(new File(pids, "parent"));
        assertDies(child);
    }

    /** A shell command; ";" separates commands. */
    private static List<String> shell(String script) {
        if (TestOs.WINDOWS) {
            // No space before "&": cmd would keep it at the end of the echoed line.
            return Arrays.asList("cmd", "/c", script.replace("; ", "& "));
        }
        return Arrays.asList("sh", "-c", script);
    }

    /** Writes its process ID to "parent", starts a child that runs for 2 minutes and writes its ID to "child". */
    private static List<String> parentAndChild(File pids) {
        String parent = new File(pids, "parent").getAbsolutePath();
        String child = new File(pids, "child").getAbsolutePath();
        if (TestOs.WINDOWS) {
            return Arrays.asList("powershell", "-NoProfile", "-NonInteractive", "-Command",
                    "Set-Content -Path '" + parent + "' -Value $PID;"
                            + " $c = Start-Process -FilePath ping.exe -ArgumentList '-n','120','127.0.0.1' -NoNewWindow -PassThru;"
                            + " Set-Content -Path '" + child + "' -Value $c.Id;"
                            + " $c.WaitForExit()");
        }
        return Arrays.asList("sh", "-c", "echo $$ > '" + parent + "'; sleep 120 & echo $! > '" + child + "'; wait");
    }

    private static void assertDies(File pidFile) throws Exception {
        String pid = new String(Files.readAllBytes(pidFile.toPath()), StandardCharsets.UTF_8).trim();
        assertFalse("no process ID in " + pidFile, pid.isEmpty());
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (!isAlive(pid)) {
                return;
            }
            Thread.sleep(100);
        }
        fail("process " + pid + " from " + pidFile.getName() + " still runs");
    }

    private static boolean isAlive(String pid) throws Exception {
        if (TestOs.WINDOWS) {
            String tasks = TestOs.runCmd("tasklist", "/FI", "PID eq " + pid, "/NH", "/FO", "CSV");
            return tasks.contains("\"" + pid + "\"");
        }
        return new ProcessBuilder("kill", "-0", pid).start().waitFor() == 0;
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
