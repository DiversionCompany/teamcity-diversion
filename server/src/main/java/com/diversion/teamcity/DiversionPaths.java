package com.diversion.teamcity;

import com.diversion.teamcity.common.FileLinks;
import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Checks on repo paths and commit IDs that come from the Diversion API. */
final class DiversionPaths {

    private static final Logger LOG = DiversionLog.LOG;

    private static final Pattern DRIVE = Pattern.compile("^[A-Za-z]:");
    private static final Pattern COMMIT_ID = Pattern.compile("dv\\.commit\\.(\\d+)");
    /** The Diversion workspace folder. A file there would make dv on the agent use the server's settings. */
    private static final String DIVERSION_FOLDER = ".diversion";
    /**
     * "DIVERS~1", or a hash name such as "DI58E0~1" when the parent already has 4 short names "DIVERS~n".
     * The long name has more than 8 characters, so its short name always has exactly 8, and a longer
     * number cuts the start: "DIVER~10", "DI58E~10".
     */
    private static final Pattern SHORT_DIVERSION_NAME =
            Pattern.compile("(?i)(?=.{8}$)(d|di|div|dive|diver|divers|di[0-9a-f]{1,4})~[0-9]+");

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
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..") || isDiversionFolder(segment)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Windows ignores the letter case and trailing dots and spaces, and also opens a folder by its
     * 8.3 short name, so ".DIVERSION.", "DIVERS~1" and "DI58E0~1" can all name the ".diversion" folder.
     */
    private static boolean isDiversionFolder(@NotNull String segment) {
        // An NTFS stream name such as ".diversion::$INDEX_ALLOCATION" opens the folder itself.
        int colon = segment.indexOf(':');
        String name = (colon < 0 ? segment : segment.substring(0, colon)).replaceAll("[. ]+$", "");
        return name.equalsIgnoreCase(DIVERSION_FOLDER) || SHORT_DIVERSION_NAME.matcher(name).matches();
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
    static boolean isReadableInside(@NotNull File dir, @NotNull File file, @NotNull String path)
            throws VcsException {
        Path root;
        Path target;
        try {
            root = dir.toPath().toAbsolutePath().normalize();
            target = file.toPath().toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            // A Linux file name with ':' or '?' is not a valid path on Windows.
            LOG.warn("Diversion: skipping " + path + ", which is not a valid path on this server");
            return false;
        }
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

    /** An I/O error fails the patch: skipping the path would drop a real file without a word. */
    private static boolean isLink(@NotNull Path path) throws VcsException {
        try {
            return FileLinks.isLink(path);
        } catch (IOException e) {
            throw new VcsException("Could not read " + path + " to build the patch: " + e.getMessage(), e);
        }
    }
}
