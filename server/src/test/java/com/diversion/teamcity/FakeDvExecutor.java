package com.diversion.teamcity;

import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Returns canned dv output, records what was asked, and fails like dv for an unknown commit. */
class FakeDvExecutor extends DiversionCommandExecutor {
    final Map<String, String> showOutput = new HashMap<>();
    final List<String> checkouts = new ArrayList<>();
    final List<Integer> logSizes = new ArrayList<>();
    String logOutput = "";
    String branchHead = "dv.commit.1";

    FakeDvExecutor() {
        super("dv", null);
    }

    @NotNull
    @Override
    public String getCommitChanges(@NotNull String commitId) throws VcsException {
        String output = showOutput.get(commitId);
        if (output == null) {
            throw new VcsException("dv show failed for " + commitId);
        }
        return output;
    }

    @NotNull
    @Override
    public String getLog(int maxResults) {
        logSizes.add(maxResults);
        return logOutput;
    }

    @NotNull
    @Override
    public String getBranchHead(@NotNull String branchName) {
        return branchHead;
    }

    @Override
    public void checkout(@NotNull String ref, boolean discardChanges) {
        checkouts.add(ref);
    }

    @Override
    public void update() {
    }
}
