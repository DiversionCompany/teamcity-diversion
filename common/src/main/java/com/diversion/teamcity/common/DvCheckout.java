package com.diversion.teamcity.common;

import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Signs dv in with the API token and downloads a commit into a dir, like the Jenkins checkout step. */
public final class DvCheckout {

    /** Runs a dv command; tests replace it. */
    public interface Runner {
        @NotNull
        String run(@NotNull List<String> command, @NotNull File workingDir, @NotNull Map<String, String> env,
                   @NotNull List<String> secrets, @NotNull DvProcess.Output output, @NotNull String what)
                throws VcsException;
    }

    public static final Runner PROCESS_RUNNER = DvProcess::run;

    private DvCheckout() {
    }

    /**
     * @param repair    ask dv to check every file again, for a clean checkout
     * @param fullFiles write every file in full, never as a TedFS stub
     */
    public static void signInAndDownload(@NotNull Runner runner, @NotNull String dv, @NotNull String token,
                                         @Nullable String serverAddress, @NotNull File dir, @NotNull String repoId,
                                         @NotNull String commitId, @NotNull List<String> patterns,
                                         boolean repair, boolean fullFiles, @NotNull DvProcess.Output output)
            throws VcsException {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new VcsException("Could not create the dir " + dir.getAbsolutePath());
        }
        List<String> secrets = Collections.singletonList(token);
        Map<String, String> env = new HashMap<>();
        env.put("DIVERSION_NO_PROMPT", "1");

        List<String> signIn = DvCli.authenticate(dv, token, serverAddress);
        output.line("Running: " + DvCli.forLog(signIn, secrets));
        String signInOutput = runner.run(signIn, dir, env, secrets, output, "sign in to Diversion");
        String accountId = DvCli.accountId(signInOutput);
        if (accountId != null) {
            env.put("DIVERSION_ACCOUNT_ID", accountId);
        }

        List<String> download = DvCli.download(dv, dir, repoId, commitId, patterns, repair, fullFiles);
        output.line("Running: " + DvCli.forLog(download, secrets));
        runner.run(download, dir, env, secrets, output, "download " + commitId);
    }
}
