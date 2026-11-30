package com.diversion.teamcity;

import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A Diversion API in memory: one linear history, highest commit first, and canned compares. */
final class FakeApi implements DiversionApi {

    final List<ApiCommit> history = new ArrayList<>();
    final Map<String, List<ApiChange>> compares = new HashMap<>();
    final List<String> calls = new ArrayList<>();
    String branchHead = "dv.commit.1";
    boolean restricted;
    /** Set when a compare sink asked to stop before the last item. */
    boolean stoppedEarly;
    /** The commit whose compare times out after the first item, like a huge commit. */
    String timeoutFor;

    /** Adds commits to the history; give them highest first. Each one's parent is the next. */
    FakeApi history(long... numbers) {
        for (int i = 0; i < numbers.length; i++) {
            List<String> parents = i + 1 < numbers.length
                    ? Collections.singletonList("dv.commit." + numbers[i + 1]) : Collections.<String>emptyList();
            history.add(new ApiCommit("dv.commit." + numbers[i], numbers[i], parents, new Date(numbers[i] * 1000L),
                    "commit " + numbers[i], "Dev <dev@example.com>"));
        }
        return this;
    }

    FakeApi compare(@Nullable String base, @NotNull String other, ApiChange... changes) {
        compares.put(base + ".." + other, Arrays.asList(changes));
        return this;
    }

    @NotNull
    @Override
    public String branchHead(@NotNull String repoId, @NotNull String branchName) {
        calls.add("branchHead " + repoId + " " + branchName);
        return branchHead;
    }

    @NotNull
    @Override
    public List<ApiCommit> commits(@NotNull String repoId, @NotNull String startCommitId, int skip, int limit) {
        calls.add("commits " + startCommitId + " skip=" + skip + " limit=" + limit);
        long start = Long.parseLong(startCommitId.substring("dv.commit.".length()));
        List<ApiCommit> from = new ArrayList<>();
        for (ApiCommit commit : history) {
            if (commit.number <= start) {
                from.add(commit);
            }
        }
        return new ArrayList<>(from.subList(Math.min(skip, from.size()), Math.min(skip + limit, from.size())));
    }

    @Override
    public boolean compare(@NotNull String repoId, @Nullable String baseId, @NotNull String otherId,
                           @NotNull ChangeSink sink) throws VcsException {
        calls.add("compare " + baseId + ".." + otherId);
        if (otherId.equals(timeoutFor)) {
            throw new ApiTimeoutException("Read timed out", new java.net.SocketTimeoutException("Read timed out"));
        }
        List<ApiChange> changes = compares.get(baseId + ".." + otherId);
        if (changes == null) {
            throw new VcsException("The Diversion API answered 429 for /repos/" + repoId + "/compare.");
        }
        for (ApiChange change : changes) {
            if (!sink.accept(change)) {
                stoppedEarly = true;
                break;
            }
        }
        return restricted;
    }

    @NotNull
    @Override
    public byte[] fileContent(@NotNull String repoId, @NotNull String commitId, @NotNull String path) {
        calls.add("fileContent " + commitId + " " + path);
        return path.getBytes();
    }

    @Override
    public void createTag(@NotNull String repoId, @NotNull String name, @NotNull String commitId) {
        calls.add("createTag " + name + " " + commitId);
    }

    static ApiChange added(String path) {
        return new ApiChange(ApiChange.ADDED, null, new ApiChange.Entry(path, null, 33188));
    }

    static ApiChange deleted(String path) {
        return new ApiChange(ApiChange.DELETED, new ApiChange.Entry(path, null, 33188), null);
    }

    static ApiChange modified(String path) {
        return new ApiChange(ApiChange.MODIFIED, new ApiChange.Entry(path, null, 33188),
                new ApiChange.Entry(path, null, 33188));
    }

    static ApiChange renamed(String from, String to) {
        return new ApiChange(ApiChange.MODIFIED, new ApiChange.Entry(from, null, 33188),
                new ApiChange.Entry(to, from, 33188));
    }

    static ApiChange folder(int status, String path) {
        ApiChange.Entry entry = new ApiChange.Entry(path, null, ApiChange.MODE_TREE);
        return new ApiChange(status, status == ApiChange.ADDED ? null : entry, status == ApiChange.DELETED ? null : entry);
    }
}
