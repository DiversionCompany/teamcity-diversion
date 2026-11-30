package com.diversion.teamcity.agent;

import com.diversion.teamcity.common.DiversionSettings;
import com.diversion.teamcity.common.DirCleaner;
import com.diversion.teamcity.common.DvCheckout;
import com.diversion.teamcity.common.DvCli;
import jetbrains.buildServer.agent.AgentRunningBuild;
import jetbrains.buildServer.agent.BuildProgressLogger;
import jetbrains.buildServer.agent.vcs.AgentCheckoutAbility;
import jetbrains.buildServer.agent.vcs.AgentVcsSupport;
import jetbrains.buildServer.agent.vcs.UpdateByCheckoutRules2;
import jetbrains.buildServer.agent.vcs.UpdatePolicy;
import jetbrains.buildServer.vcs.CheckoutRules;
import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.VcsRoot;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Agent-side checkout: signs dv in with the VCS root's API token and downloads the build's
 * commit into the checkout dir with {@code dv download}, like the Jenkins checkout step.
 */
public class DiversionAgentVcsSupport extends AgentVcsSupport implements UpdateByCheckoutRules2 {

    /** Empties the checkout dir; tests replace it. */
    interface DirEmptier {
        void deleteContents(@NotNull Path dir) throws VcsException;
    }

    static final int UNREGISTER_DELETE_ATTEMPTS = 10;
    private static final long UNREGISTER_DELETE_PAUSE_MILLIS = 1_000;

    private final DvCheckout.Runner runner;
    private final DirEmptier emptier;

    public DiversionAgentVcsSupport() {
        this(DvCheckout.PROCESS_RUNNER);
    }

    DiversionAgentVcsSupport(@NotNull DvCheckout.Runner runner) {
        this(runner, DirCleaner::deleteContents);
    }

    DiversionAgentVcsSupport(@NotNull DvCheckout.Runner runner, @NotNull DirEmptier emptier) {
        this.runner = runner;
        this.emptier = emptier;
    }

    @NotNull
    @Override
    public UpdatePolicy getUpdatePolicy() {
        return this;
    }

    @NotNull
    @Override
    public String getName() {
        return DiversionSettings.VCS_NAME;
    }

    @NotNull
    @Override
    public AgentCheckoutAbility canCheckout(@NotNull VcsRoot root, @NotNull CheckoutRules checkoutRules,
                                            @NotNull AgentRunningBuild build) {
        try {
            DvCli.downloadPatterns(checkoutRules);
        } catch (DvCli.UnsupportedRulesException e) {
            return AgentCheckoutAbility.notSupportedCheckoutRules(e.getMessage());
        }
        if (DiversionSettings.trimToNull(root.getProperty(DiversionSettings.API_TOKEN)) == null) {
            return AgentCheckoutAbility.canNotCheckout("The VCS root has no Diversion API token.");
        }
        String dv = DiversionSettings.dvExecutable(root);
        if (!canRun(dv)) {
            return AgentCheckoutAbility.noVcsClientOnAgent("Cannot run the Diversion CLI (" + dv + ") on this agent."
                    + " Install it, or set the Diversion executable of the VCS root.");
        }
        return AgentCheckoutAbility.canCheckout();
    }

