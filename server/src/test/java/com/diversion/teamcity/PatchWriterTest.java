package com.diversion.teamcity;

import jetbrains.buildServer.vcs.CheckoutRules;
import jetbrains.buildServer.vcs.VcsException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

import static com.diversion.teamcity.FakeApi.added;
import static com.diversion.teamcity.FakeApi.deleted;
import static com.diversion.teamcity.FakeApi.folder;
import static com.diversion.teamcity.FakeApi.modified;
import static com.diversion.teamcity.FakeApi.renamed;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class PatchWriterTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void fullPatchSkipsSymbolicLinksAndDiversionFolders() throws Exception {
        TestOs.assumeSymlinks();
        File outside = temp.newFolder("outside");
        write(new File(outside, "secret.txt"));
        File dir = temp.newFolder("download");
        write(new File(dir, "a.txt"));
        write(new File(dir, "sub/b.txt"));
        write(new File(dir, ".diversion/config"));
        write(new File(dir, "sub/.DIVERSION/config"));
        assertTrue(new File(dir, "empty").mkdirs());
        Files.createSymbolicLink(new File(dir, "link.txt").toPath(), new File(outside, "secret.txt").toPath());
        Files.createSymbolicLink(new File(dir, "linkdir").toPath(), outside.toPath());

        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, CheckoutRules.DEFAULT, dir).writeAll(false);

        Collections.sort(builder.calls);
        assertEquals(Arrays.asList("create a.txt mode=null = a.txt", "create dir empty",
                "create sub/b.txt mode=null = b.txt"), builder.calls);
    }

    @Test
    public void fullPatchFollowsTheCheckoutRules() throws Exception {
        File dir = temp.newFolder("download");
        write(new File(dir, "Source/Main.cpp"));
        write(new File(dir, "Source/Generated/x.cpp"));
        write(new File(dir, "Docs/readme.md"));

        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, new CheckoutRules("+:Source=>src\n-:Source/Generated"), dir).writeAll(false);

        assertEquals(Collections.singletonList("create src/Main.cpp mode=null = Main.cpp"), builder.calls);
    }

    @Test
    public void editsRemoveBeforeTheyWriteAndSkipSymbolicLinks() throws Exception {
        TestOs.assumeSymlinks();
        File dir = temp.newFolder("download");
        write(new File(dir, "a.txt"));
        write(new File(dir, "b.txt"));
        write(new File(dir, "c.txt"));
        Files.createSymbolicLink(new File(dir, "link.txt").toPath(), new File("/etc/hosts").toPath());

        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, CheckoutRules.DEFAULT, dir).writeEdits(ChangeMapper.edits(Arrays.asList(
                renamed("a.txt", "b.txt"), renamed("b.txt", "a.txt"), added("link.txt"), modified("c.txt"))));

        assertEquals(Arrays.asList("delete a.txt", "delete b.txt", "change b.txt mode=null = b.txt",
                "change a.txt mode=null = a.txt", "change c.txt mode=null = c.txt"), builder.calls);
    }

    @Test
    public void editsDeleteFoldersAndCreateEmptyOnes() throws Exception {
        File dir = temp.newFolder("download");
        assertTrue(new File(dir, "New").mkdirs());

        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, CheckoutRules.DEFAULT, dir).writeEdits(ChangeMapper.edits(Arrays.asList(
                folder(ApiChange.DELETED, "Old"), deleted("Old/a.txt"), folder(ApiChange.ADDED, "New"))));

        assertEquals(Arrays.asList("delete dir Old", "delete Old/a.txt", "create dir New"), builder.calls);
    }

    @Test
    public void editsFollowTheCheckoutRules() throws Exception {
        File dir = temp.newFolder("download");
        write(new File(dir, "Source/a.cpp"));
        write(new File(dir, "Docs/b.md"));

        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, new CheckoutRules("+:Source=>src"), dir).writeEdits(ChangeMapper.edits(Arrays.asList(
                modified("Source/a.cpp"), modified("Docs/b.md"), deleted("Docs/c.md"), deleted("Source/d.cpp"))));

        assertEquals(Arrays.asList("delete src/d.cpp", "change src/a.cpp mode=null = a.cpp"), builder.calls);
    }

    @Test
    public void aFileMissingFromTheDownloadFailsThePatch() throws Exception {
        File dir = temp.newFolder("download");
        try {
            new PatchWriter(new RecordingPatchBuilder(), CheckoutRules.DEFAULT, dir)
                    .writeEdits(ChangeMapper.edits(Collections.singletonList(added("gone.txt"))));
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("gone.txt"));
        }
    }

    @Test
    public void editsDoNotReadThroughASymbolicLinkedFolder() throws Exception {
        TestOs.assumeSymlinks();
        File outside = temp.newFolder("outside");
        write(new File(outside, "passwd"));
        File dir = temp.newFolder("download");
        Files.createSymbolicLink(new File(dir, "linkdir").toPath(), outside.toPath());

        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, CheckoutRules.DEFAULT, dir)
                .writeEdits(ChangeMapper.edits(Collections.singletonList(added("linkdir/passwd"))));

        assertTrue(builder.calls.isEmpty());
    }

    @Test
    public void editsDoNotReadThroughALinkToTheDiversionFolder() throws Exception {
        TestOs.assumeSymlinks();
        File dir = temp.newFolder("download");
        write(new File(dir, ".diversion/credentials"));
        Files.createSymbolicLink(new File(dir, "linkdir").toPath(), new File(dir, ".diversion").toPath());

        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, CheckoutRules.DEFAULT, dir)
                .writeEdits(ChangeMapper.edits(Collections.singletonList(added("linkdir/credentials"))));

        assertTrue(builder.calls.isEmpty());
    }

    @Test
    public void fullPatchSkipsAJunction() throws Exception {
        // Java reports a Windows junction as a folder that is also "other"; faked so this runs on every OS.
        File dir = temp.newFolder("download");
        File junction = new File(dir, "junction");
        write(new File(junction, "secret.txt"));
        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        java.nio.file.attribute.BasicFileAttributes other = new java.nio.file.attribute.BasicFileAttributes() {
            public java.nio.file.attribute.FileTime lastModifiedTime() { return null; }
            public java.nio.file.attribute.FileTime lastAccessTime() { return null; }
            public java.nio.file.attribute.FileTime creationTime() { return null; }
            public boolean isRegularFile() { return false; }
            public boolean isDirectory() { return true; }
            public boolean isSymbolicLink() { return false; }
            public boolean isOther() { return true; }
            public long size() { return 0; }
            public Object fileKey() { return null; }
        };

        java.nio.file.FileVisitResult result = new PatchWriter(builder, CheckoutRules.DEFAULT, dir)
                .fullPatchVisitor(dir.toPath(), false).preVisitDirectory(junction.toPath(), other);

        assertEquals(java.nio.file.FileVisitResult.SKIP_SUBTREE, result);
        assertTrue(builder.calls.isEmpty());
    }

    @Test
    public void fullPatchSkipsRealWindowsJunctions() throws Exception {
        TestOs.assumeWindows();
        File outside = temp.newFolder("outside");
        write(new File(outside, "secret.txt"));
        File dir = temp.newFolder("download");
        write(new File(dir, "a.txt"));
        write(new File(dir, ".diversion/credentials"));
        TestOs.junction(new File(dir, "junction").toPath(), outside.toPath());
        TestOs.junction(new File(dir, "toconfig").toPath(), new File(dir, ".diversion").toPath());

        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, CheckoutRules.DEFAULT, dir).writeAll(false);

        assertEquals(Collections.singletonList("create a.txt mode=null = a.txt"), builder.calls);
    }

    @Test
    public void editsDoNotReadThroughARealWindowsJunction() throws Exception {
        TestOs.assumeWindows();
        File outside = temp.newFolder("outside");
        write(new File(outside, "secret.txt"));
        File dir = temp.newFolder("download");
        TestOs.junction(new File(dir, "junction").toPath(), outside.toPath());

        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, CheckoutRules.DEFAULT, dir)
                .writeEdits(ChangeMapper.edits(Collections.singletonList(added("junction/secret.txt"))));

        assertTrue(builder.calls.isEmpty());
    }

    @Test
    public void aRuleToTheCheckoutRootNeverTouchesTheRootItself() throws Exception {
        File dir = temp.newFolder("download");
        write(new File(dir, "Source/a.cpp"));

        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, new CheckoutRules("+:Source=>."), dir).writeEdits(ChangeMapper.edits(Arrays.asList(
                folder(ApiChange.DELETED, "Source"), folder(ApiChange.ADDED, "Source"), modified("Source/a.cpp"))));

        assertEquals(Collections.singletonList("change a.cpp mode=null = a.cpp"), builder.calls);
    }

    @Test
    public void removeMissingRemovesOnlyPathsTheDirLacks() throws Exception {
        File dir = temp.newFolder("download");
        write(new File(dir, "kept.txt"));

        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, CheckoutRules.DEFAULT, dir).removeMissing(ChangeMapper.edits(Arrays.asList(
                modified("kept.txt"), modified("newer-only.txt"), deleted("gone.txt"))));

        assertEquals(Arrays.asList("delete gone.txt", "delete newer-only.txt"), builder.calls);
    }

    @Test
    public void removeMissingAlsoRemovesAnEntryWhoseTypeChanges() throws Exception {
        File dir = temp.newFolder("download");
        write(new File(dir, "was-folder"));
        assertTrue(new File(dir, "was-file").mkdirs());
        ApiChange folderToFile = new ApiChange(ApiChange.MODIFIED, new ApiChange.Entry("was-folder", null, ApiChange.MODE_TREE),
                new ApiChange.Entry("was-folder", null, 33188));
        ApiChange fileToFolder = new ApiChange(ApiChange.MODIFIED, new ApiChange.Entry("was-file", null, 33188),
                new ApiChange.Entry("was-file", null, ApiChange.MODE_TREE));

        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, CheckoutRules.DEFAULT, dir)
                .removeMissing(ChangeMapper.edits(Arrays.asList(folderToFile, fileToFolder)));

        assertEquals(Arrays.asList("delete dir was-folder", "delete was-file"), builder.calls);
    }

    @Test
    public void removeMissingSkipsAPathThatIsNotValidHere() throws Exception {
        File dir = temp.newFolder("download");
        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        new PatchWriter(builder, CheckoutRules.DEFAULT, dir).removeMissing(Arrays.asList(
                new ChangeMapper.Edit(ChangeMapper.Kind.REMOVE, "bad\0name", 33188),
                new ChangeMapper.Edit(ChangeMapper.Kind.REMOVE, "gone.txt", 33188)));
        assertEquals(Collections.singletonList("delete gone.txt"), builder.calls);
    }

    static void write(File file) throws IOException {
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), file.getName().getBytes(StandardCharsets.UTF_8));
    }
}
