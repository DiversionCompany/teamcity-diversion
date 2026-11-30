package com.diversion.teamcity;

import jetbrains.buildServer.vcs.CheckoutRules;
import jetbrains.buildServer.vcs.impl.VcsRootImpl;
import jetbrains.buildServer.vcs.patches.PatchBuilder;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class DiversionVcsSupportPatchTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void fullPatchSkipsSymbolicLinksAndTheWorkspaceMarker() throws Exception {
        File outside = temp.newFolder("outside");
        write(new File(outside, "secret.txt"));
        File work = temp.newFolder("work");
        write(new File(work, "a.txt"));
        write(new File(work, "sub/b.txt"));
        write(new File(work, ".diversion/config"));
        write(new File(work, "sub/.DIVERSION/config"));
        Files.createSymbolicLink(new File(work, "link.txt").toPath(), new File(outside, "secret.txt").toPath());
        Files.createSymbolicLink(new File(work, "linkdir").toPath(), outside.toPath());

        FakeDvVcsSupport vcs = new FakeDvVcsSupport();
        RecordingPatchBuilder builder = new RecordingPatchBuilder();
        vcs.buildPatch(root(work), null, "dv.commit.5", builder, CheckoutRules.DEFAULT);

        Collections.sort(builder.calls);
        assertEquals(Arrays.asList("create a.txt mode=null", "create sub/b.txt mode=null"), builder.calls);
        assertEquals(Collections.singletonList("dv.commit.5"), vcs.executor.checkouts);
    }

    @Test
    public void readingIsRefusedThroughASymbolicLinkedFolder() throws Exception {
        File outside = temp.newFolder("outside2");
        write(new File(outside, "passwd"));
        File work = temp.newFolder("work2");
        write(new File(work, "real/file.txt"));
        Files.createSymbolicLink(new File(work, "linkdir").toPath(), outside.toPath());

        assertEquals(true, DiversionVcsSupport.isReadableInside(work, new File(work, "real/file.txt"), "real/file.txt"));
        assertEquals(false, DiversionVcsSupport.isReadableInside(work, new File(work, "linkdir/passwd"), "linkdir/passwd"));
        assertEquals(false, DiversionVcsSupport.isReadableInside(work, new File(work, "linkdir"), "linkdir"));
        assertEquals(true, DiversionVcsSupport.isReadableInside(work, new File(work, "missing.txt"), "missing.txt"));
    }

    @Test
    public void readingIsRefusedThroughALinkThatPointsInsideTheDir() throws Exception {
        File work = temp.newFolder("work3");
        write(new File(work, ".diversion/credentials"));
        write(new File(work, "real/file.txt"));
        Files.createSymbolicLink(new File(work, "toconfig").toPath(), new File(work, ".diversion").toPath());
        Files.createSymbolicLink(new File(work, "toself").toPath(), work.toPath());

        assertEquals(false, DiversionVcsSupport.isReadableInside(work, new File(work, "toconfig/credentials"), "toconfig/credentials"));
        assertEquals(false, DiversionVcsSupport.isReadableInside(work, new File(work, "toself/real/file.txt"), "toself/real/file.txt"));
        assertEquals(false, DiversionVcsSupport.isReadableInside(work, new File(work, "../escape"), "../escape"));
    }

    @Test
    public void incrementalPatchRemovesBeforeAddingAndSkipsSymbolicLinks() throws Exception {
        File work = temp.newFolder("work");
        write(new File(work, "a.txt"));
        write(new File(work, "b.txt"));
        write(new File(work, "c.txt"));
        File outside = temp.newFolder("outside-incremental");
        write(new File(outside, "secret.txt"));
        Files.createSymbolicLink(new File(work, "link.txt").toPath(), new File(outside, "secret.txt").toPath());

        FakeDvVcsSupport vcs = new FakeDvVcsSupport();
        vcs.executor.branchHead = "dv.commit.7";
        vcs.executor.logOutput = log(7, 6, 5, 4);
        vcs.executor.showOutput.put("dv.commit.5", "R\ta.txt -> b.txt\nR\tb.txt -> a.txt\nA\tlink.txt");
        vcs.executor.showOutput.put("dv.commit.6", "No changes detected");
        vcs.executor.showOutput.put("dv.commit.7", "M\tc.txt");
        RecordingPatchBuilder builder = new RecordingPatchBuilder();

        vcs.buildPatch(root(work), "dv.commit.4", "dv.commit.7", builder, CheckoutRules.DEFAULT);

        assertEquals(Arrays.asList("delete a.txt", "delete b.txt", "create b.txt mode=null",
                "create a.txt mode=null", "change c.txt mode=null"), builder.calls);
        // The commit without file changes needs no checkout.
        assertEquals(Arrays.asList(DiversionSettings.DEFAULT_BRANCH_NAME, "dv.commit.5", "dv.commit.7"),
                vcs.executor.checkouts);
    }

    private static VcsRootImpl root(File work) {
        VcsRootImpl root = new VcsRootImpl(1, "diversion");
        root.addProperty(DiversionSettings.WORKING_DIRECTORY, work.getAbsolutePath());
        return root;
    }

    private static String log(int... commits) {
        StringBuilder log = new StringBuilder();
        for (int commit : commits) {
            log.append("commit dv.commit.").append(commit).append(" (dv.branch.1)\n")
               .append("Author: Dev <dev@example.com>\n")
               .append("Date:   11-29-2026 10:00:00\n\n")
               .append("\tcommit ").append(commit).append("\n\n");
        }
        return log.toString();
    }

    private static void write(File file) throws IOException {
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), file.getName().getBytes(StandardCharsets.UTF_8));
    }

    private static final class RecordingPatchBuilder implements PatchBuilder {
        final List<String> calls = new ArrayList<>();

        private static String path(File file) {
            return file.getPath().replace('\\', '/');
        }

        @Override
        public void deleteFile(File file, boolean b) {
            calls.add("delete " + path(file));
        }

        @Override
        public void deleteDirectory(File file, boolean b) {
            calls.add("delete dir " + path(file));
        }

        @Override
        public void createDirectory(File file) {
            calls.add("create dir " + path(file));
        }

        @Override
        public void renameFile(File from, File to, boolean b) {
            calls.add("rename " + path(from) + " " + path(to));
        }

        @Override
        public void renameDirectory(File from, File to, boolean b) {
            calls.add("rename dir " + path(from) + " " + path(to));
        }

        @Override
        public void setWorkingDirectory(File file, boolean b) {
        }

        @Override
        public void setLastModified(File file, long l) {
        }

        @Override
        public void changeOrCreateTextFile(File file, String mode, InputStream in, long length, byte[] lineSeparator) {
            calls.add("change text " + path(file) + " mode=" + mode);
        }

        @Override
        public void changeOrCreateBinaryFile(File file, String mode, InputStream in, long length) {
            calls.add("change " + path(file) + " mode=" + mode);
        }

        @Override
        public void createBinaryFile(File file, String mode, InputStream in, long length) {
            calls.add("create " + path(file) + " mode=" + mode);
        }

        @Override
        public void createTextFile(File file, String mode, InputStream in, long length, byte[] lineSeparator) {
            calls.add("create text " + path(file) + " mode=" + mode);
        }
    }
}
