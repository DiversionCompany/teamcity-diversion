package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import com.diversion.teamcity.common.DvCheckout;
import com.diversion.teamcity.common.DvCli;
import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.vcs.CheckoutRules;
import jetbrains.buildServer.vcs.VcsException;
import jetbrains.buildServer.vcs.VcsRoot;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Downloads commits with dv into a cache dir per VCS root on the TeamCity server, for
 * server-side checkout. A later download into the same dir applies only the changes.
 */
class ServerCheckout {

    private static final Logger LOG = Logger.getInstance(ServerCheckout.class.getName());

    /** Work to do with the cache dir while it holds the commit. */
    interface CacheWork {
        void run(@NotNull File dir) throws VcsException;
    }

    // One lock per cache dir: a second build must not change files while a patch reads them.
    private static final ConcurrentMap<String, Object> LOCKS = new ConcurrentHashMap<>();

    private final File cachesDir;
    private final DvCheckout.Runner runner;

    ServerCheckout(@NotNull File cachesDir, @NotNull DvCheckout.Runner runner) {
        this.cachesDir = cachesDir;
        this.runner = runner;
    }

    /** Downloads the commit into the root's cache dir, then runs the work while no other build changes the dir. */
    void withCommit(@NotNull VcsRoot root, @NotNull CheckoutRules rules, @NotNull String commitId,
                    @NotNull CacheWork work) throws VcsException {
        String repoId = DiversionCollectChangesPolicy.repoId(root);
        String token = DiversionSettings.trimToNull(root.getProperty(DiversionSettings.API_TOKEN));
        if (token == null) {
            throw new VcsException("The VCS root has no Diversion API token. Set it in the VCS root settings.");
        }
        List<String> patterns = patterns(rules);
        File dir = cacheDir(root, repoId, patterns);
        Object lock = LOCKS.computeIfAbsent(dir.getAbsolutePath(), key -> new Object());
        synchronized (lock) {
            // Patches read every file, so TedFS stubs would be of no use here.
            DvCheckout.signInAndDownload(runner,
                    DiversionSettings.dvExecutable(root.getProperty(DiversionSettings.DV_EXECUTABLE)),
                    token, DiversionSettings.trimToNull(root.getProperty(DiversionSettings.SERVER_ADDRESS)),
                    dir, repoId, commitId, patterns, false, true,
                    line -> LOG.info("Diversion dv: " + line));
            work.run(dir);
        }
    }

    /** Server-side, the checkout rules are applied to each path, so a rule with "=>" is fine here. */
    @NotNull
    static List<String> patterns(@NotNull CheckoutRules rules) {
        try {
            return DvCli.downloadPatterns(rules);
        } catch (DvCli.UnsupportedRulesException e) {
            return Collections.singletonList(DvCli.WHOLE_REPO);
        }
    }

    /**
     * One dir per root and pattern set: dv deletes files that left the patterns, so roots with
     * different checkout rules must not share a dir.
     */
    @NotNull
    File cacheDir(@NotNull VcsRoot root, @NotNull String repoId, @NotNull List<String> patterns) {
        return new File(cachesDir, "root-" + root.getId() + "-" + shortHash(repoId + "\n" + String.join("\n", patterns)));
    }

    @NotNull
    private static String shortHash(@NotNull String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
