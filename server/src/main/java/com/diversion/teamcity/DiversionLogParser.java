package com.diversion.teamcity;

import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.vcs.ModificationData;
import jetbrains.buildServer.vcs.VcsChange;
import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.VcsRoot;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses Diversion log output into TeamCity ModificationData objects
 */
public class DiversionLogParser {

    private static final Logger LOG = Logger.getInstance(DiversionLogParser.class.getName());

    private final DiversionCommandExecutor executor;
    private final SimpleDateFormat dateFormat;

    // Pattern: commit dv.commit.7 (dv.branch.1)
    private static final Pattern COMMIT_PATTERN = Pattern.compile("^commit\\s+(dv\\.commit\\.(\\d+))\\s+\\(([^)]+)\\)");

    // Pattern: Author: Chris Ashworth <cashworth@gmail.com>
    private static final Pattern AUTHOR_PATTERN = Pattern.compile("^Author:\\s+([^<]+)<([^>]+)>");

    // Pattern: Date:   10-31-2025 09:36:28
    private static final Pattern DATE_PATTERN = Pattern.compile("^Date:\\s+(.+)");

    private static final Pattern COMMIT_ID_PATTERN = Pattern.compile("dv\\.commit\\.(\\d+)");

    // Lines of `dv show --name-status`: "A\tpath", "M\tpath", "D\tpath", "R\told -> new"
    private static final Pattern NAME_STATUS_PATTERN = Pattern.compile("^([ADM])\\t(.+)$");
    private static final Pattern RENAME_PATTERN = Pattern.compile("^R\\t(.+?) -> (.+)$");
    private static final String NO_CHANGES_LINE = "No changes detected";
    private static final Pattern DRIVE_PATTERN = Pattern.compile("^[A-Za-z]:");

    /**
     * @param executor Command executor for running `dv show` to get file changes
     */
    public DiversionLogParser(@NotNull DiversionCommandExecutor executor) {
        this.executor = executor;
        this.dateFormat = new SimpleDateFormat("MM-dd-yyyy HH:mm:ss");
    }

    /**
     * Parse `dv log` output of one branch (newest first) into modifications, oldest first.
     * Only commits numbered in (fromCommitExclusive, toCommitInclusive] are returned, so file
     * changes are fetched only for those. A commit's parent is the next older commit in the log.
     */
    @NotNull
    public List<ModificationData> parse(@NotNull String logOutput,
                                        @NotNull VcsRoot root,
                                        int fromCommitExclusive,
                                        int toCommitInclusive) throws VcsException {
        List<CommitHeader> headers = parseHeaders(logOutput);
        List<ModificationData> modifications = new ArrayList<>();
        for (int i = headers.size() - 1; i >= 0; i--) {
            CommitHeader header = headers.get(i);
            if (header.number <= fromCommitExclusive || header.number > toCommitInclusive) {
                continue;
            }
            String parentId = i + 1 < headers.size() ? headers.get(i + 1).commitId : null;
            modifications.add(createModification(header, parentId, root));
        }
        return modifications;
    }

    /** True when the log reaches back to fromCommitExclusive, so no commit in range was cut off. */
    public boolean reachesCommit(@NotNull String logOutput, int fromCommitExclusive) throws VcsException {
        List<CommitHeader> headers = parseHeaders(logOutput);
        return !headers.isEmpty() && headers.get(headers.size() - 1).number <= fromCommitExclusive;
    }

    @NotNull
    private List<CommitHeader> parseHeaders(@NotNull String logOutput) throws VcsException {
        List<CommitHeader> headers = new ArrayList<>();
        CommitHeader current = null;

        for (String line : logOutput.split("\n")) {
            Matcher commitMatcher = COMMIT_PATTERN.matcher(line);
            if (commitMatcher.matches()) {
                current = new CommitHeader(commitMatcher.group(1), Integer.parseInt(commitMatcher.group(2)));
                headers.add(current);
                continue;
            }
            if (current == null) {
                continue;
            }

            Matcher authorMatcher = AUTHOR_PATTERN.matcher(line);
            if (authorMatcher.matches()) {
                current.authorName = authorMatcher.group(1).trim();
                current.authorEmail = authorMatcher.group(2).trim();
                continue;
            }

            Matcher dateMatcher = DATE_PATTERN.matcher(line);
            if (dateMatcher.matches()) {
                String dateStr = dateMatcher.group(1).trim();
                try {
                    current.date = dateFormat.parse(dateStr);
                } catch (ParseException e) {
                    throw new VcsException("Failed to parse date: " + dateStr, e);
                }
                current.inMessage = true; // the commit message follows the date line
                continue;
            }

            if (current.inMessage && !line.trim().isEmpty()) {
                if (current.message.length() > 0) {
                    current.message.append("\n");
                }
                current.message.append(line.trim());
            }
        }
        return headers;
    }

    @NotNull
    private ModificationData createModification(@NotNull CommitHeader header,
                                                @Nullable String parentId,
                                                @NotNull VcsRoot root) throws VcsException {
        // A failure here must reach TeamCity, which retries: a placeholder change would be
        // stored for good, and server-side patches would silently miss the commit's files.
        List<VcsChange> changes = parseNameStatus(executor.getCommitChanges(header.commitId), header.commitId, parentId);

        return new ModificationData(
                header.date,                                          // vcsDate
                changes,                                              // changes
                header.message.toString(),                            // description
                header.authorName + " <" + header.authorEmail + ">",  // userName
                root,                                                 // VcsRoot
                header.commitId,                                      // version
                header.commitId                                       // displayVersion
        );
    }