    @Override
    public void updateSources(@NotNull VcsRoot root, @NotNull CheckoutRules checkoutRules, @NotNull String toVersion,
                              @NotNull File checkoutDirectory, @NotNull AgentRunningBuild build,
                              boolean cleanCheckout) throws VcsException {
        String repoId = DiversionSettings.repoId(root);
        String token = DiversionSettings.token(root);
        List<String> patterns;
        try {
            patterns = DvCli.downloadPatterns(checkoutRules);
        } catch (DvCli.UnsupportedRulesException e) {
            throw new VcsException(e.getMessage());
        }
        // A second guard: TeamCity then hides the token in every later line of this build's log.
        build.getPasswordReplacer().addPassword(token);

        BuildProgressLogger logger = build.getBuildLogger();
        logger.message("Diversion: downloading " + toVersion + " of " + repoId + " into "
                + checkoutDirectory.getAbsolutePath());
        if (!checkoutRules.getExcludeRules().isEmpty()) {
            logger.message("Diversion: the checkout rules exclude some files, but dv downloads them too.");
        }
        String dv = DiversionSettings.dvExecutable(root);
        boolean oldWorkspace = isOldWorkspace(checkoutDirectory);
        if (oldWorkspace) {
            // Earlier versions of this plugin ran "dv clone" here. The dv agent keeps syncing a
            // registered workspace, and would record the download as local changes.
            logger.message("Diversion: the checkout dir is a Diversion workspace from an earlier plugin version."
                    + " Unregistering it and downloading again.");
            unregister(dv, checkoutDirectory, logger);
        }
        boolean repair = cleanCheckout || oldWorkspace;
        if (repair) {
            logger.message("Diversion: deleting the contents of the checkout dir");
            if (oldWorkspace) {
                deleteAfterUnregister(checkoutDirectory.toPath(), logger);
            } else {
                emptier.deleteContents(checkoutDirectory.toPath());
            }
        }
        // --repair makes dv check every file again instead of trusting its record of the last run.
        DvCheckout.signInAndDownload(runner, dv, token,
                DiversionSettings.trimToNull(root.getProperty(DiversionSettings.SERVER_ADDRESS)),
                checkoutDirectory, repoId, toVersion, patterns, repair, false,
                line -> logger.message("  " + line));
        logger.message("Diversion: checkout of " + toVersion + " is complete");
    }

    private boolean canRun(@NotNull String dv) {
        try {
            runner.run(Arrays.asList(dv, "--help"), new File("."), Collections.<String, String>emptyMap(),
                    Collections.<String>emptyList(), line -> { }, "run dv");
            return true;
        } catch (VcsException e) {
            return false;
        }
    }

    /**
     * True when the dir holds a workspace that "dv clone" made: its ".diversion" folder has a
     * "dv.ws.*" config file. "dv download" also makes ".diversion", but only for temp files.
     */
    static boolean isOldWorkspace(@NotNull File checkoutDirectory) {
        File[] entries = new File(checkoutDirectory, ".diversion").listFiles();
        if (entries == null) {
            return false;
        }
        for (File entry : entries) {
            String name = entry.getName();
            if (name.startsWith("dv.ws.") && !name.endsWith(".db")) {
                return true;
            }
        }
        return false;
    }

    /** After "dv unregister", the dv agent on Windows can release its file handles a moment later. */
    private void deleteAfterUnregister(@NotNull Path dir, @NotNull BuildProgressLogger logger) throws VcsException {
        for (int attempt = 1; ; attempt++) {
            try {
                emptier.deleteContents(dir);
                return;
            } catch (VcsException e) {
                if (attempt == UNREGISTER_DELETE_ATTEMPTS) {
                    throw e;
                }
                logger.message("Diversion: the checkout dir is still in use, trying again: " + e.getMessage());
            }
            try {
                Thread.sleep(UNREGISTER_DELETE_PAUSE_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new VcsException("Stopped while waiting to delete the old workspace in " + dir);
            }
        }
    }

    /** Best effort: when it fails, the delete that follows still clears the dir. */
    private void unregister(@NotNull String dv, @NotNull File checkoutDirectory, @NotNull BuildProgressLogger logger) {
        try {
            runner.run(Arrays.asList(dv, "unregister", "-f"), checkoutDirectory, Collections.<String, String>emptyMap(),
                    Collections.<String>emptyList(), line -> logger.message("  " + line), "unregister the old workspace");
        } catch (VcsException e) {
            logger.warning("Diversion: could not unregister the old workspace: " + e.getMessage());
        }
    }
}
