package com.diversion.teamcity;

import jetbrains.buildServer.vcs.CheckoutRules;
import jetbrains.buildServer.vcs.ModificationData;
import jetbrains.buildServer.vcs.RepositoryStateData;
import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.impl.VcsRootImpl;
import org.junit.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DiversionCollectChangesPolicyTest {

    // A log window that ends at commit 2000, far after commit 1.
    private static final String LOG = String.join("\n",
            "commit dv.commit.3000 (dv.branch.1)",
            "Author: Dev <dev@example.com>",
            "Date:   11-29-2026 12:00:00",
            "",
            "\tnewest",
            "",
            "commit dv.commit.2000 (dv.branch.1)",
            "Author: Dev <dev@example.com>",
            "Date:   11-29-2026 11:00:00",
            "",
            "\toldest in window",
            "");

    @Test
    public void logRequestIsCappedAtTheMostDvReturns() throws Exception {
        FakeDvVcsSupport vcs = vcsWithLog();

        vcs.getCollectChangesPolicy().collectChanges(new VcsRootImpl(1, "diversion"),
                RepositoryStateData.createSingleVersionState("dv.commit.1"),
                RepositoryStateData.createSingleVersionState("dv.commit.3000"), CheckoutRules.DEFAULT);

        assertEquals(Collections.singletonList(DiversionSettings.MAX_LOG_ENTRIES), vcs.executor.logSizes);
    }

    @Test
    public void pollingListsTheNewestCommitsWhenTheWindowIsTooShort() throws Exception {
        FakeDvVcsSupport vcs = vcsWithLog();

        // Polling retries the same range until it succeeds, so it must not fail here.
        List<ModificationData> mods = vcs.getCollectChangesPolicy().collectChanges(new VcsRootImpl(1, "diversion"),
                RepositoryStateData.createSingleVersionState("dv.commit.1"),
                RepositoryStateData.createSingleVersionState("dv.commit.3000"), CheckoutRules.DEFAULT);

        assertEquals(2, mods.size());
        assertEquals("dv.commit.2000", mods.get(0).getVersion());
        assertEquals("dv.commit.3000", mods.get(1).getVersion());
    }

    @Test
    public void patchFailsWhenTheWindowIsTooShort() {
        FakeDvVcsSupport vcs = vcsWithLog();
        try {
            vcs.collectChanges(new VcsRootImpl(1, "diversion"), "dv.commit.1", "dv.commit.3000", CheckoutRules.DEFAULT);
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("do not reach dv.commit.1"));
        }
    }

    private static FakeDvVcsSupport vcsWithLog() {
        FakeDvVcsSupport vcs = new FakeDvVcsSupport();
        vcs.executor.branchHead = "dv.commit.3000";
        vcs.executor.logOutput = LOG;
        vcs.executor.showOutput.put("dv.commit.2000", "A\tSource/Main.cpp");
        vcs.executor.showOutput.put("dv.commit.3000", "M\tSource/Main.cpp");
        return vcs;
    }
}
