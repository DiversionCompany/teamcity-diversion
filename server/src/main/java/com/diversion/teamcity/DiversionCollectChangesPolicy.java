package com.diversion.teamcity;

import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.vcs.*;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;

/**
 * Collect changes policy for Diversion VCS
 * Implements CollectChangesBetweenRepositories like Git plugin does
 */
public class DiversionCollectChangesPolicy implements CollectChangesBetweenRepositories {

    private static final Logger LOG = Logger.getInstance(DiversionCollectChangesPolicy.class.getName());

    private final DiversionVcsSupport myVcs;

    public DiversionCollectChangesPolicy(@NotNull DiversionVcsSupport vcs) {
        this.myVcs = vcs;
    }

    @NotNull
    @Override
    public List<ModificationData> collectChanges(@NotNull VcsRoot fromRoot,
                                                   @NotNull RepositoryStateData fromState,
                                                   @NotNull VcsRoot toRoot,
                                                   @NotNull RepositoryStateData toState,
                                                   @NotNull CheckoutRules checkoutRules) throws VcsException {
        String fromVersion = fromState.getBranchRevisions().values().iterator().next();
        String toVersion = toState.getBranchRevisions().values().iterator().next();
        return collectChanges(toRoot, fromVersion, toVersion, false);
    }

    /**
     * The branch's commits in (fromVersion, toVersion], oldest first.
     *
     * @param requireAllCommits throw when the log window does not reach fromVersion, instead of
     *                          listing only the newest commits
     */
    @NotNull
    List<ModificationData> collectChanges(@NotNull VcsRoot root,
                                          @NotNull String fromVersion,
                                          @NotNull String toVersion,
                                          boolean requireAllCommits) throws VcsException {
        LOG.debug("Collecting changes from " + fromVersion + " to " + toVersion);

        // Parse commit numbers
        int fromCommitNum = DiversionLogParser.extractCommitNumber(fromVersion);
        int toCommitNum = DiversionLogParser.extractCommitNumber(toVersion);

        if (fromCommitNum >= toCommitNum) {
            return Collections.emptyList(); // No new commits
        }

        // Get log of commits
        DiversionCommandExecutor executor = myVcs.createExecutorForRoot(root);

        // Get branch name to checkout (to get out of detached state)
        String branchName = root.getProperty(DiversionSettings.BRANCH_NAME, DiversionSettings.DEFAULT_BRANCH_NAME);

        // Checkout branch first (to get out of detached state if needed), discarding any local changes
        executor.checkout(branchName, true);

        // Update workspace to get latest changes from remote
        executor.update();

        // The log starts at the branch head, which may be past toVersion by now (a rebuild, a
        // queued build). Commit numbers are repo-wide, so head - from bounds the number of
        // this branch's commits to fetch.
        int headCommitNum = DiversionLogParser.extractCommitNumber(executor.getBranchHead(branchName));
        int numCommits = Math.max(headCommitNum, toCommitNum) - fromCommitNum;
        String logOutput = executor.getLog(Math.min(numCommits + DiversionSettings.LOG_FETCH_BUFFER,
                DiversionSettings.MAX_LOG_ENTRIES));

        DiversionLogParser parser = new DiversionLogParser(executor);
        if (!parser.reachesCommit(logOutput, fromCommitNum)) {
            String gap = "The last " + DiversionSettings.MAX_LOG_ENTRIES + " commits of branch " + branchName
                    + " do not reach " + fromVersion;
            // A patch built from part of the commits misses their file changes. Polling must not
            // fail here: it would retry the same range on every poll and never recover.
            if (requireAllCommits) {
                throw new VcsException(gap + ", so an incremental patch up to " + toVersion
                        + " would miss files. Run a clean checkout of the build instead.");
            }
            LOG.warn(gap + ", so older changes up to " + toVersion + " are not listed");
        }
        return parser.parse(logOutput, root, fromCommitNum, toCommitNum);
    }

    @NotNull
    @Override
    public List<ModificationData> collectChanges(@NotNull VcsRoot root,
                                                   @NotNull RepositoryStateData fromState,
                                                   @NotNull RepositoryStateData toState,
                                                   @NotNull CheckoutRules checkoutRules) throws VcsException {
        // Single repository case
        return collectChanges(root, fromState, root, toState, checkoutRules);
    }

    @NotNull
    @Override
    public RepositoryStateData getCurrentState(@NotNull VcsRoot root) throws VcsException {
        String currentVersion = myVcs.getCurrentVersion(root);
        LOG.debug("Current state: " + currentVersion);
        return RepositoryStateData.createSingleVersionState(currentVersion);
    }

    @NotNull
    public RepositoryStateData fetchAllRefs(@NotNull VcsRoot root,
                                             @NotNull CheckoutRules checkoutRules) throws VcsException {
        // For Diversion, we only track single branch
        return getCurrentState(root);
    }
}
