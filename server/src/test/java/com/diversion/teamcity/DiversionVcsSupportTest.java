package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import com.diversion.teamcity.common.DvCheckout;
import com.diversion.teamcity.common.DvCli;
import jetbrains.buildServer.vcs.CheckoutRules;
import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.VcsRoot;
import jetbrains.buildServer.vcs.impl.VcsRootImpl;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.diversion.teamcity.FakeApi.added;
import static com.diversion.teamcity.FakeApi.deleted;
import static com.diversion.teamcity.FakeApi.renamed;
import static com.diversion.teamcity.PatchWriterTest.write;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DiversionVcsSupportTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private final List<List<String>> commands = new ArrayList<>();
    private final DvCheckout.Runner runner = (command, dir, env, secrets, output, what) -> {
        commands.add(command);
        return command.get(1).equals("authenticate") ? "Logged in as acc-1\n" : "";
    };

    @Test
    public void fullPatchDownloadsTheCommitAndAddsEveryFile() throws Exception {
        ServerCheckout checkout = new ServerCheckout(temp.newFolder("caches"), runner);
        VcsRootImpl root = DiversionCollectChangesPolicyTest.root();
        File cache = checkout.cacheDir(root, "dv.repo.1", Collections.singletonList("..."));
        write(new File(cache, "a.txt"));
        markComplete(cache);
        RecordingPatchBuilder builder = new RecordingPatchBuilder();

        FakeVcsSupport.create(new FakeApi(), checkout).buildPatch(root, null, "dv.commit.5", builder, CheckoutRules.DEFAULT);

        assertEquals(Collections.singletonList("create a.txt mode=null = a.txt"), builder.calls);
        List<String> download = commands.get(1);
        assertEquals(Arrays.asList("dv", "download", "--dir", cache.getAbsolutePath(), "--repo", "dv.repo.1", "--ref",
                "dv.commit.5", "--full-files", "--", "..."), download);
    }

    @Test
    public void aRuleThatMovesFilesDownloadsItsRepoSideOnly() throws Exception {
        ServerCheckout checkout = new ServerCheckout(temp.newFolder("caches"), runner);
        VcsRootImpl root = DiversionCollectChangesPolicyTest.root();
        CheckoutRules rules = new CheckoutRules("+:Source=>src");
        File cache = checkout.cacheDir(root, "dv.repo.1", Arrays.asList("Source", "Source/..."));
        write(new File(cache, "Source/Main.cpp"));
        RecordingPatchBuilder builder = new RecordingPatchBuilder();

        FakeVcsSupport.create(new FakeApi(), checkout).buildPatch(root, null, "dv.commit.5", builder, rules);

        assertEquals(Collections.singletonList("create src/Main.cpp mode=null = Main.cpp"), builder.calls);
        List<String> download = commands.get(1);
        assertEquals(Arrays.asList("--", "Source", "Source/..."), download.subList(download.size() - 3, download.size()));
    }

    @Test
    public void incrementalPatchUsesOneCompareFromTheAgentsCommit() throws Exception {
        ServerCheckout checkout = new ServerCheckout(temp.newFolder("caches"), runner);
        VcsRootImpl root = DiversionCollectChangesPolicyTest.root();
        File cache = checkout.cacheDir(root, "dv.repo.1", Collections.singletonList("..."));
        write(new File(cache, "b.txt"));
        write(new File(cache, "new.txt"));
        FakeApi api = new FakeApi().compare("dv.commit.4", "dv.commit.9",
                added("new.txt"), renamed("a.txt", "b.txt"), deleted("old.txt"));
        RecordingPatchBuilder builder = new RecordingPatchBuilder();

        FakeVcsSupport.create(api, checkout).buildPatch(root, "dv.commit.4", "dv.commit.9", builder, CheckoutRules.DEFAULT);

        assertEquals(Arrays.asList("delete a.txt", "delete old.txt", "change new.txt mode=null = new.txt",
                "change b.txt mode=null = b.txt"), builder.calls);
        assertEquals(Collections.singletonList("compare dv.commit.4..dv.commit.9"), api.calls);
    }

    @Test
    public void anIncrementalPatchFailsWhenTheTokenCannotReadSomeFiles() throws Exception {
        ServerCheckout checkout = new ServerCheckout(temp.newFolder("caches"), runner);
        FakeApi api = new FakeApi().compare("dv.commit.4", "dv.commit.9", added("a.txt"));
        api.restricted = true;
        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        try {
            FakeVcsSupport.create(api, checkout).buildPatch(DiversionCollectChangesPolicyTest.root(), "dv.commit.4",
                    "dv.commit.9", builder, CheckoutRules.DEFAULT);
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("cannot read some files"));
        }
        assertTrue(builder.calls.isEmpty());
    }

    @Test
    public void anIncrementalPatchWithTooManyChangesAdvisesACleanCheckout() throws Exception {
        ServerCheckout checkout = new ServerCheckout(temp.newFolder("caches"), runner);
        ApiChange[] changes = new ApiChange[DiversionVcsSupport.MAX_PATCH_CHANGES + 1];
        for (int i = 0; i < changes.length; i++) {
            changes[i] = added("f" + i);
        }
        FakeApi api = new FakeApi().compare("dv.commit.4", "dv.commit.9", changes);
        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        try {
            FakeVcsSupport.create(api, checkout).buildPatch(DiversionCollectChangesPolicyTest.root(), "dv.commit.4",
                    "dv.commit.9", builder, CheckoutRules.DEFAULT);
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("clean checkout"));
        }
        assertTrue(builder.calls.isEmpty());
    }

    @Test
    public void aPatchBackToAnOlderCommitWritesEveryFileAndRemovesNewerOnes() throws Exception {
        ServerCheckout checkout = new ServerCheckout(temp.newFolder("caches"), runner);
        VcsRootImpl root = DiversionCollectChangesPolicyTest.root();
        File cache = checkout.cacheDir(root, "dv.repo.1", Collections.singletonList("..."));
        write(new File(cache, "A.txt"));
        write(new File(cache, "same.txt"));
        // The agent has commit 9, where A.txt was moved to B.txt and new.txt was added. Back to 4,
        // the compare shows the move as a change of B.txt with only a base item.
        ApiChange movedBack = new ApiChange(ApiChange.MODIFIED, new ApiChange.Entry("B.txt", null, 33188), null);
        FakeApi api = new FakeApi().compare("dv.commit.9", "dv.commit.4", movedBack, deleted("new.txt"));
        RecordingPatchBuilder builder = new RecordingPatchBuilder();

        FakeVcsSupport.create(api, checkout).buildPatch(root, "dv.commit.9", "dv.commit.4", builder, CheckoutRules.DEFAULT);

        assertEquals(Arrays.asList("delete new.txt", "delete B.txt"), builder.calls.subList(0, 2));
        List<String> writes = new ArrayList<>(builder.calls.subList(2, builder.calls.size()));
        Collections.sort(writes);
        assertEquals(Arrays.asList("change A.txt mode=null = A.txt", "change same.txt mode=null = same.txt"), writes);
    }

    private static void markComplete(File cache) throws java.io.IOException {
        java.nio.file.Files.write(ServerCheckout.completeMarker(cache).toPath(), new byte[0]);
    }

    @Test
    public void aForwardPatchOverABranchResetWritesEveryFile() throws Exception {
        ServerCheckout checkout = new ServerCheckout(temp.newFolder("caches"), runner);
        VcsRootImpl root = DiversionCollectChangesPolicyTest.root();
        File cache = checkout.cacheDir(root, "dv.repo.1", Collections.singletonList("..."));
        write(new File(cache, "A.txt"));
        markComplete(cache);
        // The branch was reset under the agent's commit 4; the compare to 9 shows a move as a
        // change of the agent's path only.
        ApiChange onlyAgentSide = new ApiChange(ApiChange.MODIFIED, new ApiChange.Entry("B.txt", null, 33188), null);
        FakeApi api = new FakeApi().compare("dv.commit.4", "dv.commit.9", onlyAgentSide);
        RecordingPatchBuilder builder = new RecordingPatchBuilder();

        FakeVcsSupport.create(api, checkout).buildPatch(root, "dv.commit.4", "dv.commit.9", builder, CheckoutRules.DEFAULT);

        assertEquals(Arrays.asList("delete B.txt", "change A.txt mode=null = A.txt"), builder.calls);
    }

    @Test
    public void aPatchToTheSameCommitIsEmpty() throws Exception {
        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        FakeVcsSupport.create(new FakeApi(), null).buildPatch(DiversionCollectChangesPolicyTest.root(), "dv.commit.4",
                "dv.commit.4", builder, CheckoutRules.DEFAULT);
        assertTrue(builder.calls.isEmpty());
    }

    @Test
    public void currentVersionIsTheBranchHead() throws Exception {
        FakeApi api = new FakeApi();
        api.branchHead = "dv.commit.42";
        DiversionVcsSupport vcs = FakeVcsSupport.create(api, null);
        assertEquals("dv.commit.42", vcs.getCurrentVersion(DiversionCollectChangesPolicyTest.root()));
        assertEquals("Branch main is at dv.commit.42", vcs.testConnection(DiversionCollectChangesPolicyTest.root()));
    }

    @Test
    public void testConnectionIsOfferedAndReadsTheBranchWithTheRootsToken() throws Exception {
        List<String> tokens = new ArrayList<>();
        DiversionVcsSupport vcs = new DiversionVcsSupport(new ServerCheckout(temp.newFolder("caches"), runner)) {
            @Override
            DiversionApi api(VcsRoot root) throws VcsException {
                tokens.add(DiversionSettings.token(root));
                FakeApi api = new FakeApi();
                api.branchHead = "dv.commit.7";
                return api;
            }
        };

        assertSame(vcs, vcs.getTestConnectionSupport());
        assertSame(vcs, vcs.getVcsExtension(jetbrains.buildServer.vcs.TestConnectionSupport.class));
        assertEquals("Branch main is at dv.commit.7",
                vcs.getTestConnectionSupport().testConnection(DiversionCollectChangesPolicyTest.root()));
        assertEquals(Collections.singletonList("dvk_servertoken"), tokens);
    }

    @Test
    public void testConnectionUsesTheRealClientWithTheRootsToken() throws Exception {
        // The real client is built from the root: an unreachable API URL fails, and the error has no token.
        VcsRootImpl root = DiversionCollectChangesPolicyTest.root();
        root.addProperty(DiversionSettings.API_URL, "http://127.0.0.1:1/v0");
        DiversionVcsSupport vcs = new DiversionVcsSupport(new ServerCheckout(temp.newFolder("caches2"), runner));
        try {
            vcs.getTestConnectionSupport().testConnection(root);
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("/repos/dv.repo.1/branches"));
            assertFalse(e.getMessage().contains("dvk_servertoken"));
        }
    }

    @Test
    public void labelsAndContentGoThroughTheApi() throws Exception {
        FakeApi api = new FakeApi();
        DiversionVcsSupport vcs = FakeVcsSupport.create(api, null);
        VcsRootImpl root = DiversionCollectChangesPolicyTest.root();

        assertEquals("release_1", vcs.getLabelingSupport().label("release 1", "dv.commit.3", root, CheckoutRules.DEFAULT));
        assertEquals("Source/a.cpp", new String(vcs.getContentProvider().getContent("Source/a.cpp", root, "dv.commit.3")));
        assertEquals(Arrays.asList("createTag release_1 dv.commit.3", "fileContent dv.commit.3 Source/a.cpp"), api.calls);
        try {
            vcs.getContentProvider().getContent("../secret", root, "dv.commit.3");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("not inside"));
        }
    }

    @Test
    public void versionsCompareByCommitNumber() {
        DiversionVcsSupport vcs = FakeVcsSupport.create(new FakeApi(), null);
        assertTrue(vcs.getVersionComparator().compare("dv.commit.9", "dv.commit.10") < 0);
    }

    @Test
    public void serverSideDownloadNeedsAToken() throws Exception {
        VcsRootImpl root = DiversionCollectChangesPolicyTest.root();
        root.addProperty(DiversionSettings.API_TOKEN, "");
        ServerCheckout checkout = new ServerCheckout(temp.newFolder("caches"), runner);
        try {
            FakeVcsSupport.create(new FakeApi(), checkout).buildPatch(root, null, "dv.commit.5",
                    new RecordingPatchBuilder(), CheckoutRules.DEFAULT);
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("API token"));
        }
        assertTrue(commands.isEmpty());
    }

    @Test
    public void eachPatternSetHasItsOwnCacheDir() throws Exception {
        ServerCheckout checkout = new ServerCheckout(temp.newFolder("caches"), runner);
        VcsRootImpl root = DiversionCollectChangesPolicyTest.root();
        File all = checkout.cacheDir(root, "dv.repo.1", Collections.singletonList("..."));
        File source = checkout.cacheDir(root, "dv.repo.1", DvCli.sourcePatterns(new CheckoutRules("+:Source")));
        assertFalse(all.equals(source));
    }
}
