package com.diversion.teamcity;

import com.diversion.teamcity.common.FileLinks;
import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.vcs.CheckoutRules;
import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.patches.PatchBuilder;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes server-side checkout patches from a dir that dv downloaded the target commit into. Paths
 * go through the checkout rules; symbolic links and ".diversion" folders never go into a patch.
 */
final class PatchWriter {

    private static final Logger LOG = Logger.getInstance(PatchWriter.class.getName());

    private final PatchBuilder builder;
    private final CheckoutRules rules;
    private final File dir;

    PatchWriter(@NotNull PatchBuilder builder, @NotNull CheckoutRules rules, @NotNull File dir) {
        this.builder = builder;
        this.rules = rules;
        this.dir = dir;
    }

    /** Every file in the dir, for a checkout into an empty dir. */
    void writeAll() throws VcsException {
        Path root = dir.toPath();
        try {
            Files.walkFileTree(root, fullPatchVisitor(root));
        } catch (IOException e) {
            throw new VcsException("Could not build the patch from " + dir + ": " + e.getMessage(), e);
        }
    }

    @NotNull
    SimpleFileVisitor<Path> fullPatchVisitor(@NotNull Path root) {
        return new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attrs) throws IOException {
                if (folder.equals(root)) {
                    return FileVisitResult.CONTINUE;
                }
                String path = relative(root, folder);
                if (FileLinks.isLink(attrs)) {
                    LOG.warn("Diversion: skipping " + path + ", which is a link or a junction");
                    return FileVisitResult.SKIP_SUBTREE;
                }
                if (!DiversionPaths.isSafeRelativePath(path)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                String target = rules.map(path);
                if (target != null && isEmpty(folder)) {
                    builder.createDirectory(new File(target));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                // The walk does not follow links, so a link shows here as a file that is not regular.
                if (!attrs.isRegularFile()) {
                    LOG.warn("Diversion: skipping " + relative(root, file) + ", which is not a regular file");
                    return FileVisitResult.CONTINUE;
                }
                String path = relative(root, file);
                String target = DiversionPaths.isSafeRelativePath(path) ? rules.map(path) : null;
                if (target != null) {
                    try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                        // No file mode: TeamCity would read the path as a mode.
                        builder.createBinaryFile(new File(target), null, in, attrs.size());
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        };
    }

    /**
     * Applies edits from a compare of the agent's commit to the target commit. The caller gives
     * removals first, so a file that a rename swap adds back is not deleted after it is written.
     */
    void writeEdits(@NotNull List<ChangeMapper.Edit> edits) throws VcsException {
        List<ChangeMapper.Edit> writes = new ArrayList<>();
        for (ChangeMapper.Edit edit : edits) {
            if (edit.kind == ChangeMapper.Kind.REMOVE) {
                remove(edit);
            } else {
                writes.add(edit);
            }
        }
        for (ChangeMapper.Edit edit : writes) {
            write(edit);
        }
    }

    private void remove(@NotNull ChangeMapper.Edit edit) throws VcsException {
        String target = rules.map(edit.path);
        if (target == null) {
            return;
        }
        try {
            if (edit.folder) {
                builder.deleteDirectory(new File(target), true);
            } else {
                builder.deleteFile(new File(target), true);
            }
        } catch (IOException e) {
            throw new VcsException("Could not add the removal of " + edit.path + " to the patch: " + e.getMessage(), e);
        }
    }

    private void write(@NotNull ChangeMapper.Edit edit) throws VcsException {
        String target = rules.map(edit.path);
        if (target == null) {
            return;
        }
        File file = new File(dir, edit.path);
        try {
            if (edit.folder) {
                builder.createDirectory(new File(target));
                return;
            }
            if (!DiversionPaths.isReadableInside(dir, file, edit.path)) {
                return;
            }
            Path path = file.toPath();
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                // The compare and the download disagree; a patch without the file would break the build.
                throw new VcsException("The file " + edit.path + " is missing from the downloaded commit in " + dir
                        + ". Try the build again.");
            }
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                LOG.warn("Diversion: skipping " + edit.path + ", which is not a regular file");
                return;
            }
            try (InputStream in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                builder.changeOrCreateBinaryFile(new File(target), null, in, Files.size(path));
            }
        } catch (IOException e) {
            throw new VcsException("Could not add " + edit.path + " to the patch: " + e.getMessage(), e);
        }
    }

    @NotNull
    private static String relative(@NotNull Path root, @NotNull Path path) {
        return root.relativize(path).toString().replace(File.separatorChar, '/');
    }

    private static boolean isEmpty(@NotNull Path folder) throws IOException {
        try (java.nio.file.DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
            return !entries.iterator().hasNext();
        }
    }
}
