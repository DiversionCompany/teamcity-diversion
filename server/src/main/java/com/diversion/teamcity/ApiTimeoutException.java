package com.diversion.teamcity;

import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;

/** The Diversion API sent no data for longer than the read timeout. */
final class ApiTimeoutException extends VcsException {
    private static final long serialVersionUID = 1L;

    ApiTimeoutException(@NotNull String message, @NotNull Throwable cause) {
        super(message, cause);
    }
}
