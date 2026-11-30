package com.diversion.teamcity;

import jetbrains.buildServer.vcs.VcsChange;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.diversion.teamcity.FakeApi.added;
import static com.diversion.teamcity.FakeApi.deleted;
import static com.diversion.teamcity.FakeApi.folder;
import static com.diversion.teamcity.FakeApi.modified;
import static com.diversion.teamcity.FakeApi.renamed;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ChangeMapperTest {

    @Test
    public void mapsEveryStatusLikeDvShow() {
        List<VcsChange> changes = ChangeMapper.vcsChanges(Arrays.asList(
                added("Content/New.uasset"),
                modified("Source/Main.cpp"),
                deleted("Source/Old.h"),
                renamed("Content/A.umap", "Content/B.umap")), "dv.commit.12", "dv.commit.9");

        assertEquals(5, changes.size());
        // Removals come first.
        assertChange(changes.get(0), VcsChange.Type.REMOVED, "Source/Old.h", "dv.commit.9", null);
        assertChange(changes.get(1), VcsChange.Type.REMOVED, "Content/A.umap", "dv.commit.9", null);
        assertChange(changes.get(2), VcsChange.Type.ADDED, "Content/New.uasset", null, "dv.commit.12");
        assertChange(changes.get(3), VcsChange.Type.CHANGED, "Source/Main.cpp", "dv.commit.9", "dv.commit.12");
        assertChange(changes.get(4), VcsChange.Type.ADDED, "Content/B.umap", null, "dv.commit.12");
    }

    @Test
    public void aRenameIsFoundByDifferentPathsWithoutPrevPath() {
        ApiChange moved = new ApiChange(ApiChange.MODIFIED, new ApiChange.Entry("a.txt", null, 33188),
                new ApiChange.Entry("b.txt", null, 33188));
        assertEquals(Arrays.asList("REMOVE a.txt", "ADD b.txt"), describe(ChangeMapper.edits(Collections.singletonList(moved))));
    }

    @Test
    public void aStalePrevPathIsIgnoredWhenTheBaseItemIsThere() {
        // Commit 5 renamed A to B; commit 7 added a new A and changed B. The 6..8 compare still
        // carries prev_path A on B, but A is a live file at both ends.
        ApiChange changedB = new ApiChange(ApiChange.MODIFIED, new ApiChange.Entry("B", null, 33188),
                new ApiChange.Entry("B", "A", 33188));
        assertEquals(Arrays.asList("ADD A", "CHANGE B"),
                describe(ChangeMapper.edits(Arrays.asList(added("A"), changedB))));
    }

    @Test
    public void prevPathCountsWhenThereIsNoBaseItem() {
        ApiChange moved = new ApiChange(ApiChange.MODIFIED, null, new ApiChange.Entry("b.txt", "a.txt", 33188));
        assertEquals(Arrays.asList("REMOVE a.txt", "ADD b.txt"),
                describe(ChangeMapper.edits(Collections.singletonList(moved))));
    }

    @Test
    public void submodulesHaveNoFileToWriteOrRemove() {
        ApiChange submodule = new ApiChange(ApiChange.ADDED, null,
                new ApiChange.Entry("Plugins/Shared", null, ApiChange.MODE_SUBMODULE));
        ApiChange removed = new ApiChange(ApiChange.DELETED,
                new ApiChange.Entry("Plugins/Old", null, ApiChange.MODE_SUBMODULE), null);
        assertEquals(Collections.singletonList("ADD a.txt"),
                describe(ChangeMapper.edits(Arrays.asList(submodule, removed, added("a.txt")))));
    }

    @Test
    public void renameSwapsAndChainsRemoveBeforeTheyAdd() {
        assertEquals(Arrays.asList("REMOVE a.txt", "REMOVE b.txt", "ADD b.txt", "ADD a.txt"),
                describe(ChangeMapper.edits(Arrays.asList(renamed("a.txt", "b.txt"), renamed("b.txt", "a.txt")))));
        assertEquals(Arrays.asList("REMOVE a", "REMOVE b", "ADD b", "ADD c"),
                describe(ChangeMapper.edits(Arrays.asList(renamed("a", "b"), renamed("b", "c")))));
    }

    @Test
    public void foldersAreKnownByTheirModeAndLeftOutOfTheChangeList() {
        List<ApiChange> items = Arrays.asList(
                new ApiChange(ApiChange.MODIFIED, new ApiChange.Entry("Content/Maps", null, ApiChange.MODE_TREE),
                        new ApiChange.Entry("Content/Levels", "Content/Maps", ApiChange.MODE_TREE)),
                renamed("Content/Maps/L1.umap", "Content/Levels/L1.umap"),
                folder(ApiChange.ADDED, "Empty"));

        assertEquals(Arrays.asList("REMOVE folder Content/Maps", "REMOVE Content/Maps/L1.umap",
                "ADD folder Content/Levels", "ADD Content/Levels/L1.umap", "ADD folder Empty"),
                describe(ChangeMapper.edits(items)));
        List<VcsChange> changes = ChangeMapper.vcsChanges(items, "dv.commit.12", "dv.commit.9");
        assertEquals(2, changes.size());
        assertChange(changes.get(0), VcsChange.Type.REMOVED, "Content/Maps/L1.umap", "dv.commit.9", null);
        assertChange(changes.get(1), VcsChange.Type.ADDED, "Content/Levels/L1.umap", null, "dv.commit.12");
    }

    @Test
    public void aFolderReplacedByAFileKeepsTheFile() {
        // With modes, and without them (decided per side, as for dv show output).
        List<ApiChange> withModes = Arrays.asList(folder(ApiChange.DELETED, "dir"), deleted("dir/a.txt"), added("dir"));
        List<ApiChange> withoutModes = Arrays.asList(
                new ApiChange(ApiChange.DELETED, new ApiChange.Entry("dir", null, ApiChange.MODE_UNKNOWN), null),
                new ApiChange(ApiChange.DELETED, new ApiChange.Entry("dir/a.txt", null, ApiChange.MODE_UNKNOWN), null),
                new ApiChange(ApiChange.ADDED, null, new ApiChange.Entry("dir", null, ApiChange.MODE_UNKNOWN)));
        for (List<ApiChange> items : Arrays.asList(withModes, withoutModes)) {
            List<VcsChange> changes = ChangeMapper.vcsChanges(items, "dv.commit.2", "dv.commit.1");
            assertEquals(2, changes.size());
            assertChange(changes.get(0), VcsChange.Type.REMOVED, "dir/a.txt", "dv.commit.1", null);
            assertChange(changes.get(1), VcsChange.Type.ADDED, "dir", null, "dv.commit.2");
        }
    }

    @Test
    public void aFileThatBecomesAFolderIsRemoved() {
        ApiChange change = new ApiChange(ApiChange.MODIFIED, new ApiChange.Entry("x", null, 33188),
                new ApiChange.Entry("x", null, ApiChange.MODE_TREE));
        assertEquals(Arrays.asList("REMOVE x", "ADD folder x"), describe(ChangeMapper.edits(Collections.singletonList(change))));
    }

    @Test
    public void unsafePathsAreSkipped() {
        List<VcsChange> changes = ChangeMapper.vcsChanges(Arrays.asList(
                deleted("../.."), added("/etc/passwd"), added("ok/../../x"), added(".Diversion/config"),
                modified("ok/file.txt")), "dv.commit.12", "dv.commit.9");
        assertEquals(1, changes.size());
        assertEquals("ok/file.txt", changes.get(0).getRelativeFileName());
    }

    @Test
    public void aCommitWithoutFileChangesHasAnEmptyList() {
        assertTrue(ChangeMapper.vcsChanges(Collections.<ApiChange>emptyList(), "dv.commit.2", "dv.commit.1").isEmpty());
        assertTrue(ChangeMapper.vcsChanges(Collections.singletonList(new ApiChange(1, null, null)),
                "dv.commit.2", "dv.commit.1").isEmpty());
    }

    static List<String> describe(List<ChangeMapper.Edit> edits) {
        List<String> result = new ArrayList<>();
        for (ChangeMapper.Edit edit : edits) {
            result.add(edit.toString());
        }
        return result;
    }

    static void assertChange(VcsChange change, VcsChange.Type type, String path, String before, String after) {
        assertEquals(type, change.getType());
        assertEquals(path, change.getRelativeFileName());
        assertEquals(before, change.getBeforeChangeRevisionNumber());
        assertEquals(after, change.getAfterChangeRevisionNumber());
    }
}
