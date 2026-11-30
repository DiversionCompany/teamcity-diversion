package com.diversion.teamcity;

import jetbrains.buildServer.vcs.VcsRoot;
import org.jetbrains.annotations.NotNull;

/** A DiversionVcsSupport that runs every dv command on one fake executor. */
class FakeDvVcsSupport extends DiversionVcsSupport {
    final FakeDvExecutor executor = new FakeDvExecutor();

    @NotNull
    @Override
    DiversionCommandExecutor createExecutor(@NotNull VcsRoot root) {
        return executor;
    }
}
