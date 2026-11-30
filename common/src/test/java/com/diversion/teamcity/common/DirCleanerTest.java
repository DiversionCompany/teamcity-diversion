package com.diversion.teamcity.common;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DirCleanerTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void deletesEverythingButNeverFollowsALink() throws Exception {
        assumeSymlinks();
        File outside = temp.newFolder("outside");
        File keep = new File(outside, "keep.txt");
        Files.write(keep.toPath(), new byte[]{1});
        File checkout = temp.newFolder("checkout");
        assertTrue(new File(checkout, "sub/deeper").mkdirs());
        Files.write(new File(checkout, "sub/deeper/a.txt").toPath(), new byte[]{1});
        File readOnly = new File(checkout, "sub/read-only.txt");
        Files.write(readOnly.toPath(), new byte[]{1});
        assertTrue(readOnly.setReadOnly());
        Files.createSymbolicLink(new File(checkout, "link").toPath(), outside.toPath());
        Files.createSymbolicLink(new File(checkout, "sub/filelink").toPath(), keep.toPath());

        DirCleaner.deleteContents(checkout.toPath());

        assertTrue(keep.exists());
        assertEquals(0, checkout.list().length);
    }

    @Test
    public void aLinkedCheckoutDirKeepsTheLinkAndLosesTheTargetsContents() throws Exception {
        assumeSymlinks();
        File target = temp.newFolder("target");
        Files.write(new File(target, "a.txt").toPath(), new byte[]{1});
        Path link = new File(temp.getRoot(), "checkout").toPath();
        Files.createSymbolicLink(link, target.toPath());

        DirCleaner.deleteContents(link);

        assertTrue(Files.isSymbolicLink(link));
        assertTrue(target.isDirectory());
        assertEquals(0, target.list().length);
    }

    @Test
    public void aJunctionIsDeletedAsAnEntryWithoutWalkingIt() throws Exception {
        // Java reports a Windows junction as a folder that is also "other". CI runs on Linux, so
        // the attributes are faked; an empty folder stands in for the junction entry.
        File root = temp.newFolder("checkout");
        File junction = new File(root, "junction");
        assertTrue(junction.mkdirs());
        DirCleaner.DeleteVisitor visitor = new DirCleaner.DeleteVisitor(root.toPath());

        assertEquals(FileVisitResult.SKIP_SUBTREE, visitor.preVisitDirectory(junction.toPath(), junctionAttributes()));
        assertFalse(junction.exists());
        assertEquals(FileVisitResult.CONTINUE, visitor.preVisitDirectory(root.toPath(), junctionAttributes()));
        assertTrue(root.exists());
    }

    @Test
    public void aLinkThatFailsToOpenIsDeletedAndOtherFailuresStop() throws Exception {
        // On Windows a junction whose target is gone reaches visitFileFailed; a broken symlink
        // stands in for it here.
        assumeSymlinks();
        File root = temp.newFolder("checkout2");
        Path broken = new File(root, "broken").toPath();
        Files.createSymbolicLink(broken, new File(root, "gone").toPath());
        DirCleaner.DeleteVisitor visitor = new DirCleaner.DeleteVisitor(root.toPath());

        assertEquals(FileVisitResult.CONTINUE, visitor.visitFileFailed(broken, new IOException("cannot open")));
        assertFalse(Files.exists(broken, LinkOption.NOFOLLOW_LINKS));

        File locked = new File(root, "locked.txt");
        Files.write(locked.toPath(), new byte[]{1});
        try {
            visitor.visitFileFailed(locked.toPath(), new IOException("in use"));
            fail("expected the failure to be passed on");
        } catch (IOException e) {
            assertEquals("in use", e.getMessage());
        }
        assertTrue(locked.exists());
    }

    @Test
    public void deleteRemovesTheDirButNotWhatItsLinksPointTo() throws Exception {
        assumeSymlinks();
        File outside = temp.newFolder("outside");
        File keep = new File(outside, "keep.txt");
        Files.write(keep.toPath(), new byte[]{1});
        File dir = temp.newFolder("cache");
        Files.write(new File(dir, "a.txt").toPath(), new byte[]{1});
        Files.createSymbolicLink(new File(dir, "link").toPath(), outside.toPath());

        DirCleaner.delete(dir.toPath());

        assertFalse(dir.exists());
        assertTrue(keep.exists());
    }

    @Test
    public void aMissingDirIsFine() throws Exception {
        DirCleaner.deleteContents(new File(temp.getRoot(), "missing").toPath());
    }

    static void assumeSymlinks() {
        Assume.assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"));
    }

    static BasicFileAttributes junctionAttributes() {
        return new BasicFileAttributes() {
            public FileTime lastModifiedTime() { return FileTime.fromMillis(0); }
            public FileTime lastAccessTime() { return FileTime.fromMillis(0); }
            public FileTime creationTime() { return FileTime.fromMillis(0); }
            public boolean isRegularFile() { return false; }
            public boolean isDirectory() { return true; }
            public boolean isSymbolicLink() { return false; }
            public boolean isOther() { return true; }
            public long size() { return 0; }
            public Object fileKey() { return null; }
        };
    }
}
