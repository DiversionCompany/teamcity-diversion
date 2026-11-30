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

    private static final Logger LOG = DiversionLog.LOG;

    static final int PAGE_SIZE = 100;
    /** Each commit costs one compare call, so one check lists at most this many. */
    static final int MAX_COMMITS = 1000;
    /** The change list of a larger commit is cut. Patches do not use these lists. */
    static final int MAX_CHANGES_PER_COMMIT = 100_000;
    /** One check stops listing older commits after the commit that reaches this many changes. */
    static final int MAX_CHANGES = 200_000;

    /** How much one check may list. Tests use small limits. */
    static final class Limits {
        final int commits;
        final int changesPerCommit;
        final int changes;

        Limits(int commits, int changesPerCommit, int changes) {
            this.commits = commits;
            this.changesPerCommit = changesPerCommit;
            this.changes = changes;
        }
    }

    static final Limits LIMITS = new Limits(MAX_COMMITS, MAX_CHANGES_PER_COMMIT, MAX_CHANGES);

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
        return collectChanges(myVcs.api(toRoot), toRoot, fromVersion, toVersion, LIMITS);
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
     * its changes against its first parent. When a limit is reached, older commits are left out
     * and the server log says so: polling must not fail here, because it would retry the same
     * range on every check and never recover. Patches do not use these lists.
     */
    @NotNull
    static List<ModificationData> collectChanges(@NotNull DiversionApi api, @NotNull VcsRoot root,
                                                 @NotNull String fromVersion, @NotNull String toVersion,
                                                 @NotNull Limits limits) throws VcsException {
        long from = DiversionPaths.commitNumber(fromVersion);
        long to = DiversionPaths.commitNumber(toVersion);
        if (from >= to) {
            return Collections.emptyList();
        }
        String repoId = DiversionSettings.repoId(root);
        List<ApiCommit> newest = newCommits(api, repoId, from, toVersion, limits.commits);
        List<ModificationData> modifications = new ArrayList<>();
        int changes = 0;
        for (ApiCommit commit : newest) {
            if (changes >= limits.changes) {
                LOG.warn("The commits up to " + toVersion + " change more than " + limits.changes + " paths. Only the"
                        + " newest " + modifications.size() + " of " + newest.size() + " new commits are listed.");
                break;
            }
            ModificationData modification = modification(api, repoId, root, commit, limits.changesPerCommit);
            changes += modification.getChanges().size();
            modifications.add(modification);
        }
        Collections.reverse(modifications);
        return modifications;
    }

    /**
     * Pages through the history of toVersion until a commit numbered fromVersion or lower, highest
     * first. Commit numbers grow in the order commits reach Diversion, so no new commit is missed,
     * also when fromVersion is not in this history (the branch was reset).
     */
    @NotNull
    private static List<ApiCommit> newCommits(@NotNull DiversionApi api, @NotNull String repoId, long from,
                                              @NotNull String toVersion, int maxCommits) throws VcsException {
        List<ApiCommit> commits = new ArrayList<>();
        for (int skip = 0; ; skip += PAGE_SIZE) {
            List<ApiCommit> page = api.commits(repoId, toVersion, skip, PAGE_SIZE);
            for (ApiCommit commit : page) {
                if (commit.number <= from) {
                    return commits;
                }
                if (commits.size() == maxCommits) {
                    LOG.warn("More than " + maxCommits + " commits came after dv.commit." + from + " up to " + toVersion
                            + ". Only the newest " + maxCommits + " are listed.");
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
                                                 @NotNull VcsRoot root, @NotNull ApiCommit commit,
                                                 int maxChanges) throws VcsException {
        String parent = commit.firstParent();
        List<ApiChange> items = new ArrayList<>();
        // Other API errors must reach TeamCity, which tries again: a commit stored without its files is stored for good.
        try {
            boolean restricted = api.compare(repoId, parent, commit.id, change -> {
                if (items.size() < maxChanges) {
                    items.add(change);
                    return true;
                }
                // has_restricted_files comes after the items, so it is not read either.
                LOG.warn("Commit " + commit.id + " changes more than " + maxChanges + " paths. TeamCity lists only"
                        + " the first " + maxChanges + ", and does not know whether the token's user can read every"
                        + " file of the commit.");
                return false;
            });
            if (restricted) {
                LOG.warn("The token's user cannot read some files of commit " + commit.id
                        + ", so TeamCity does not list them.");
            }
        } catch (ApiTimeoutException e) {
            // Every check would time out on the same commit again and never get past it. Patches use
            // their own compare and still fail.
            LOG.warn("The file list of commit " + commit.id + " took too long to read, so TeamCity lists the commit"
                    + " without its files: " + e.getMessage());
            items.clear();
        }
        List<VcsChange> changes = ChangeMapper.vcsChanges(items, commit.id, parent);
        return new ModificationData(commit.date, changes, commit.message, commit.author, root, commit.id, commit.id);
    }

    @NotNull
    @Override
    public RepositoryStateData getCurrentState(@NotNull VcsRoot root) throws VcsException {
        return RepositoryStateData.createSingleVersionState(myVcs.getCurrentVersion(root));
    }
}
