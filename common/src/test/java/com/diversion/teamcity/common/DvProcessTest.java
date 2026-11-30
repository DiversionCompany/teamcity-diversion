package com.diversion.teamcity.common;

import jetbrains.buildServer.vcs.VcsException;
import org.junit.Assume;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DvProcessTest {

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
