package com.diversion.teamcity;

import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** The Diversion API calls of the TeamCity server. {@link DiversionApiClient} makes them; tests fake them. */
interface DiversionApi {

    /** The head commit of the branch with exactly this name. */
    @NotNull
    String branchHead(@NotNull String repoId, @NotNull String branchName) throws VcsException;

    /**
     * One page of the history of {@code startCommitId}: that commit and the commits before it on
     * its branch and the branches it was made from, highest number first.
     */
    @NotNull
    List<ApiCommit> commits(@NotNull String repoId, @NotNull String startCommitId, int skip, int limit)
            throws VcsException;

    /**
     * Streams the differences between two commits to {@code sink}, every file under a new or
     * deleted folder included.
     *
     * @param baseId null for the empty tree
     * @return true when the API left out files that the token's user cannot read
     */
    boolean compare(@NotNull String repoId, @Nullable String baseId, @NotNull String otherId,
                    @NotNull ChangeSink sink) throws VcsException;

    /** The content of a file at a commit, at most {@code maxBytes} long. */
    @NotNull
    byte[] fileContent(@NotNull String repoId, @NotNull String commitId, @NotNull String path, int maxBytes)
            throws VcsException;

    void createTag(@NotNull String repoId, @NotNull String name, @NotNull String commitId) throws VcsException;

    interface ChangeSink {
        /** @return false to stop reading the compare */
        boolean accept(@NotNull ApiChange change) throws VcsException;
    }
}
