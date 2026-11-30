package com.diversion.teamcity.common;

import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;

/** Empties or deletes a dir, without ever deleting files outside it. */
public final class DirCleaner {

    private DirCleaner() {
    }

    /**
     * Deletes everything in the dir. A link or junction inside it is deleted as an entry; what it
     * points to stays. When the dir itself is a link, its target's contents are deleted and the
     * link stays, because the link is how the agent was set up.
     */
    public static void deleteContents(@NotNull Path dir) throws VcsException {
        try {
            if (!Files.isDirectory(dir)) {
                return;
            }
            Path root = FileLinks.isLink(dir) ? dir.toRealPath() : dir;
            Files.walkFileTree(root, new DeleteVisitor(root));
        } catch (IOException e) {
            throw new VcsException("Could not delete the contents of " + dir + ". Another process may hold a file"
                    + " in it open: " + e.getMessage(), e);
        }
    }

    /** Deletes the dir and everything in it. A link is deleted as an entry. */
    public static void delete(@NotNull Path dir) throws VcsException {
        try {
            if (FileLinks.isLink(dir) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                Files.deleteIfExists(dir);
                return;
            }
            Files.walkFileTree(dir, new DeleteVisitor(dir));
            deleteEntry(dir);
        } catch (IOException e) {
            throw new VcsException("Could not delete " + dir + ": " + e.getMessage(), e);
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
                deleteEntry(folder);
                return FileVisitResult.SKIP_SUBTREE;
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
            deleteEntry(file);
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
            // A junction whose target is gone fails to open before preVisitDirectory sees it.
            if (FileLinks.isLink(file)) {
                deleteEntry(file);
                return FileVisitResult.CONTINUE;
            }
            throw e;
        }

        @Override
        public FileVisitResult postVisitDirectory(Path folder, IOException e) throws IOException {
            if (e != null) {
                throw e;
            }
            if (!folder.equals(root)) {
                deleteEntry(folder);
            }
            return FileVisitResult.CONTINUE;
        }
    }

    static void deleteEntry(@NotNull Path path) throws IOException {
        try {
            Files.delete(path);
        } catch (AccessDeniedException e) {
            // Windows refuses to delete a read-only file, and git clones in a build leave many.
            DosFileAttributeView dos = Files.getFileAttributeView(path, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (dos == null || !isReadOnly(dos)) {
                throw e;
            }
            dos.setReadOnly(false);
            Files.delete(path);
        }
    }

    private static boolean isReadOnly(@NotNull DosFileAttributeView dos) {
        try {
            return dos.readAttributes().isReadOnly();
        } catch (IOException | UnsupportedOperationException e) {
            return false;
        }
    }
}
