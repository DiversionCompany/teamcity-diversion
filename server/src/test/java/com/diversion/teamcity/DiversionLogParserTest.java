package com.diversion.teamcity;

import jetbrains.buildServer.vcs.ModificationData;
import jetbrains.buildServer.vcs.VcsChange;
import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.impl.VcsRootImpl;
import org.jetbrains.annotations.NotNull;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DiversionLogParserTest {

    private static final String HEADER = String.join("\n",
            "",
            "commit dv.commit.12 (dv.branch.1)",
            "Author: Dev <dev@example.com>",
            "Date:   11-29-2026 10:00:00",
            "",
            "\tA\tmessage line that looks like a status line",
            "");

    private static final String LOG = String.join("\n",
            "commit dv.commit.30 (dv.branch.1)",
            "Author: Dev <dev@example.com>",
            "Date:   11-29-2026 12:00:00",
            "",
            "\tthird",
            "",
            "commit dv.commit.21 (dv.branch.1)",
            "Merge:  dv.commit.25",
            "Author: Dev <dev@example.com>",
            "Date:   11-29-2026 11:00:00",
            "",
            "\tsecond",
            "",
            "commit dv.commit.7 (dv.branch.1)",
            "Author: Dev <dev@example.com>",
            "Date:   11-29-2026 10:00:00",
            "",
            "\tfirst",
            "");

    @Test
    public void parseNameStatusMapsEveryStatus() throws Exception {
        List<VcsChange> changes = DiversionLogParser.parseNameStatus(HEADER + String.join("\n",
                "A\tContent/New.uasset",
                "M\tSource/Main.cpp",
                "D\tSource/Old.h",
                "R\tContent/A.umap -> Content/B.umap"), "dv.commit.12", "dv.commit.9");

        assertEquals(5, changes.size());
        assertChange(changes.get(0), VcsChange.Type.ADDED, "Content/New.uasset", null, "dv.commit.12");
        assertChange(changes.get(1), VcsChange.Type.CHANGED, "Source/Main.cpp", "dv.commit.9", "dv.commit.12");
        assertChange(changes.get(2), VcsChange.Type.REMOVED, "Source/Old.h", "dv.commit.9", null);
        assertChange(changes.get(3), VcsChange.Type.REMOVED, "Content/A.umap", "dv.commit.9", null);
        assertChange(changes.get(4), VcsChange.Type.ADDED, "Content/B.umap", null, "dv.commit.12");
    }

    @Test
    public void parseNameStatusDropsFolderEntries() throws Exception {
        // dv lists a renamed folder and each file in it.
        List<VcsChange> changes = DiversionLogParser.parseNameStatus(HEADER + String.join("\n",
                "R\tContent/Maps -> Content/Levels",
                "R\tContent/Maps/L1.umap -> Content/Levels/L1.umap"), "dv.commit.12", "dv.commit.9");

        assertEquals(2, changes.size());
        assertChange(changes.get(0), VcsChange.Type.REMOVED, "Content/Maps/L1.umap", "dv.commit.9", null);
        assertChange(changes.get(1), VcsChange.Type.ADDED, "Content/Levels/L1.umap", null, "dv.commit.12");
    }

    @Test
    public void parseNameStatusSkipsPathsOutsideTheCheckout() throws Exception {
        List<VcsChange> changes = DiversionLogParser.parseNameStatus(HEADER + String.join("\n",
                "D\t../..",
                "A\t/etc/passwd",
                "A\tok/../../x",
                "M\tok/file.txt"), "dv.commit.12", "dv.commit.9");

        assertEquals(1, changes.size());
        assertEquals("ok/file.txt", changes.get(0).getRelativeFileName());
    }

    @Test
    public void parseNameStatusFailsWithoutAFileList() {
        // A dv without --name-status prints only the header.
        try {
            DiversionLogParser.parseNameStatus(HEADER, "dv.commit.12", "dv.commit.9");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("--name-status"));
        }
    }

    @Test
    public void parseReturnsTheRangeOldestFirstWithParentsFromTheLog() throws Exception {
        Map<String, String> show = new HashMap<>();
        show.put("dv.commit.30", "M\tSource/Main.cpp");
        show.put("dv.commit.21", "D\tSource/Old.h");

        // Commits 8 to 29 belong to other branches; the parent of 21 on this branch is 7.
        List<ModificationData> mods = new DiversionLogParser(new FakeExecutor(show))
                .parse(LOG, new VcsRootImpl(1, "diversion"), 7, 30);

        assertEquals(2, mods.size());
        assertEquals("dv.commit.21", mods.get(0).getVersion());
        assertEquals("second", mods.get(0).getDescription());
        assertChange(mods.get(0).getChanges().get(0), VcsChange.Type.REMOVED, "Source/Old.h", "dv.commit.7", null);
        assertEquals("dv.commit.30", mods.get(1).getVersion());
        assertChange(mods.get(1).getChanges().get(0), VcsChange.Type.CHANGED, "Source/Main.cpp",
                "dv.commit.21", "dv.commit.30");
    }

    @Test
    public void parseDescribesACommitWithNoFileChanges() throws Exception {
        Map<String, String> show = new HashMap<>();
        show.put("dv.commit.7", HEADER + "No changes detected");

        List<ModificationData> mods = new DiversionLogParser(new FakeExecutor(show))
                .parse(LOG, new VcsRootImpl(1, "diversion"), 6, 7);

        assertEquals(1, mods.size());
        VcsChange change = mods.get(0).getChanges().get(0);
        assertEquals("No file changes in this commit", change.getChangeTypeName());
        assertNull(change.getBeforeChangeRevisionNumber());
    }

    @Test
    public void parsePassesDvShowFailuresToTeamCity() {
        try {
            new DiversionLogParser(new FakeExecutor(new HashMap<>()))
                    .parse(LOG, new VcsRootImpl(1, "diversion"), 21, 30);
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("dv.commit.30"));
        }
    }

    @Test
    public void reachesCommitTellsWhetherTheLogIsLongEnough() throws Exception {
        DiversionLogParser parser = new DiversionLogParser(new FakeExecutor(new HashMap<>()));
        assertTrue(parser.reachesCommit(LOG, 7));
        assertTrue(parser.reachesCommit(LOG, 10));
        assertFalse(parser.reachesCommit(LOG, 5));
    }

    private static void assertChange(VcsChange change, VcsChange.Type type, String path,
                                     String before, String after) {
        assertEquals(type, change.getType());
        assertEquals(path, change.getRelativeFileName());
        assertEquals(before, change.getBeforeChangeRevisionNumber());
        assertEquals(after, change.getAfterChangeRevisionNumber());
    }

    /** Returns canned `dv show` output, and fails like dv for a commit it doesn't know. */
    private static final class FakeExecutor extends DiversionCommandExecutor {
        private final Map<String, String> showOutput;

        FakeExecutor(Map<String, String> showOutput) {
            super("dv", null);
            this.showOutput = showOutput;
        }

        @NotNull
        @Override
        public String getCommitChanges(@NotNull String commitId) throws VcsException {
            String output = showOutput.get(commitId);
            if (output == null) {
                throw new VcsException("dv show failed for " + commitId);
            }
            return output;
        }
    }
}
