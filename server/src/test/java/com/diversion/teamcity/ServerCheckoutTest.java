package com.diversion.teamcity;

import com.diversion.teamcity.common.DirCleaner;

import com.diversion.teamcity.common.DvCheckout;
import jetbrains.buildServer.vcs.CheckoutRules;
import jetbrains.buildServer.vcs.VcsException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ServerCheckoutTest {

    private static final long DAY = TimeUnit.DAYS.toMillis(1);

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private final List<List<String>> commands = new ArrayList<>();

    @Test
    public void unusedCacheDirsAreDeletedButNotOthers() throws Exception {
        File caches = temp.newFolder("caches");
        long now = System.currentTimeMillis();
        File old = cacheDir(caches, "root-1-aaaa", now - 15 * DAY);
        File recent = cacheDir(caches, "root-2-bbbb", now - 13 * DAY);
        File notOurs = cacheDir(caches, "other", now - 30 * DAY);

        checkout(caches).deleteUnusedCacheDirs(now);

        assertFalse(old.exists());
        assertTrue(recent.exists());
        assertTrue(notOurs.exists());
    }

    @Test
    public void aCacheDirInUseIsNotDeleted() throws Exception {
        File caches = temp.newFolder("caches");
        long now = System.currentTimeMillis();
        File busy = cacheDir(caches, "root-3-cccc", now - 20 * DAY);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            ReentrantLock lock = ServerCheckout.lock(busy);
            lock.lock();
            try {
                locked.countDown();
                done.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                lock.unlock();
            }
        });
        holder.start();
        assertTrue(locked.await(10, TimeUnit.SECONDS));
        try {
            checkout(caches).deleteUnusedCacheDirs(now);
            assertTrue(busy.exists());
        } finally {
            done.countDown();
            holder.join();
        }
    }

    @Test
    public void aCheckoutRepairsUntilADownloadEndsWell() throws Exception {
        File caches = temp.newFolder("caches");
        List<Runnable> cleanups = new ArrayList<>();
        ServerCheckout checkout = new ServerCheckout(caches, runner(), cleanups::add);
        List<File> seen = new ArrayList<>();

        checkout.withCommit(DiversionCollectChangesPolicyTest.root(), CheckoutRules.DEFAULT, "dv.commit.5", seen::add);
        File dir = seen.get(0);
        assertTrue(commands.get(1).contains("--repair"));
        assertTrue(ServerCheckout.completeMarker(dir).isFile());
        assertTrue(System.currentTimeMillis() - dir.lastModified() < DAY);

        checkout.withCommit(DiversionCollectChangesPolicyTest.root(), CheckoutRules.DEFAULT, "dv.commit.6", seen::add);
        assertFalse(commands.get(3).contains("--repair"));
        // The cleanup is handed to the executor, not run on the build's thread, and queued once.
        assertEquals(1, cleanups.size());
    }

    @Test
    public void aDeletedDirIsRepairedAlthoughItsMarkerStays() throws Exception {
        File caches = temp.newFolder("caches");
        ServerCheckout checkout = new ServerCheckout(caches, runner(), work -> { });
        List<File> seen = new ArrayList<>();
        checkout.withCommit(DiversionCollectChangesPolicyTest.root(), CheckoutRules.DEFAULT, "dv.commit.5", seen::add);
        File dir = seen.get(0);
        assertTrue(ServerCheckout.completeMarker(dir).isFile());

        // An admin deletes the dir to free disk space; the marker next to it stays.
        DirCleaner.delete(dir.toPath());
        checkout.withCommit(DiversionCollectChangesPolicyTest.root(), CheckoutRules.DEFAULT, "dv.commit.6", d -> { });

        assertTrue(commands.get(3).contains("--repair"));
    }

    @Test
    public void aDirWithoutTheMarkerIsRepaired() throws Exception {
        File caches = temp.newFolder("caches");
        ServerCheckout checkout = new ServerCheckout(caches, runner(), work -> { });
        File dir = checkout.cacheDir(DiversionCollectChangesPolicyTest.root(), "dv.repo.1",
                java.util.Collections.singletonList("..."));
        assertTrue(new File(dir, "partly").mkdirs());

        checkout.withCommit(DiversionCollectChangesPolicyTest.root(), CheckoutRules.DEFAULT, "dv.commit.5", d -> { });

        assertTrue(commands.get(1).contains("--repair"));
    }

    @Test
    public void aFailedDownloadLeavesNoMarker() throws Exception {
        File caches = temp.newFolder("caches");
        ServerCheckout good = new ServerCheckout(caches, runner(), work -> { });
        List<File> seen = new ArrayList<>();
        good.withCommit(DiversionCollectChangesPolicyTest.root(), CheckoutRules.DEFAULT, "dv.commit.5", seen::add);
        File marker = ServerCheckout.completeMarker(seen.get(0));
        assertTrue(marker.isFile());

        ServerCheckout failing = new ServerCheckout(caches, (command, dir, env, secrets, output, what) -> {
            if (command.get(1).equals("download")) {
                throw new VcsException("network lost");
            }
            return "Logged in as acc-1\n";
        }, work -> { });
        try {
            failing.withCommit(DiversionCollectChangesPolicyTest.root(), CheckoutRules.DEFAULT, "dv.commit.6", d -> { });
            fail("expected VcsException");
        } catch (VcsException e) {
            assertTrue(e.getMessage().contains("network lost"));
        }
        assertFalse(marker.exists());
    }

    @Test
    public void theCleanupDeletesTheMarkerWithTheDir() throws Exception {
        File caches = temp.newFolder("caches");
        long now = System.currentTimeMillis();
        File old = cacheDir(caches, "root-1-aaaa", now - 15 * DAY);
        File marker = ServerCheckout.completeMarker(old);
        Files.write(marker.toPath(), new byte[0]);

        checkout(caches).deleteUnusedCacheDirs(now);

        assertFalse(old.exists());
        assertFalse(marker.exists());
    }

    @Test
    public void aBuildWaitingForTheLockStopsWhenInterrupted() throws Exception {
        File caches = temp.newFolder("caches");
        ServerCheckout checkout = new ServerCheckout(caches, runner(), work -> { });
        File dir = checkout.cacheDir(DiversionCollectChangesPolicyTest.root(), "dv.repo.1",
                java.util.Collections.singletonList("..."));
        ReentrantLock lock = ServerCheckout.lock(dir);
        lock.lock();
        try {
            AtomicReference<Throwable> thrown = new AtomicReference<>();
            Thread build = new Thread(() -> {
                try {
                    checkout.withCommit(DiversionCollectChangesPolicyTest.root(), CheckoutRules.DEFAULT, "dv.commit.5",
                            d -> { });
                } catch (Throwable t) {
                    thrown.set(t);
                }
            });
            build.start();
            long deadline = System.currentTimeMillis() + 10_000;
            while (!lock.hasQueuedThread(build) && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            build.interrupt();
            build.join(10_000);
            assertFalse(build.isAlive());
            assertTrue(String.valueOf(thrown.get()), thrown.get() instanceof VcsException);
            assertTrue(thrown.get().getMessage().contains("Stopped while waiting"));
            assertTrue(commands.isEmpty());
        } finally {
            lock.unlock();
        }
    }

    private DvCheckout.Runner runner() {
        return (command, dir, env, secrets, output, what) -> {
            commands.add(command);
            return command.get(1).equals("authenticate") ? "Logged in as acc-1\n" : "";
        };
    }

    private ServerCheckout checkout(File caches) {
        return new ServerCheckout(caches, runner(), work -> { });
    }

    private static File cacheDir(File caches, String name, long lastUsed) throws Exception {
        File dir = new File(caches, name);
        assertTrue(new File(dir, "sub").mkdirs());
        Files.write(new File(dir, "sub/file.txt").toPath(), new byte[]{1});
        assertTrue(dir.setLastModified(lastUsed));
        return dir;
    }
}
