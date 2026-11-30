package com.diversion.teamcity.common;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/** Finds entries that lead somewhere else on the disk: symbolic links, and Windows junctions. */
public final class FileLinks {

    private FileLinks() {
    }

    /**
     * True for a symbolic link or another reparse point. Java reports a Windows junction as a
     * folder that is also "other", not as a symbolic link, so a walk would follow it.
     */
    public static boolean isLink(@NotNull BasicFileAttributes attrs) {
        return attrs.isSymbolicLink() || attrs.isOther();
    }

    /** Same as {@link #isLink(BasicFileAttributes)}, for a path; false for a missing path. */
    public static boolean isLink(@NotNull Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        return isLink(Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
    }
}
