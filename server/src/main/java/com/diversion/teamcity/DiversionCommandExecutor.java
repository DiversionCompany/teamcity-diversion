package com.diversion.teamcity;

import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Executes Diversion CLI commands
 */
public class DiversionCommandExecutor {

    private static final Logger LOG = Logger.getInstance(DiversionCommandExecutor.class.getName());

    private static final String BRANCH_LINE_PREFIX = "branch ";
    private static final String COMMIT_LINE_PREFIX = "commit ";
    private static final int MAX_REPORTED_OUTPUT = 500;

    private final String dvExecutablePath;
    private final File workingDirectory;

    public DiversionCommandExecutor(@NotNull String dvExecutablePath, @Nullable File workingDirectory) {
        this.dvExecutablePath = dvExecutablePath;
        this.workingDirectory = workingDirectory;
    }

    /**
     * Execute a Diversion command
     * Assumes 'dv login' has been run manually before using this executor.
     *
     * @param args Command arguments (e.g., ["log", "-n", "10"])
     * @return Command output
     * @throws VcsException if command fails
     */
    @NotNull
    public String execute(@NotNull List<String> args) throws VcsException {
        List<String> command = new ArrayList<>();
        command.add(dvExecutablePath);
        command.addAll(args);

        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            if (workingDirectory != null) {
                pb.directory(workingDirectory);
            }
            pb.redirectErrorStream(false);

            process = pb.start();

            String stdout = readOutput(process.getInputStream());
            String stderr = readOutput(process.getErrorStream());

            int exitCode = process.waitFor();

            if (exitCode != 0) {
                String errorMessage = "Diversion command failed with exit code " + exitCode;
                if (!stderr.isEmpty()) {
                    errorMessage += "\nStderr: " + stderr;
                }
                if (!stdout.isEmpty()) {
                    errorMessage += "\nStdout: " + stdout;
                }
                throw new VcsException(errorMessage);
            }

            return stdout;
        } catch (Exception e) {
            if (e instanceof VcsException) {
                throw (VcsException) e;
            }
            throw new VcsException("Failed to execute Diversion command: " + command, e);
        } finally {
            // Ensure process is destroyed if still running
            if (process != null && process.isAlive()) {
                process.destroy();
            }
        }
    }

    @NotNull
    private static String readOutput(@NotNull InputStream stream) throws IOException {
        try (InputStream in = stream) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                bytes.write(buffer, 0, read);
            }
            return normalizeOutput(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    /**
     * Turn "\r\n" line ends into "\n" and drop the final line end. A bare "\r" stays inside its
     * line: dv prints commit messages and file names raw, and splitting on it would let them
     * fake a commit or file line.
     */
    @NotNull
    static String normalizeOutput(@NotNull String output) {
        String text = output.replace("\r\n", "\n");
        return text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
    }

    /**
     * Execute a Diversion command (varargs version)
     */
    @NotNull
    public String execute(@NotNull String... args) throws VcsException {
        List<String> argList = new ArrayList<>();
        for (String arg : args) {
            argList.add(arg);
        }
        return execute(argList);
    }

    /**
     * Get the head commit of a named branch.
     *
     * <p>Reads the server-side branch listing, so it neither requires nor changes workspace
     * state. Callers must not check anything out to make this accurate.
     *
     * @param branchName Branch to look up, matched exactly as configured on the VCS root
     * @throws VcsException if the repository has no branch with that name
     */
    @NotNull
    public String getBranchHead(@NotNull String branchName) throws VcsException {
        return parseBranchHead(execute("branch"), branchName);
    }

    /**
     * Extract one branch's head commit from 'dv branch' output.
     *
     * <p>The listing is a block per branch, ordered by ascending branch id:
     * <pre>
     * branch main (dv.branch.1)
     * commit dv.commit.201
     *
     * branch Development (dv.branch.6)
     * commit dv.commit.303
     * </pre>
     *
     * <p>Matching is exact and case-sensitive. Falling back to a near-miss branch would
     * silently poll the wrong branch, which is the failure this method exists to prevent.
     */
    @NotNull
    static String parseBranchHead(@NotNull String output, @NotNull String branchName) throws VcsException {
        List<String> found = new ArrayList<>();
        String currentBranch = null;

        for (String rawLine : output.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.startsWith(BRANCH_LINE_PREFIX)) {
                currentBranch = stripTrailingId(line.substring(BRANCH_LINE_PREFIX.length()));
                found.add(currentBranch);
            } else if (line.startsWith(COMMIT_LINE_PREFIX) && currentBranch != null) {
                if (currentBranch.equals(branchName)) {
                    return stripTrailingId(line.substring(COMMIT_LINE_PREFIX.length()));
                }
                currentBranch = null;
            }
        }

        if (found.isEmpty()) {
            // 'dv' exits 0 when it is logged out, printing the reason instead of a listing,
            // so an empty result means "could not read branches", not "repository is empty".
            throw new VcsException("Could not read a branch listing from 'dv branch'. Check that the"
                                   + " VCS root's working directory is a Diversion workspace and that"
                                   + " dv is logged in as the account running TeamCity. Output: "
                                   + abbreviate(output.trim()));
        }
        throw new VcsException("Repository has no branch named '" + branchName
                              + "'. Branches found: " + found);
    }

    @NotNull
    private static String abbreviate(@NotNull String value) {
        return value.length() <= MAX_REPORTED_OUTPUT ? value
               : value.substring(0, MAX_REPORTED_OUTPUT) + "... (truncated)";
    }

    /** Drop a trailing parenthesised id, e.g. "Development (dv.branch.6)" -> "Development". */
    @NotNull
    private static String stripTrailingId(@NotNull String value) {
        String trimmed = value.trim();
        // lastIndexOf so a branch name containing '(' keeps it
        int paren = trimmed.lastIndexOf('(');
        return paren > 0 ? trimmed.substring(0, paren).trim() : trimmed;
    }

    /**
     * Get commit log
     *
     * @param maxResults Maximum number of commits to retrieve
     * @return Log output
     */
    @NotNull
    public String getLog(int maxResults) throws VcsException {
        return execute("log", "-n", String.valueOf(maxResults));
    }

    /**
     * Test connection to Diversion (verify dv command works)
     */
    public void testConnection() throws VcsException {
        execute("repo");
    }

    /**
     * Checkout a specific commit, branch, or tag
     *
     * @param ref Reference to checkout (commit ID, branch name, etc.)
     * @param discardChanges If true, discards any local changes
     * @throws VcsException if checkout fails
     */
    public void checkout(@NotNull String ref, boolean discardChanges) throws VcsException {
        // Retry checkout if sync is incomplete (after dv update)
        for (int attempt = 1; attempt <= DiversionSettings.MAX_CHECKOUT_RETRIES; attempt++) {
            try {
                if (discardChanges) {
                    execute("checkout", ref, "--discard-changes");
                } else {
                    execute("checkout", ref);
                }
                return; // Success
            } catch (VcsException e) {
                if (e.getMessage().contains("Sync is incomplete") && attempt < DiversionSettings.MAX_CHECKOUT_RETRIES) {
                    try {
                        Thread.sleep(DiversionSettings.CHECKOUT_RETRY_DELAY_MS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new VcsException("Interrupted while waiting for sync to complete", ie);
                    }
                } else {
                    throw e; // Rethrow if not a sync issue or out of retries
                }
            }
        }

        throw new VcsException("Checkout failed: sync did not complete after " + DiversionSettings.MAX_CHECKOUT_RETRIES + " attempts");
    }

    /**
     * Update workspace to latest changes from the current branch
     *
     * @throws VcsException if update fails
     */
    public void update() throws VcsException {
        execute("update");
    }

    /**
     * The files a commit changed compared to its first parent, as `dv show --name-status` prints
     * them: one "A", "M", "D" or "R" line per file, after the commit header.
     */
    @NotNull
    public String getCommitChanges(@NotNull String commitId) throws VcsException {
        return execute("show", commitId, "--name-status", "--color", "never");
    }

    /**
     * Create a tag at a specific commit
     *
     * @param tagName Name of the tag to create
     * @param commitId Commit ID to tag
     * @param message Optional tag message
     * @throws VcsException if tag creation fails
     */
    public void createTag(@NotNull String tagName, @NotNull String commitId, @Nullable String message) throws VcsException {
        if (message != null && !message.isEmpty()) {
            execute("tag", tagName, commitId, "-m", message);
        } else {
            execute("tag", tagName, commitId);
        }
    }
}
