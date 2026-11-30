package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.vcs.CheckoutRules;
import jetbrains.buildServer.vcs.CollectChangesBetweenRepositories;
import jetbrains.buildServer.vcs.ModificationData;
import jetbrains.buildServer.vcs.RepositoryStateData;
import jetbrains.buildServer.vcs.VcsChange;
import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.VcsRoot;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Finds new commits and their file changes through the Diversion API. dv does not run for this. */
public class DiversionCollectChangesPolicy implements CollectChangesBetweenRepositories {

    private static final Logger LOG = Logger.getInstance(DiversionSettings.LOG_CATEGORY);

    static final int PAGE_SIZE = 100;
    /** Each commit costs one compare call, so one check lists at most this many. */
    static final int MAX_COMMITS = 1000;
    /** The change list of a larger commit is cut. Patches do not use these lists. */
    static final int MAX_CHANGES_PER_COMMIT = 100_000;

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

    @NotNull
    @Override
    public List<ModificationData> collectChanges(@NotNull VcsRoot root,
                                                 @NotNull RepositoryStateData fromState,
                                                 @NotNull RepositoryStateData toState,
                                                 @NotNull CheckoutRules checkoutRules) throws VcsException {
        return collectChanges(root, fromState, root, toState, checkoutRules);
    }

    /**
     * The commits in the history of toVersion that come after fromVersion, oldest first, each with
     * its changes against its first parent.
     *
     * @param requireAllCommits throw when more than {@link #MAX_COMMITS} commits are new, instead
     *                          of listing only the newest ones
     */
    @NotNull
    List<ModificationData> collectChanges(@NotNull VcsRoot root, @NotNull String fromVersion,
                                          @NotNull String toVersion, boolean requireAllCommits) throws VcsException {
        return collectChanges(myVcs.api(root), root, fromVersion, toVersion, requireAllCommits);
    }

    @NotNull
    static List<ModificationData> collectChanges(@NotNull DiversionApi api, @NotNull VcsRoot root,
                                                 @NotNull String fromVersion, @NotNull String toVersion,
                                                 boolean requireAllCommits) throws VcsException {
        long from = DiversionPaths.commitNumber(fromVersion);
        long to = DiversionPaths.commitNumber(toVersion);
        if (from >= to) {
            return Collections.emptyList();
        }
        String repoId = repoId(root);
        List<ApiCommit> newest = newCommits(api, repoId, from, toVersion, requireAllCommits);
        List<ModificationData> modifications = new ArrayList<>();
        for (int i = newest.size() - 1; i >= 0; i--) {
            modifications.add(modification(api, repoId, root, newest.get(i)));
        }
        return modifications;
    }

    /**
     * Pages through the history of toVersion until a commit numbered fromVersion or lower. Commit
     * numbers grow in the order commits reach Diversion, and the list is highest first, so no new
     * commit is missed, also when fromVersion is not in this history (the branch was reset).
     */
    @NotNull
    private static List<ApiCommit> newCommits(@NotNull DiversionApi api, @NotNull String repoId, long from,
                                              @NotNull String toVersion, boolean requireAllCommits)
            throws VcsException {
        List<ApiCommit> commits = new ArrayList<>();
        for (int skip = 0; ; skip += PAGE_SIZE) {
            List<ApiCommit> page = api.commits(repoId, toVersion, skip, PAGE_SIZE);
            for (ApiCommit commit : page) {
                if (commit.number <= from) {
                    return commits;
                }
                if (commits.size() == MAX_COMMITS) {
                    String gap = "More than " + MAX_COMMITS + " commits came after dv.commit." + from + " up to "
                            + toVersion;
                    if (requireAllCommits) {
                        throw new VcsException(gap + ", so the list of changes would be incomplete.");
                    }
                    // Polling must not fail here: it would retry the same range on every check and never recover.
                    LOG.warn(gap + ". Only the newest " + MAX_COMMITS + " are listed.");
                    return commits;
                }
                commits.add(commit);
            }
            if (page.size() < PAGE_SIZE) {
                // The first commit of the history: the list is complete.
                return commits;
            }
        }
    }

    @NotNull
    private static ModificationData modification(@NotNull DiversionApi api, @NotNull String repoId,
                                                 @NotNull VcsRoot root, @NotNull ApiCommit commit)
            throws VcsException {
        String parent = commit.firstParent();
        List<ApiChange> items = new ArrayList<>();
        // An API error must reach TeamCity, which tries again: a commit stored without its files is stored for good.
        api.compare(repoId, parent, commit.id, change -> {
            items.add(change);
            if (items.size() < MAX_CHANGES_PER_COMMIT) {
                return true;
            }
            LOG.warn("Commit " + commit.id + " changes more than " + MAX_CHANGES_PER_COMMIT
                    + " paths. TeamCity lists only the first " + MAX_CHANGES_PER_COMMIT + ".");
            return false;
        });
        List<VcsChange> changes = ChangeMapper.vcsChanges(items, commit.id, parent);
        return new ModificationData(commit.date, changes, commit.message, commit.author, root, commit.id, commit.id);
    }

    @NotNull
    static String repoId(@NotNull VcsRoot root) throws VcsException {
        String repoId = DiversionSettings.trimToNull(root.getProperty(DiversionSettings.REPOSITORY_ID));
        if (repoId == null) {
            throw new VcsException("The VCS root has no repository ID.");
        }
        return repoId;
    }

    @NotNull
    @Override
    public RepositoryStateData getCurrentState(@NotNull VcsRoot root) throws VcsException {
        return RepositoryStateData.createSingleVersionState(myVcs.getCurrentVersion(root));
    }
}
