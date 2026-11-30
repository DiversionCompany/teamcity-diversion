package com.diversion.teamcity;

import com.diversion.teamcity.common.FileLinks;
import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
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
     * False when the file or a folder on its path inside the dir is a link or a junction, or the file is
     * outside the dir. A link can point anywhere on the server, for example at dv's credentials or
     * at a ".diversion" folder, and a patch would send that file to agents. A missing file returns
     * true, so callers report it.
     */
    static boolean isReadableInside(@NotNull File dir, @NotNull File file, @NotNull String path) {
        Path root = dir.toPath().toAbsolutePath().normalize();
        Path target = file.toPath().toAbsolutePath().normalize();
        if (!target.startsWith(root) || target.equals(root)) {
            LOG.warn("Diversion: skipping " + path + ", which is outside " + dir);
            return false;
        }
        Path current = root;
        for (Path segment : root.relativize(target)) {
            current = current.resolve(segment);
            if (isLink(current)) {
                LOG.warn("Diversion: skipping " + path + ": " + root.relativize(current) + " is a link or a junction");
                return false;
            }
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                return true;
            }
        }
        return true;
    }

    private static boolean isLink(@NotNull Path path) {
        try {
            return FileLinks.isLink(path);
        } catch (IOException e) {
            // Unreadable: treat it as a link, so nothing is read through it.
            return true;
        }
    }
}
