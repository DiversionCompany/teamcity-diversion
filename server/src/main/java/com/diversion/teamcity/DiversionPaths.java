package com.diversion.teamcity;

import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Checks on repo paths and commit IDs that come from the Diversion API. */
final class DiversionPaths {

    private static final Logger LOG = Logger.getInstance(DiversionPaths.class.getName());

    private static final Pattern DRIVE = Pattern.compile("^[A-Za-z]:");
    private static final Pattern COMMIT_ID = Pattern.compile("dv\\.commit\\.(\\d+)");
    /** The Diversion workspace folder. A file there would make dv on the agent use the server's settings. */
    private static final String DIVERSION_FOLDER = ".diversion";

    private DiversionPaths() {
    }

    /**
     * True when the path stays inside the checkout dir and is not in a ".diversion" folder. A path
     * that fails is skipped, never written.
     */
    static boolean isSafeRelativePath(@NotNull String path) {
        if (path.isEmpty() || path.startsWith("/") || path.startsWith("\\") || DRIVE.matcher(path).lookingAt()
                || path.indexOf('\0') >= 0) {
            return false;
        }
        for (String segment : path.split("[/\\\\]", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")
                    // Windows disks ignore the letter case.
                    || segment.equalsIgnoreCase(DIVERSION_FOLDER)) {
                return false;
            }
        }
        return true;
    }

    /** The number of a commit ID: 7 for "dv.commit.7". */
    static long commitNumber(@NotNull String commitId) throws VcsException {
        Matcher matcher = COMMIT_ID.matcher(commitId);
        if (!matcher.matches()) {
            throw new VcsException("Not a Diversion commit ID: " + commitId);
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException e) {
            throw new VcsException("Not a Diversion commit ID: " + commitId);
        }
    }

    /**
     * False when reading the file would leave the dir: the file is a symbolic link, or a folder on
     * its path is one. A symbolic link can point anywhere on the server, for example at dv's
     * credentials, and a patch would send that file to agents. A missing file returns true, so
     * callers report it.
     */
    static boolean isReadableInside(@NotNull File dir, @NotNull File file, @NotNull String path) {
        if (Files.isSymbolicLink(file.toPath())) {
            LOG.warn("Diversion: skipping symbolic link " + path);
            return false;
        }
        if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        try {
            if (file.toPath().toRealPath().startsWith(dir.toPath().toRealPath())) {
                return true;
            }
        } catch (IOException e) {
            LOG.warn("Diversion: cannot resolve " + path + ": " + e.getMessage());
            return false;
        }
        LOG.warn("Diversion: skipping " + path + ", which is outside " + dir);
        return false;
    }
}
