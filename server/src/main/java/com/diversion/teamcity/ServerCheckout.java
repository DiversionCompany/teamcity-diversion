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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Downloads commits with dv into a cache dir per VCS root and checkout rules on the TeamCity
 * server, for server-side checkout. A later download into the same dir applies only the changes.
 */
class ServerCheckout {

    private static final Logger LOG = DiversionLog.LOG;

    static final String CACHE_DIR_PREFIX = "root-";
    /** A cache dir unused for this long is deleted: its root was deleted, or its rules changed. */
    static final long UNUSED_CACHE_MILLIS = TimeUnit.DAYS.toMillis(14);

    /** Work to do with the cache dir while it holds the commit. */
    interface CacheWork {
        void run(@NotNull File dir) throws VcsException;
    }

    /** Next to each cache dir; written only after a download into the dir ends well. */
    static final String COMPLETE_MARKER_SUFFIX = ".complete";

    // One lock per cache dir: a second build must not change files while a patch reads them, and
    // the cleanup must not delete a dir in use.
    private static final ConcurrentMap<String, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    // One cleanup at a time, never on a build's thread: deleting a large dir takes long.
    private static final ExecutorService CLEANUP = Executors.newSingleThreadExecutor(work -> {
        Thread thread = new Thread(work, "Diversion cache cleanup");
        thread.setDaemon(true);
        return thread;
    });

    private final File cachesDir;
    private final DvCheckout.Runner runner;
    private final Executor cleanupExecutor;
    private final AtomicBoolean cleanupQueued = new AtomicBoolean();

    ServerCheckout(@NotNull File cachesDir, @NotNull DvCheckout.Runner runner) {
        this(cachesDir, runner, CLEANUP);
    }

    ServerCheckout(@NotNull File cachesDir, @NotNull DvCheckout.Runner runner, @NotNull Executor cleanupExecutor) {
        this.cachesDir = cachesDir;
        this.runner = runner;
        this.cleanupExecutor = cleanupExecutor;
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
        try {
            lock.lockInterruptibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VcsException("Stopped while waiting for another checkout of the cache dir " + dir);
        }
        try {
            // Without the marker, the dir is new, partly deleted, or a download there never ended
            // well: dv's record of earlier downloads must not be trusted.
            File marker = completeMarker(dir);
            boolean repair = !marker.isFile() || !dir.isDirectory();
            deleteMarker(marker);
            // Patches read every file, so TedFS stubs would be of no use here.
            DvCheckout.signInAndDownload(runner, DiversionSettings.dvExecutable(root), token,
                    DiversionSettings.trimToNull(root.getProperty(DiversionSettings.SERVER_ADDRESS)),
                    dir, repoId, commitId, patterns, repair, true,
                    line -> LOG.info("Diversion dv: " + line));
            writeMarker(marker);
            touch(dir);
            work.run(dir);
        } finally {
            lock.unlock();
        }
        scheduleCleanup();
    }

    @NotNull
    static File completeMarker(@NotNull File dir) {
        return new File(dir.getParentFile(), dir.getName() + COMPLETE_MARKER_SUFFIX);
    }

    private void scheduleCleanup() {
        if (!cleanupQueued.compareAndSet(false, true)) {
            return;
        }
        try {
            cleanupExecutor.execute(() -> {
                cleanupQueued.set(false);
                deleteUnusedCacheDirs(System.currentTimeMillis());
            });
        } catch (RuntimeException e) {
            cleanupQueued.set(false);
            LOG.warn("Diversion: could not start the cache cleanup: " + e.getMessage());
        }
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
            if (!dir.isDirectory() || !dir.getName().startsWith(CACHE_DIR_PREFIX) || !isUnused(dir, nowMillis)) {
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
                    // The marker goes first: a delete that stops halfway leaves a dir that needs --repair.
                    Files.deleteIfExists(completeMarker(dir).toPath());
                    DirCleaner.delete(dir.toPath());
                }
            } catch (VcsException | IOException e) {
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

    private static void deleteMarker(@NotNull File marker) throws VcsException {
        try {
            Files.deleteIfExists(marker.toPath());
        } catch (IOException e) {
            throw new VcsException("Could not delete " + marker + ": " + e.getMessage(), e);
        }
    }

    private static void writeMarker(@NotNull File marker) throws VcsException {
        try {
            Files.write(marker.toPath(), new byte[0]);
        } catch (IOException e) {
            throw new VcsException("Could not write " + marker + ": " + e.getMessage(), e);
        }
    }

    /** dv writes inside the dir without changing its time, so each checkout marks the dir as used. */
    private static void touch(@NotNull File dir) {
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
