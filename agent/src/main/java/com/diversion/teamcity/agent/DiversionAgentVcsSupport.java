package com.diversion.teamcity.agent;

import com.diversion.teamcity.common.DiversionSettings;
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
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Agent-side checkout: signs dv in with the VCS root's API token and downloads the build's
 * commit into the checkout dir with {@code dv download}, like the Jenkins checkout step.
 */
public class DiversionAgentVcsSupport extends AgentVcsSupport implements UpdateByCheckoutRules2 {

    private final DvCheckout.Runner runner;

    public DiversionAgentVcsSupport() {
        this(DvCheckout.PROCESS_RUNNER);
    }

    DiversionAgentVcsSupport(@NotNull DvCheckout.Runner runner) {
        this.runner = runner;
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
        String dv = DiversionSettings.dvExecutable(root.getProperty(DiversionSettings.DV_EXECUTABLE));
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
        String repoId = DiversionSettings.trimToNull(root.getProperty(DiversionSettings.REPOSITORY_ID));
        String token = DiversionSettings.trimToNull(root.getProperty(DiversionSettings.API_TOKEN));
        if (repoId == null) {
            throw new VcsException("The VCS root has no repository ID.");
        }
        if (token == null) {
            throw new VcsException("The VCS root has no Diversion API token.");
        }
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
        if (cleanCheckout) {
            logger.message("Diversion: clean checkout, deleting the checkout dir");
            deleteContents(checkoutDirectory.toPath());
        }
        // --repair makes dv check every file again instead of trusting its record of the last run.
        DvCheckout.signInAndDownload(runner,
                DiversionSettings.dvExecutable(root.getProperty(DiversionSettings.DV_EXECUTABLE)),
                token,
                DiversionSettings.trimToNull(root.getProperty(DiversionSettings.SERVER_ADDRESS)),
                checkoutDirectory, repoId, toVersion, patterns, cleanCheckout, false,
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

    /** Deletes everything in the dir, and never follows a symlink out of it. */
    static void deleteContents(@NotNull Path dir) throws VcsException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path visited, IOException e) throws IOException {
                    if (e != null) {
                        throw e;
                    }
                    if (!visited.equals(dir)) {
                        Files.delete(visited);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new VcsException("Could not delete the checkout dir " + dir + " for a clean checkout. Another"
                    + " process may hold a file in it open: " + e.getMessage(), e);
        }
    }
}
