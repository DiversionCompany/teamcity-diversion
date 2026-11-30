package com.diversion.teamcity.agent;

import com.diversion.teamcity.common.FileLinks;
import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;

/** Empties a checkout dir for a clean checkout, without ever deleting files outside it. */
final class DirCleaner {

    private DirCleaner() {
    }

    /**
     * Deletes everything in the dir. A link or junction inside it is deleted as an entry; what it
     * points to stays. When the dir itself is a link, its target's contents are deleted and the
     * link stays, because the link is how the agent was set up.
     */
    static void deleteContents(@NotNull Path dir) throws VcsException {
        try {
            if (!Files.isDirectory(dir)) {
                return;
            }
            Path root = FileLinks.isLink(dir) ? dir.toRealPath() : dir;
            Files.walkFileTree(root, new DeleteVisitor(root));
        } catch (IOException e) {
            throw new VcsException("Could not delete the checkout dir " + dir + " for a clean checkout. Another"
                    + " process may hold a file in it open: " + e.getMessage(), e);
        }
    }

    static final class DeleteVisitor extends SimpleFileVisitor<Path> {
        private final Path root;

        DeleteVisitor(@NotNull Path root) {
            this.root = root;
        }

        @Override
        public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attrs) throws IOException {
            if (!folder.equals(root) && FileLinks.isLink(attrs)) {
                delete(folder);
                return FileVisitResult.SKIP_SUBTREE;
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
            delete(file);
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
            throw e;
        }

        @Override
        public FileVisitResult postVisitDirectory(Path folder, IOException e) throws IOException {
            if (e != null) {
                throw e;
            }
            if (!folder.equals(root)) {
                delete(folder);
            }
            return FileVisitResult.CONTINUE;
        }
    }

    /** Windows refuses to delete a read-only file, and git clones in a build leave many. */
    static void delete(@NotNull Path path) throws IOException {
        DosFileAttributeView dos = Files.getFileAttributeView(path, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (dos != null) {
            try {
                if (dos.readAttributes().isReadOnly()) {
                    dos.setReadOnly(false);
                }
            } catch (IOException | UnsupportedOperationException e) {
                // Not a disk with DOS attributes; the delete below reports a real problem.
            }
        }
        Files.delete(path);
    }
}
