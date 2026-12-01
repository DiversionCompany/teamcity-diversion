package com.diversion.teamcity;

import jetbrains.buildServer.vcs.VcsException;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Scanner;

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
        assertFalse(DiversionPaths.isSafeRelativePath("DI58E0~1/config"));
        assertFalse(DiversionPaths.isSafeRelativePath("a/di0f3c~2/config"));
        assertFalse(DiversionPaths.isSafeRelativePath("DI58E~10/config"));
        assertFalse(DiversionPaths.isSafeRelativePath("DIVER~10/config"));
        assertFalse(DiversionPaths.isSafeRelativePath("D~100000/config"));
        assertTrue(DiversionPaths.isSafeRelativePath("DIG8E0~1/config"));
        assertTrue(DiversionPaths.isSafeRelativePath("DIVERSI~1/config"));
        assertTrue(DiversionPaths.isSafeRelativePath("div~1/config"));
        assertTrue(DiversionPaths.isSafeRelativePath("d~1/config"));
        assertFalse(DiversionPaths.isSafeRelativePath(".diversion::$INDEX_ALLOCATION/config"));
        assertFalse(DiversionPaths.isSafeRelativePath("a/.DIVERSION:stream"));
        assertTrue(DiversionPaths.isSafeRelativePath("a/diversion-notes.txt"));
    }

    @Test
    public void anIoErrorFailsThePatchInsteadOfDroppingTheFile() throws Exception {
        // Windows has no execute bit on folders to take away.
        Assume.assumeFalse(TestOs.WINDOWS);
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
        TestOs.assumeSymlinks();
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
        TestOs.assumeSymlinks();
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

    @Test
    public void readingIsRefusedThroughARealWindowsJunction() throws Exception {
        TestOs.assumeWindows();
        File outside = temp.newFolder("outside");
        Files.write(new File(outside, "passwd").toPath(), new byte[]{1});
        File work = temp.newFolder("work");
        TestOs.junction(new File(work, "junction").toPath(), outside.toPath());

        assertFalse(DiversionPaths.isReadableInside(work, new File(work, "junction/passwd"), "junction/passwd"));
        assertFalse(DiversionPaths.isReadableInside(work, new File(work, "junction"), "junction"));
    }

    @Test
    public void everyNameThatReachesTheDiversionFolderOnWindowsIsUnsafe() throws Exception {
        TestOs.assumeWindows();
        File work = temp.newFolder("names");
        File config = new File(work, ".diversion/config");
        assertTrue(config.getParentFile().mkdirs());
        Files.write(config.toPath(), "secret".getBytes(StandardCharsets.UTF_8));
        List<String> names = new ArrayList<>(Arrays.asList(".DIVERSION", ".diversion.", ".diversion..",
                ".diversion ", ".diversion. .", ".diversion::$INDEX_ALLOCATION", ".diversion:$I30:$INDEX_ALLOCATION",
                ".diversion::$DATA", ".diversion:", "DIVERS~1", "divers~1", "DIVERS~1."));
        String shortName = shortName(new File(work, ".diversion"));
        names.add(shortName);

        List<String> reaching = new ArrayList<>();
        for (String name : names) {
            if (reaches(work, name)) {
                reaching.add(name);
                assertFalse(name + " reaches the .diversion folder", DiversionPaths.isSafeRelativePath(name + "/config"));
            }
        }
        assertTrue(String.valueOf(reaching), reaching.containsAll(Arrays.asList(
                ".DIVERSION", ".diversion.", ".diversion::$INDEX_ALLOCATION")));
    }

    @Test
    public void aHashedShortNameOfTheDiversionFolderIsUnsafe() throws Exception {
        TestOs.assumeWindows();
        File work = temp.newFolder("hashed");
        // After 4 short names "DIVERS~n", Windows makes the next short name from a hash of the long name.
        for (String name : Arrays.asList("diversion-a", "diversion-b", "diversion-c", "diversion-d", "diversion-e")) {
            assertTrue(new File(work, name).mkdirs());
        }
        File folder = new File(work, ".diversion");
        assertTrue(folder.mkdirs());
        Files.write(new File(folder, "config").toPath(), "secret".getBytes(StandardCharsets.UTF_8));
        String shortName = shortName(folder);
        Assume.assumeFalse("8.3 short names are off on this volume", shortName.equals(".diversion"));

        assertTrue(shortName, reaches(work, shortName));
        assertFalse(shortName, DiversionPaths.isSafeRelativePath(shortName + "/config"));
    }

    /** The 8.3 short name of the entry, or its long name when the volume makes no short names. */
    private static String shortName(File entry) throws Exception {
        // PowerShell, not "for %I in (...)": cmd cannot parse that when the path has a space.
        String path = entry.getAbsolutePath().replace("'", "''");
        Process process = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command",
                "(New-Object -ComObject Scripting.FileSystemObject).GetFolder('" + path + "').ShortName")
                .redirectErrorStream(true).start();
        process.getOutputStream().close();
        String output;
        try (Scanner scanner = new Scanner(process.getInputStream(), "UTF-8").useDelimiter("\\A")) {
            output = scanner.hasNext() ? scanner.next().trim() : "";
        }
        assertEquals("short name of " + entry + ": " + output, 0, process.waitFor());
        return output;
    }

    /** True when the name opens the ".diversion" folder through java.io or through cmd.exe. */
    private static boolean reaches(File work, String name) throws Exception {
        try (FileInputStream in = new FileInputStream(new File(work, name + "\\config"))) {
            return true;
        } catch (IOException e) {
            // Java refuses some names that Windows itself accepts.
        }
        return TestOs.runCmd("type", work.getAbsolutePath() + "\\" + name + "\\config").trim().equals("secret");
    }
}
