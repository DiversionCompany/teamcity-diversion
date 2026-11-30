package com.diversion.teamcity.common;

import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/** Finds entries that lead somewhere else on the disk: symbolic links, and Windows junctions. */
public final class FileLinks {

    private FileLinks() {
    }

    private static final boolean WINDOWS = File.separatorChar == '\\';

    /**
     * True for a symbolic link or a junction. Java reports a Windows junction as a folder that is
     * also "other", not as a symbolic link, so a walk would follow it. A file that is "other" (for
     * example a deduplicated file on Windows) is not a link.
     */
    public static boolean isLink(@NotNull BasicFileAttributes attrs) {
        return attrs.isSymbolicLink() || (attrs.isDirectory() && attrs.isOther());
    }

    /**
     * Same as {@link #isLink(BasicFileAttributes)}, for a path; false for a missing path.
     *
     * @throws IOException when the attributes cannot be read for another reason
     */
    public static boolean isLink(@NotNull Path path) throws IOException {
        try {
            return isLink(Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
        } catch (NoSuchFileException e) {
            return false;
        }
    }

    /**
     * True for a file whose content can be read. On Windows a reparse point that is not a folder,
     * for example a deduplicated file, is "other" but holds normal content.
     */
    public static boolean isReadableFile(@NotNull BasicFileAttributes attrs) {
        return attrs.isRegularFile() || (WINDOWS && attrs.isOther() && !attrs.isDirectory() && !attrs.isSymbolicLink());
    }
}