    /**
     * Convert `dv show <commit> --name-status` output into TeamCity changes. A rename becomes a
     * removal of the old path plus an addition of the new one. Folder entries are dropped: dv
     * also lists every file under a changed folder, and the folder is not a file to patch.
     * All removals come first, so a patch applied in order never deletes a file that a rename
     * swap or chain (a -> b, b -> c) adds back.
     */
    @NotNull
    static List<VcsChange> parseNameStatus(@NotNull String showOutput,
                                           @NotNull String commitId,
                                           @Nullable String parentId) throws VcsException {
        List<VcsChange> changes = new ArrayList<>();
        boolean sawNoChanges = false;
        for (String line : showOutput.split("\n")) {
            if (line.equals(NO_CHANGES_LINE)) {
                sawNoChanges = true;
                continue;
            }
            Matcher rename = RENAME_PATTERN.matcher(line);
            if (rename.matches()) {
                addChange(changes, VcsChange.Type.REMOVED, rename.group(1), parentId, null);
                addChange(changes, VcsChange.Type.ADDED, rename.group(2), null, commitId);
                continue;
            }
            Matcher matcher = NAME_STATUS_PATTERN.matcher(line);
            if (!matcher.matches()) {
                continue;
            }
            String path = matcher.group(2);
            switch (matcher.group(1)) {
                case "A":
                    addChange(changes, VcsChange.Type.ADDED, path, null, commitId);
                    break;
                case "D":
                    addChange(changes, VcsChange.Type.REMOVED, path, parentId, null);
                    break;
                default:
                    addChange(changes, VcsChange.Type.CHANGED, path, parentId, commitId);
                    break;
            }
        }

        if (changes.isEmpty() && !sawNoChanges) {
            // dv versions without --name-status print only the commit header.
            throw new VcsException("'dv show " + commitId + " --name-status' printed no file list. The TeamCity"
                    + " server needs a dv version that supports 'dv show --name-status' (late March 2026 or"
                    + " later). Update dv on the server.");
        }
        return removalsFirst(withoutFolderEntries(changes));
    }

    private static void addChange(@NotNull List<VcsChange> changes,
                                  @NotNull VcsChange.Type type,
                                  @NotNull String path,
                                  @Nullable String beforeRevision,
                                  @Nullable String afterRevision) {
        // Paths come from dv output, which prints file names raw: a name with a newline can
        // fake a line, so never let a path leave the checkout directory.
        if (!isSafeRelativePath(path)) {
            LOG.warn("Skipping unsafe path from dv show output: " + path);
            return;
        }
        changes.add(new VcsChange(type, type.name().toLowerCase() + ": " + path, path, path,
                beforeRevision, afterRevision));
    }

    static boolean isSafeRelativePath(@NotNull String path) {
        if (path.startsWith("/") || path.startsWith("\\") || DRIVE_PATTERN.matcher(path).lookingAt()) {
            return false;
        }
        for (String segment : path.split("[/\\\\]", -1)) {
            // ".diversion" is the workspace marker: dv on an agent would attach to the server's workspace.
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")
                    || segment.equalsIgnoreCase(DiversionSettings.WORKSPACE_MARKER)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Drop entries that are folders on their own side of the change. A removed path is a folder
     * when other removed paths are under it; an added path when other added or changed paths
     * are under it. So "D dir/a.txt" + "A dir" keeps the new file "dir".
     */
    @NotNull
    private static List<VcsChange> withoutFolderEntries(@NotNull List<VcsChange> changes) {
        Set<String> removedFolders = new HashSet<>();
        Set<String> writtenFolders = new HashSet<>();
        for (VcsChange change : changes) {
            addParentFolders(change.getRelativeFileName(),
                    change.getType() == VcsChange.Type.REMOVED ? removedFolders : writtenFolders);
        }
        List<VcsChange> files = new ArrayList<>();
        for (VcsChange change : changes) {
            String path = change.getRelativeFileName();
            boolean isFolder;
            switch (change.getType()) {
                case REMOVED:
                    isFolder = removedFolders.contains(path);
                    break;
                case ADDED:
                    isFolder = writtenFolders.contains(path);
                    break;
                default:
                    // A changed path exists on both sides, so anything under it makes it a folder.
                    isFolder = removedFolders.contains(path) || writtenFolders.contains(path);
                    break;
            }
            if (!isFolder) {
                files.add(change);
            }
        }
        return files;
    }

    private static void addParentFolders(@NotNull String path, @NotNull Set<String> folders) {
        for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
            folders.add(path.substring(0, slash));
        }
    }

    @NotNull
    private static List<VcsChange> removalsFirst(@NotNull List<VcsChange> changes) {
        List<VcsChange> ordered = new ArrayList<>();
        for (VcsChange change : changes) {
            if (change.getType() == VcsChange.Type.REMOVED) {
                ordered.add(change);
            }
        }
        for (VcsChange change : changes) {
            if (change.getType() != VcsChange.Type.REMOVED) {
                ordered.add(change);
            }
        }
        return ordered;
    }

    /**
     * Extract numeric commit number from commit ID (e.g., "dv.commit.7" -> 7)
     */
    public static int extractCommitNumber(@NotNull String commitId) throws VcsException {
        Matcher matcher = COMMIT_ID_PATTERN.matcher(commitId);
        if (matcher.matches()) {
            return Integer.parseInt(matcher.group(1));
        }
        throw new VcsException("Invalid commit ID format: " + commitId);
    }

    private static final class CommitHeader {
        final String commitId;
        final int number;
        String authorName = "";
        String authorEmail = "";
        Date date = new Date(0);
        final StringBuilder message = new StringBuilder();
        boolean inMessage = false;

        CommitHeader(@NotNull String commitId, int number) {
            this.commitId = commitId;
            this.number = number;
        }
    }
}
