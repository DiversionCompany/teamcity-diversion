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
import java.util.List;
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
    private static final Pattern COMMIT_PATTERN = Pattern.compile("^commit\\s+(dv\\.commit\\.\\d+)\\s+\\(([^)]+)\\)");

    // Pattern: Author: Chris Ashworth <cashworth@gmail.com>
    private static final Pattern AUTHOR_PATTERN = Pattern.compile("^Author:\\s+([^<]+)<([^>]+)>");

    // Pattern: Date:   10-31-2025 09:36:28
    private static final Pattern DATE_PATTERN = Pattern.compile("^Date:\\s+(.+)");

    // A line of `dv show --name-status`: "A\tpath", "M\tpath", "D\tpath" or "R\told -> new"
    private static final Pattern NAME_STATUS_PATTERN = Pattern.compile("^([ADMR])\\t(.+)$");
    private static final String RENAME_SEPARATOR = " -> ";

    /**
     * @param executor Command executor for running `dv show` to get file changes
     */
    public DiversionLogParser(@Nullable DiversionCommandExecutor executor) {
        this.executor = executor;
        this.dateFormat = new SimpleDateFormat("MM-dd-yyyy HH:mm:ss");
    }

    /**
     * Parse `dv log` output of one branch into modifications, newest first.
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
        for (int i = 0; i < headers.size(); i++) {
            CommitHeader header = headers.get(i);
            int commitNum = extractCommitNumber(header.commitId);
            if (commitNum <= fromCommitExclusive || commitNum > toCommitInclusive) {
                continue;
            }
            String parentId = i + 1 < headers.size() ? headers.get(i + 1).commitId : null;
            modifications.add(createModification(header, parentId, root));
        }
        return modifications;
    }

    @NotNull
    private List<CommitHeader> parseHeaders(@NotNull String logOutput) throws VcsException {
        List<CommitHeader> headers = new ArrayList<>();
        CommitHeader current = null;
        StringBuilder message = new StringBuilder();
        boolean inMessage = false;

        for (String line : logOutput.split("\n")) {
            Matcher commitMatcher = COMMIT_PATTERN.matcher(line);
            if (commitMatcher.matches()) {
                if (current != null) {
                    current.message = message.toString().trim();
                    headers.add(current);
                }
                current = new CommitHeader(commitMatcher.group(1));
                message = new StringBuilder();
                inMessage = false;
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
                inMessage = true; // the commit message follows the date line
                continue;
            }

            if (inMessage && !line.trim().isEmpty()) {
                if (message.length() > 0) {
                    message.append("\n");
                }
                message.append(line.trim());
            }
        }

        if (current != null) {
            current.message = message.toString().trim();
            headers.add(current);
        }
        return headers;
    }

    @NotNull
    private ModificationData createModification(@NotNull CommitHeader header,
                                                @Nullable String parentId,
                                                @NotNull VcsRoot root) {
        List<VcsChange> changes = new ArrayList<>();
        if (executor != null) {
            try {
                changes = parseNameStatus(executor.getCommitChanges(header.commitId), header.commitId, parentId);
            } catch (Exception e) {
                LOG.warn("Failed to get file changes for commit " + header.commitId + ": " + e.getMessage(), e);
                changes.add(genericChange("Changes detected (file list unavailable: " + e.getMessage() + ")",
                        parentId, header.commitId));
            }
        }
        if (changes.isEmpty()) {
            changes.add(genericChange("Changes have been detected, specific changes are not available at present",
                    parentId, header.commitId));
        }

        return new ModificationData(
                header.date,                                          // vcsDate
                changes,                                              // changes
                header.message,                                       // description
                header.authorName + " <" + header.authorEmail + ">",  // userName
                root,                                                 // VcsRoot
                header.commitId,                                      // version
                header.commitId                                       // displayVersion
        );
    }

    /**
     * Convert `dv show <commit> --name-status` output into TeamCity changes. A rename becomes a
     * removal of the old path plus an addition of the new one.
     */
    @NotNull
    static List<VcsChange> parseNameStatus(@NotNull String showOutput,
                                           @NotNull String commitId,
                                           @Nullable String parentId) {
        List<VcsChange> changes = new ArrayList<>();
        for (String line : showOutput.split("\n")) {
            Matcher matcher = NAME_STATUS_PATTERN.matcher(line.replace("\r", ""));
            if (!matcher.matches()) {
                continue;
            }
            String path = matcher.group(2);
            switch (matcher.group(1)) {
                case "A":
                    changes.add(fileChange(VcsChange.Type.ADDED, path, null, commitId));
                    break;
                case "D":
                    changes.add(fileChange(VcsChange.Type.REMOVED, path, parentId, null));
                    break;
                case "M":
                    changes.add(fileChange(VcsChange.Type.CHANGED, path, parentId, commitId));
                    break;
                case "R":
                    int separator = path.indexOf(RENAME_SEPARATOR);
                    if (separator < 0) {
                        changes.add(fileChange(VcsChange.Type.CHANGED, path, parentId, commitId));
                        break;
                    }
                    String oldPath = path.substring(0, separator);
                    String newPath = path.substring(separator + RENAME_SEPARATOR.length());
                    changes.add(fileChange(VcsChange.Type.REMOVED, oldPath, parentId, null));
                    changes.add(fileChange(VcsChange.Type.ADDED, newPath, null, commitId));
                    break;
                default:
                    break;
            }
        }
        return changes;
    }

    @NotNull
    private static VcsChange fileChange(@NotNull VcsChange.Type type,
                                        @NotNull String path,
                                        @Nullable String beforeRevision,
                                        @Nullable String afterRevision) {
        return new VcsChange(type, type.name().toLowerCase() + ": " + path, path, path,
                beforeRevision, afterRevision);
    }

    @NotNull
    private static VcsChange genericChange(@NotNull String description,
                                           @Nullable String parentId,
                                           @NotNull String commitId) {
        return new VcsChange(VcsChange.Type.CHANGED, description, "(changes detected)", "(changes detected)",
                parentId, commitId);
    }

    /**
     * Extract numeric commit number from commit ID (e.g., "dv.commit.7" -> 7)
     */
    public static int extractCommitNumber(@NotNull String commitId) throws VcsException {
        Pattern pattern = Pattern.compile("dv\\.commit\\.(\\d+)");
        Matcher matcher = pattern.matcher(commitId);
        if (matcher.matches()) {
            return Integer.parseInt(matcher.group(1));
        }
        throw new VcsException("Invalid commit ID format: " + commitId);
    }

    private static final class CommitHeader {
        final String commitId;
        String authorName = "";
        String authorEmail = "";
        Date date = new Date(0);
        String message = "";

        CommitHeader(@NotNull String commitId) {
            this.commitId = commitId;
        }
    }
}
