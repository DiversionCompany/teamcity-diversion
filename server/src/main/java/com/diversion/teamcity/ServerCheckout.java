package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import com.diversion.teamcity.common.DirCleaner;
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
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Downloads commits with dv into a cache dir per VCS root and checkout rules on the TeamCity
 * server, for server-side checkout. A later download into the same dir applies only the changes.
 */
class ServerCheckout {

    private static final Logger LOG = Logger.getInstance(ServerCheckout.class.getName());

    static final String CACHE_DIR_PREFIX = "root-";
    /** A cache dir unused for this long is deleted: its root was deleted, or its rules changed. */
    static final long UNUSED_CACHE_MILLIS = TimeUnit.DAYS.toMillis(14);

    /** Work to do with the cache dir while it holds the commit. */
    interface CacheWork {
        void run(@NotNull File dir) throws VcsException;
    }

    // One lock per cache dir: a second build must not change files while a patch reads them, and
    // the cleanup must not delete a dir in use.
    private static final ConcurrentMap<String, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

    private final File cachesDir;
    private final DvCheckout.Runner runner;

    ServerCheckout(@NotNull File cachesDir, @NotNull DvCheckout.Runner runner) {
        this.cachesDir = cachesDir;
        this.runner = runner;
    }

    /** Downloads the commit into the root's cache dir, then runs the work while no other build changes the dir. */
    void withCommit(@NotNull VcsRoot root, @NotNull CheckoutRules rules, @NotNull String commitId,
                    @NotNull CacheWork work) throws VcsException {
        String repoId = DiversionSettings.repoId(root);
        String token = DiversionSettings.token(root);
        // The patch maps each path with the rules, so a rule with "=>" downloads its repo side.
        List<String> patterns = DvCli.sourcePatterns(rules);
        File dir = cacheDir(root, repoId, patterns);
        ReentrantLock lock = lock(dir);
        lock.lock();
        try {
            // A new or deleted dir: dv's record of an earlier download there must not be trusted.
            boolean repair = !dir.isDirectory();
            touch(dir);
            // Patches read every file, so TedFS stubs would be of no use here.
            DvCheckout.signInAndDownload(runner, DiversionSettings.dvExecutable(root), token,
                    DiversionSettings.trimToNull(root.getProperty(DiversionSettings.SERVER_ADDRESS)),
                    dir, repoId, commitId, patterns, repair, true,
                    line -> LOG.info("Diversion dv: " + line));
            work.run(dir);
            touch(dir);
        } finally {
            lock.unlock();
        }
        deleteUnusedCacheDirs(System.currentTimeMillis());
    }

    /**
     * One dir per root and pattern set: dv deletes files that left the patterns, so roots with
     * different checkout rules must not share a dir.
     */
    @NotNull
    File cacheDir(@NotNull VcsRoot root, @NotNull String repoId, @NotNull List<String> patterns) {
        return new File(cachesDir, CACHE_DIR_PREFIX + root.getId() + "-"
                + shortHash(repoId + "\n" + String.join("\n", patterns)));
    }

    /** Deletes cache dirs that no checkout used for {@link #UNUSED_CACHE_MILLIS}, and none that is in use. */
    void deleteUnusedCacheDirs(long nowMillis) {
        File[] dirs = cachesDir.listFiles();
        if (dirs == null) {
            return;
        }
        for (File dir : dirs) {
            if (!dir.getName().startsWith(CACHE_DIR_PREFIX) || !isUnused(dir, nowMillis)) {
                continue;
            }
            ReentrantLock lock = lock(dir);
            if (!lock.tryLock()) {
                continue;
            }
            try {
                // Checked again under the lock: a checkout may have used it since.
                if (isUnused(dir, nowMillis)) {
                    LOG.info("Diversion: deleting the cache dir " + dir + ", unused for 14 days");
                    DirCleaner.delete(dir.toPath());
                }
            } catch (VcsException e) {
                LOG.warn("Diversion: could not delete the unused cache dir " + dir + ": " + e.getMessage());
            } finally {
                lock.unlock();
            }
        }
    }

    private static boolean isUnused(@NotNull File dir, long nowMillis) {
        long lastUsed = dir.lastModified();
        return lastUsed != 0 && nowMillis - lastUsed > UNUSED_CACHE_MILLIS;
    }

    /** dv writes inside the dir without changing its time, so each checkout marks the dir as used. */
    private static void touch(@NotNull File dir) throws VcsException {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new VcsException("Could not create the cache dir " + dir);
        }
        if (!dir.setLastModified(System.currentTimeMillis())) {
            LOG.warn("Diversion: could not mark the cache dir " + dir + " as used");
        }
    }

    @NotNull
    static ReentrantLock lock(@NotNull File dir) {
        return LOCKS.computeIfAbsent(dir.getAbsolutePath(), key -> new ReentrantLock());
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
