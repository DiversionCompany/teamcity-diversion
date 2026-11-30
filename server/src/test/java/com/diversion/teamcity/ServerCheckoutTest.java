package com.diversion.teamcity;

import jetbrains.buildServer.vcs.CheckoutRules;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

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
    public void aCheckoutMarksItsDirAsUsedAndRepairsANewDir() throws Exception {
        File caches = temp.newFolder("caches");
        ServerCheckout checkout = checkout(caches);
        List<File> seen = new ArrayList<>();

        checkout.withCommit(DiversionCollectChangesPolicyTest.root(), CheckoutRules.DEFAULT, "dv.commit.5", seen::add);

        File dir = seen.get(0);
        assertTrue(System.currentTimeMillis() - dir.lastModified() < DAY);
        assertTrue(commands.get(1).contains("--repair"));

        assertTrue(dir.setLastModified(System.currentTimeMillis() - 20 * DAY));
        checkout.withCommit(DiversionCollectChangesPolicyTest.root(), CheckoutRules.DEFAULT, "dv.commit.6", seen::add);
        assertTrue(dir.exists());
        assertFalse(commands.get(3).contains("--repair"));
        assertEquals(dir, seen.get(1));
    }

    private ServerCheckout checkout(File caches) {
        return new ServerCheckout(caches, (command, dir, env, secrets, output, what) -> {
            commands.add(command);
            return command.get(1).equals("authenticate") ? "Logged in as acc-1\n" : "";
        });
    }

    private static File cacheDir(File caches, String name, long lastUsed) throws Exception {
        File dir = new File(caches, name);
        assertTrue(new File(dir, "sub").mkdirs());
        Files.write(new File(dir, "sub/file.txt").toPath(), new byte[]{1});
        assertTrue(dir.setLastModified(lastUsed));
        return dir;
    }
}
