package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import jetbrains.buildServer.vcs.CheckoutRules;
import jetbrains.buildServer.vcs.ModificationData;
import jetbrains.buildServer.vcs.RepositoryStateData;
import jetbrains.buildServer.vcs.VcsChange;
import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.impl.VcsRootImpl;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static com.diversion.teamcity.FakeApi.added;
import static com.diversion.teamcity.FakeApi.deleted;
import static com.diversion.teamcity.FakeApi.modified;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DiversionCollectChangesPolicyTest {

    @Test
    public void listsTheRangeOldestFirstWithChangesAgainstTheFirstParent() throws Exception {
        // Commits 8 to 20 and 22 to 29 belong to other branches.
        FakeApi api = new FakeApi().history(31, 30, 21, 7, 3)
                .compare("dv.commit.7", "dv.commit.21", deleted("Source/Old.h"))
                .compare("dv.commit.21", "dv.commit.30", modified("Source/Main.cpp"));

        List<ModificationData> mods = collect(api, "dv.commit.7", "dv.commit.30");

        assertEquals(2, mods.size());
        assertEquals("dv.commit.21", mods.get(0).getVersion());
        assertEquals("commit 21", mods.get(0).getDescription());
        assertEquals("Dev <dev@example.com>", mods.get(0).getUserName());
        ChangeMapperTest.assertChange(mods.get(0).getChanges().get(0), VcsChange.Type.REMOVED, "Source/Old.h",
                "dv.commit.7", null);
        assertEquals("dv.commit.30", mods.get(1).getVersion());
        ChangeMapperTest.assertChange(mods.get(1).getChanges().get(0), VcsChange.Type.CHANGED, "Source/Main.cpp",
                "dv.commit.21", "dv.commit.30");
        // The list starts at toVersion: commit 31 is not asked for, and no window can miss a commit.
        assertEquals("commits dv.commit.30 skip=0 limit=" + DiversionCollectChangesPolicy.PAGE_SIZE, api.calls.get(0));
    }

    @Test
    public void pagesUntilTheFromCommit() throws Exception {
        long[] numbers = new long[250];
        for (int i = 0; i < numbers.length; i++) {
            numbers[i] = 300 - i;
        }
        FakeApi api = new FakeApi().history(numbers);
        for (int i = 0; i + 1 < numbers.length; i++) {
            api.compare("dv.commit." + numbers[i + 1], "dv.commit." + numbers[i], added("f" + numbers[i]));
        }

        List<ModificationData> mods = collect(api, "dv.commit.100", "dv.commit.300");

        assertEquals(200, mods.size());
        assertEquals("dv.commit.101", mods.get(0).getVersion());
        assertEquals("dv.commit.300", mods.get(199).getVersion());
        assertTrue(api.calls.contains("commits dv.commit.300 skip=200 limit=100"));
        assertTrue(!api.calls.contains("commits dv.commit.300 skip=300 limit=100"));
    }

    @Test
    public void aResetBranchStillListsEveryNewCommit() throws Exception {
        // The branch was reset from 40 back to 10, then got commits 50 and 60.
        FakeApi api = new FakeApi().history(60, 50, 10)
                .compare("dv.commit.10", "dv.commit.50", added("a"))
                .compare("dv.commit.50", "dv.commit.60", added("b"));

        List<ModificationData> mods = collect(api, "dv.commit.40", "dv.commit.60");

        assertEquals(Arrays.asList("dv.commit.50", "dv.commit.60"),
                Arrays.asList(mods.get(0).getVersion(), mods.get(1).getVersion()));
    }

    @Test
    public void theFirstCommitIsComparedWithTheEmptyTree() throws Exception {
        FakeApi api = new FakeApi().history(1).compare(null, "dv.commit.1", added("README.md"));

        List<ModificationData> mods = collect(api, "dv.commit.0", "dv.commit.1");

        ChangeMapperTest.assertChange(mods.get(0).getChanges().get(0), VcsChange.Type.ADDED, "README.md", null,
                "dv.commit.1");
    }

    @Test
    public void aCommitWithoutFileChangesHasAnEmptyChangeList() throws Exception {
        FakeApi api = new FakeApi().history(2, 1).compare("dv.commit.1", "dv.commit.2");
        assertTrue(collect(api, "dv.commit.1", "dv.commit.2").get(0).getChanges().isEmpty());
    }

    @Test
    public void nothingIsAskedWhenNoCommitIsNew() throws Exception {
        FakeApi api = new FakeApi();
        assertTrue(collect(api, "dv.commit.5", "dv.commit.5").isEmpty());
        assertTrue(api.calls.isEmpty());
    }

    @Test
    public void pollingListsTheNewestCommitsWhenTooManyAreNew() throws Exception {
        FakeApi api = manyCommits();
        // Polling retries the same range until it succeeds, so it must not fail here.
        List<ModificationData> mods = collect(api, "dv.commit.1", "dv.commit.1500");
        assertEquals(DiversionCollectChangesPolicy.MAX_COMMITS, mods.size());
        assertEquals("dv.commit.1500", mods.get(mods.size() - 1).getVersion());
        assertEquals("dv.commit.501", mods.get(0).getVersion());
    }

    @Test
    public void aCommitWithExactlyTheMostChangesIsListedWhole() throws Exception {
        FakeApi api = new FakeApi().history(2, 1).compare("dv.commit.1", "dv.commit.2",
                added("a"), added("b"), added("c"));

        List<ModificationData> mods = collect(api, "dv.commit.1", "dv.commit.2",
                new DiversionCollectChangesPolicy.Limits(10, 3, 100));

        assertEquals(3, mods.get(0).getChanges().size());
        assertFalse(api.stoppedEarly);
    }

    @Test
    public void aLargerCommitIsCutAtTheMostChanges() throws Exception {
        FakeApi api = new FakeApi().history(2, 1).compare("dv.commit.1", "dv.commit.2",
                added("a"), added("b"), added("c"), added("d"));

        List<ModificationData> mods = collect(api, "dv.commit.1", "dv.commit.2",
                new DiversionCollectChangesPolicy.Limits(10, 3, 100));

        assertEquals(3, mods.get(0).getChanges().size());
        assertTrue(api.stoppedEarly);
    }

    @Test
    public void oneCheckStopsListingOlderCommitsAfterTheChangeBudget() throws Exception {
        FakeApi api = new FakeApi().history(4, 3, 2, 1)
                .compare("dv.commit.3", "dv.commit.4", added("d1"), added("d2"))
                .compare("dv.commit.2", "dv.commit.3", added("c1"), added("c2"))
                .compare("dv.commit.1", "dv.commit.2", added("b1"));

        // The budget of 3 is reached by commit 3, so commit 2 is left out and not compared.
        List<ModificationData> mods = collect(api, "dv.commit.1", "dv.commit.4",
                new DiversionCollectChangesPolicy.Limits(10, 10, 3));

        assertEquals(Arrays.asList("dv.commit.3", "dv.commit.4"),
                Arrays.asList(mods.get(0).getVersion(), mods.get(1).getVersion()));
        assertFalse(api.calls.contains("compare dv.commit.1..dv.commit.2"));
    }

    @Test
    public void restrictedFilesDoNotFailTheCheck() throws Exception {
        FakeApi api = new FakeApi().history(2, 1).compare("dv.commit.1", "dv.commit.2", added("a"));
        api.restricted = true;
        assertEquals(1, collect(api, "dv.commit.1", "dv.commit.2").get(0).getChanges().size());
    }

    @Test
    public void aCommitWhoseFileListTimesOutIsListedWithoutFiles() throws Exception {
        FakeApi api = new FakeApi().history(3, 2, 1)
                .compare("dv.commit.1", "dv.commit.2", added("a"))
                .compare("dv.commit.2", "dv.commit.3", added("b"));
        api.timeoutFor = "dv.commit.2";

        List<ModificationData> mods = collect(api, "dv.commit.1", "dv.commit.3");

        assertEquals(2, mods.size());
        assertTrue(mods.get(0).getChanges().isEmpty());
        assertEquals(1, mods.get(1).getChanges().size());
    }

    @Test
    public void anApiErrorReachesTeamCity() {
        // No compare is set up, so the fake answers 429 like a busy server.
        FakeApi api = new FakeApi().history(3, 2);
        try {
            collect(api, "dv.commit.2", "dv.commit.3");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("429"));
        }
    }

    @Test
    public void thePolicyUsesTheVcsSupportApi() throws Exception {
        FakeApi api = new FakeApi().history(2, 1).compare("dv.commit.1", "dv.commit.2", added("a"));
        api.branchHead = "dv.commit.2";
        DiversionVcsSupport vcs = FakeVcsSupport.create(api, null);

        assertEquals(RepositoryStateData.createSingleVersionState("dv.commit.2"),
                vcs.getCollectChangesPolicy().getCurrentState(root()));
        List<ModificationData> mods = vcs.getCollectChangesPolicy().collectChanges(root(),
                RepositoryStateData.createSingleVersionState("dv.commit.1"),
                RepositoryStateData.createSingleVersionState("dv.commit.2"), CheckoutRules.DEFAULT);
        assertEquals(1, mods.size());
        assertEquals("branchHead dv.repo.1 main", api.calls.get(0));
    }

    private static FakeApi manyCommits() {
        long[] numbers = new long[1500];
        for (int i = 0; i < numbers.length; i++) {
            numbers[i] = 1500 - i;
        }
        FakeApi api = new FakeApi().history(numbers);
        for (int i = 0; i + 1 < numbers.length; i++) {
            api.compare("dv.commit." + numbers[i + 1], "dv.commit." + numbers[i]);
        }
        return api;
    }

    private static List<ModificationData> collect(FakeApi api, String from, String to) throws VcsException {
        return collect(api, from, to, DiversionCollectChangesPolicy.LIMITS);
    }

    private static List<ModificationData> collect(FakeApi api, String from, String to,
                                                  DiversionCollectChangesPolicy.Limits limits) throws VcsException {
        return DiversionCollectChangesPolicy.collectChanges(api, root(), from, to, limits);
    }

    static VcsRootImpl root() {
        VcsRootImpl root = new VcsRootImpl(1, DiversionSettings.VCS_NAME);
        root.addProperty(DiversionSettings.REPOSITORY_ID, "dv.repo.1");
        root.addProperty(DiversionSettings.BRANCH_NAME, "main");
        root.addProperty(DiversionSettings.API_TOKEN, "dvk_servertoken");
        return root;
    }

}
