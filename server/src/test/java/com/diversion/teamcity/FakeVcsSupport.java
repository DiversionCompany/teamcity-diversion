package com.diversion.teamcity;

import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.VcsRoot;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;

/** A DiversionVcsSupport that talks to a FakeApi. */
final class FakeVcsSupport {

    private FakeVcsSupport() {
    }

    static DiversionVcsSupport create(@NotNull DiversionApi api, @Nullable ServerCheckout checkout) {
        ServerCheckout serverCheckout = checkout != null ? checkout
                : new ServerCheckout(new File("unused"), (command, dir, env, secrets, output, what) -> {
                    throw new VcsException("dv must not run in this test");
                });
        return new DiversionVcsSupport(serverCheckout) {
            @NotNull
            @Override
            DiversionApi api(@NotNull VcsRoot root) {
                return api;
            }
        };
    }
}
