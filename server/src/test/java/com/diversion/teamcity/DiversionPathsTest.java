package com.diversion.teamcity;

import jetbrains.buildServer.vcs.VcsException;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DiversionPathsTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void windowsNamesForTheDiversionFolderAreUnsafe() {
        assertFalse(DiversionPaths.isSafeRelativePath(".DIVERSION./config"));
        assertFalse(DiversionPaths.isSafeRelativePath("a/.diversion /config"));
        assertFalse(DiversionPaths.isSafeRelativePath("DIVERS~1/config"));
        assertFalse(DiversionPaths.isSafeRelativePath("a/divers~2/config"));
        assertTrue(DiversionPaths.isSafeRelativePath("diversion/config"));
        assertTrue(DiversionPaths.isSafeRelativePath("a/my.diversion.txt"));
    }

    @Test
    public void aPathThatIsNotValidOnThisMachineIsNotRead() throws Exception {
        File work = temp.newFolder("work-invalid");
        assertFalse(DiversionPaths.isReadableInside(work, new File(work, "a\0b"), "a\0b"));
    }

    @Test
    public void safePathsStayInsideAndOutOfDiversionFolders() {
        assertTrue(DiversionPaths.isSafeRelativePath("Source/Main.cpp"));
        assertTrue(DiversionPaths.isSafeRelativePath("a/.diversionx/b"));
        assertFalse(DiversionPaths.isSafeRelativePath(""));
        assertFalse(DiversionPaths.isSafeRelativePath("/etc/passwd"));
        assertFalse(DiversionPaths.isSafeRelativePath("\\server\\share"));
        assertFalse(DiversionPaths.isSafeRelativePath("C:/Windows"));
        assertFalse(DiversionPaths.isSafeRelativePath("ok/../../x"));
        assertFalse(DiversionPaths.isSafeRelativePath("a//b"));
        assertFalse(DiversionPaths.isSafeRelativePath("./a"));
        assertFalse(DiversionPaths.isSafeRelativePath(".diversion/config"));
        assertFalse(DiversionPaths.isSafeRelativePath("sub/.DIVERSION/config"));
        assertFalse(DiversionPaths.isSafeRelativePath("a\0b"));
    }

    @Test
    public void windowsSpellingsOfTheDiversionFolderAreUnsafe() {
        assertFalse(DiversionPaths.isSafeRelativePath("DIVERS~1./config"));
        assertFalse(DiversionPaths.isSafeRelativePath("a/divers~2 . /config"));
        assertFalse(DiversionPaths.isSafeRelativePath(".diversion::$INDEX_ALLOCATION/config"));
        assertFalse(DiversionPaths.isSafeRelativePath("a/.DIVERSION:stream"));
        assertTrue(DiversionPaths.isSafeRelativePath("a/diversion-notes.txt"));
    }

    @Test
    public void anIoErrorFailsThePatchInsteadOfDroppingTheFile() throws Exception {
        Assume.assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"));
        Assume.assumeFalse("root".equals(System.getProperty("user.name")));
        File work = temp.newFolder("work");
        File locked = new File(work, "locked");
        assertTrue(locked.mkdirs());
        Files.write(new File(locked, "file.txt").toPath(), new byte[]{1});
        assertTrue(locked.setExecutable(false, false));
        try {
            DiversionPaths.isReadableInside(work, new File(locked, "file.txt"), "locked/file.txt");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Could not read"));
        } finally {
            assertTrue(locked.setExecutable(true, false));
        }
    }

    @Test
    public void commitNumberParsesOnlyCommitIds() throws Exception {
        assertEquals(7L, DiversionPaths.commitNumber("dv.commit.7"));
        assertEquals(12345678901L, DiversionPaths.commitNumber("dv.commit.12345678901"));
        try {
            DiversionPaths.commitNumber("dv.branch.1");
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("dv.branch.1"));
        }
    }

    @Test
    public void readingIsRefusedThroughASymbolicLinkedFolder() throws Exception {
        Assume.assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"));
        File outside = temp.newFolder("outside");
        Files.write(new File(outside, "passwd").toPath(), new byte[]{1});
        File work = temp.newFolder("work");
        assertTrue(new File(work, "real").mkdirs());
        Files.write(new File(work, "real/file.txt").toPath(), new byte[]{1});
        Files.createSymbolicLink(new File(work, "linkdir").toPath(), outside.toPath());

        assertTrue(DiversionPaths.isReadableInside(work, new File(work, "real/file.txt"), "real/file.txt"));
        assertFalse(DiversionPaths.isReadableInside(work, new File(work, "linkdir/passwd"), "linkdir/passwd"));
        assertFalse(DiversionPaths.isReadableInside(work, new File(work, "linkdir"), "linkdir"));
        assertTrue(DiversionPaths.isReadableInside(work, new File(work, "missing.txt"), "missing.txt"));
    }

    @Test
    public void readingIsRefusedThroughALinkThatPointsInsideTheDir() throws Exception {
        Assume.assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"));
        File work = temp.newFolder("work");
        assertTrue(new File(work, ".diversion").mkdirs());
        Files.write(new File(work, ".diversion/credentials").toPath(), new byte[]{1});
        assertTrue(new File(work, "real").mkdirs());
        Files.write(new File(work, "real/file.txt").toPath(), new byte[]{1});
        Files.createSymbolicLink(new File(work, "toconfig").toPath(), new File(work, ".diversion").toPath());
        Files.createSymbolicLink(new File(work, "tosibling").toPath(), new File(work, "real").toPath());
        Files.createSymbolicLink(new File(work, "toself").toPath(), work.toPath());

        assertFalse(DiversionPaths.isReadableInside(work, new File(work, "toconfig/credentials"), "toconfig/credentials"));
        assertFalse(DiversionPaths.isReadableInside(work, new File(work, "tosibling/file.txt"), "tosibling/file.txt"));
        assertFalse(DiversionPaths.isReadableInside(work, new File(work, "toself/real/file.txt"), "toself/real/file.txt"));
        assertFalse(DiversionPaths.isReadableInside(work, new File(work, "../escape"), "../escape"));
    }
}
