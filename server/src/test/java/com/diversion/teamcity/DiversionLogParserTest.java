package com.diversion.teamcity;

import jetbrains.buildServer.vcs.ModificationData;
import jetbrains.buildServer.vcs.VcsChange;
import jetbrains.buildServer.vcs.impl.VcsRootImpl;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class DiversionLogParserTest {

    private static final String SHOW_OUTPUT = String.join("\n",
            "",
            "commit dv.commit.12 (dv.branch.1)",
            "Author: Dev <dev@example.com>",
            "Date:   11-29-2026 10:00:00",
            "",
            "\tA\tmessage line that looks like a status line",
            "",
            "A\tContent/New.uasset",
            "M\tSource/Main.cpp",
            "D\tSource/Old.h",
            "R\tContent/A.umap -> Content/B.umap",
            "");

    @Test
    public void parseNameStatusMapsEveryStatus() {
        List<VcsChange> changes = DiversionLogParser.parseNameStatus(SHOW_OUTPUT, "dv.commit.12", "dv.commit.9");

        assertEquals(5, changes.size());
        assertChange(changes.get(0), VcsChange.Type.ADDED, "Content/New.uasset", null, "dv.commit.12");
        assertChange(changes.get(1), VcsChange.Type.CHANGED, "Source/Main.cpp", "dv.commit.9", "dv.commit.12");
        assertChange(changes.get(2), VcsChange.Type.REMOVED, "Source/Old.h", "dv.commit.9", null);
        assertChange(changes.get(3), VcsChange.Type.REMOVED, "Content/A.umap", "dv.commit.9", null);
        assertChange(changes.get(4), VcsChange.Type.ADDED, "Content/B.umap", null, "dv.commit.12");
    }

    @Test
    public void parseNameStatusIgnoresNoChanges() {
        assertEquals(0, DiversionLogParser.parseNameStatus("No changes detected\n", "dv.commit.3", "dv.commit.2").size());
    }

    @Test
    public void parseKeepsOnlyTheRangeAndUsesTheOlderLogEntryAsParent() throws Exception {
        String log = String.join("\n",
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

        // Commits 8 to 29 belong to other branches; the parent of 21 on this branch is 7.
        List<ModificationData> mods = new DiversionLogParser(null)
                .parse(log, new VcsRootImpl(1, "diversion"), 7, 30);

        assertEquals(2, mods.size());
        assertEquals("dv.commit.30", mods.get(0).getVersion());
        assertEquals("third", mods.get(0).getDescription());
        assertEquals("dv.commit.21", mods.get(0).getChanges().get(0).getBeforeChangeRevisionNumber());
        assertEquals("dv.commit.21", mods.get(1).getVersion());
        assertEquals("dv.commit.7", mods.get(1).getChanges().get(0).getBeforeChangeRevisionNumber());
    }

    @Test
    public void parseGivesTheOldestLogEntryNoParent() throws Exception {
        String log = String.join("\n",
                "commit dv.commit.1 (dv.branch.1)",
                "Author: Dev <dev@example.com>",
                "Date:   11-29-2026 10:00:00",
                "",
                "\tinitial",
                "");

        List<ModificationData> mods = new DiversionLogParser(null)
                .parse(log, new VcsRootImpl(1, "diversion"), 0, 1);

        assertEquals(1, mods.size());
        assertNull(mods.get(0).getChanges().get(0).getBeforeChangeRevisionNumber());
    }

    private static void assertChange(VcsChange change, VcsChange.Type type, String path,
                                     String before, String after) {
        assertEquals(type, change.getType());
        assertEquals(path, change.getRelativeFileName());
        assertEquals(before, change.getBeforeChangeRevisionNumber());
        assertEquals(after, change.getAfterChangeRevisionNumber());
    }
}
