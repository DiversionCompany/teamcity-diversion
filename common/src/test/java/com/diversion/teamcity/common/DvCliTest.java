package com.diversion.teamcity.common;

import jetbrains.buildServer.vcs.CheckoutRules;
import org.junit.Test;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DvCliTest {

    private static final String TOKEN = "dvk_secret123";

    @Test
    public void authenticateAddsTheServerOnlyWhenSet() {
        assertEquals(Arrays.asList("dv", "authenticate", "--", TOKEN), DvCli.authenticate("dv", TOKEN, null));
        assertEquals(Arrays.asList("/opt/dv", "authenticate", "--server", "dv.example.com", "--", TOKEN),
                DvCli.authenticate("/opt/dv", TOKEN, "dv.example.com"));
        // A token that looks like a flag stays the last, positional argument.
        assertEquals(Arrays.asList("dv", "authenticate", "--", "--server"), DvCli.authenticate("dv", "--server", null));
    }

    @Test
    public void downloadPutsThePatternsAfterTheFlags() {
        File dir = new File("/work/checkout");
        assertEquals(Arrays.asList("dv", "download", "--dir", dir.getAbsolutePath(), "--repo", "dv.repo.1",
                        "--ref", "dv.commit.7", "--", "..."),
                DvCli.download("dv", dir, "dv.repo.1", "dv.commit.7", Collections.singletonList("..."), false, false));
        assertEquals(Arrays.asList("dv", "download", "--dir", dir.getAbsolutePath(), "--repo", "dv.repo.1",
                        "--ref", "dv.commit.7", "--repair", "--full-files", "--", "src", "src/..."),
                DvCli.download("dv", dir, "dv.repo.1", "dv.commit.7", Arrays.asList("src", "src/..."), true, true));
    }

    @Test
    public void accountIdComesFromTheSignInLine() {
        assertEquals("acc-123", DvCli.accountId("Some notice\nLogged in as acc-123\n"));
        assertNull(DvCli.accountId("User is logged out"));
    }

    @Test
    public void forLogHidesTheToken() {
        String line = DvCli.forLog(DvCli.authenticate("dv", TOKEN, null), Collections.singletonList(TOKEN));
        assertEquals("dv authenticate -- *****", line);
        assertFalse(line.contains(TOKEN));
    }

    @Test
    public void defaultRulesDownloadTheWholeRepo() throws Exception {
        assertEquals(Collections.singletonList("..."), DvCli.downloadPatterns(CheckoutRules.DEFAULT));
        assertEquals(Collections.singletonList("..."), DvCli.downloadPatterns(new CheckoutRules("+:.")));
    }

    @Test
    public void includeRulesBecomeAPathAndItsSubtree() throws Exception {
        List<String> patterns = DvCli.downloadPatterns(new CheckoutRules("+:Source\n+:Content/Maps"));
        assertTrue(patterns.containsAll(Arrays.asList("Source", "Source/...", "Content/Maps", "Content/Maps/...")));
        assertEquals(4, patterns.size());
    }

    @Test
    public void excludeRulesAreIgnored() throws Exception {
        CheckoutRules rules = new CheckoutRules("+:Source\n-:Source/Generated");
        assertEquals(Arrays.asList("Source", "Source/..."), DvCli.downloadPatterns(rules));
    }

    @Test
    public void sourcePatternsUseTheRepoSideOfRulesThatMoveFiles() {
        assertEquals(Arrays.asList("Source", "Source/..."), DvCli.sourcePatterns(new CheckoutRules("+:Source=>src")));
        assertEquals(Collections.singletonList("..."), DvCli.sourcePatterns(new CheckoutRules("+:.=>sub")));
    }

    @Test
    public void wildcardsDownloadTheWholeRepo() throws Exception {
        assertEquals(Collections.singletonList("..."), DvCli.downloadPatterns(new CheckoutRules("+:Source/**/*.cpp")));
    }

    @Test
    public void aWildcardExcludeKeepsTheIncludePatterns() throws Exception {
        assertEquals(Arrays.asList("Source", "Source/..."),
                DvCli.downloadPatterns(new CheckoutRules("+:Source\n-:**/*.tmp")));
    }

    @Test
    public void rulesThatMoveFilesAreRejected() {
        try {
            DvCli.downloadPatterns(new CheckoutRules("+:Source=>src"));
            fail("expected UnsupportedRulesException");
        } catch (DvCli.UnsupportedRulesException e) {
            assertTrue(e.getMessage().contains("=>"));
        }
    }
}
