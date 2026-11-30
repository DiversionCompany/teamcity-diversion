package com.diversion.teamcity.common;

import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Runs dv and passes its output on line by line, with repeated progress lines thinned out by {@link DvOutputFilter}. */
public final class DvProcess {

    /** Where the output lines go: the build log on an agent, the server log on the server. */
    public interface Output {
        void line(@NotNull String line);
    }

    private static final int MAX_KEPT_OUTPUT_CHARS = 64 * 1024;
    /** A longer "line" is passed on in parts, so output without a newline cannot fill the memory. */
    private static final int MAX_LINE_BYTES = 64 * 1024;

    private DvProcess() {
    }

    /** A dv command that runs longer is stopped. A clean download of a very large repo takes hours. */
    public static final long TIMEOUT_MILLIS = TimeUnit.HOURS.toMillis(4);
    /** After dv ends, a process it started may keep the output open; the build must not wait for it. */
    private static final long OUTPUT_DRAIN_MILLIS = 30_000;

    // ProcessHandle exists from Java 9; the plugin compiles for Java 8, so it is called by reflection.
    @Nullable
    private static final Method TO_HANDLE;
    @Nullable
    private static final Method DESCENDANTS;
    @Nullable
    private static final Method DESTROY_FORCIBLY;

    static {
        Method toHandle = null;
        Method descendants = null;
        Method destroyForcibly = null;
        try {
            Class<?> processHandle = Class.forName("java.lang.ProcessHandle");
            toHandle = Process.class.getMethod("toHandle");
            descendants = processHandle.getMethod("descendants");
            destroyForcibly = processHandle.getMethod("destroyForcibly");
        } catch (ReflectiveOperationException e) {
            toHandle = null; // Java 8
        }
        TO_HANDLE = toHandle;
        DESCENDANTS = descendants;
        DESTROY_FORCIBLY = destroyForcibly;
    }

    /**
     * Runs the command and waits for it to end. When the calling thread is interrupted (TeamCity
     * stops a build that way) or {@link #TIMEOUT_MILLIS} passes, dv is stopped.
     *
     * @param secrets values that never reach the output, the log or an error message
     * @param what    what the command does, for the error message: "sign in to Diversion"
     * @return the output, at most the first 64K characters, with the secrets hidden
     * @throws VcsException when dv cannot start, ends with an exit code other than 0, or is stopped
     */
    @NotNull
    public static String run(@NotNull List<String> command, @NotNull File workingDir,
                             @NotNull Map<String, String> env, @NotNull List<String> secrets,
                             @NotNull Output output, @NotNull String what) throws VcsException {
        return run(command, workingDir, env, secrets, output, what, TIMEOUT_MILLIS);
    }

    @NotNull
    static String run(@NotNull List<String> command, @NotNull File workingDir, @NotNull Map<String, String> env,
                      @NotNull List<String> secrets, @NotNull Output output, @NotNull String what,
                      long timeoutMillis) throws VcsException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).directory(workingDir);
        builder.environment().putAll(env);
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new VcsException("Could not " + what + ": cannot run " + command.get(0) + ". Install the Diversion CLI"
                    + " or set the Diversion executable of the VCS root. " + DvCli.hide(String.valueOf(e.getMessage()), secrets));
        }
        Lines lines = new Lines(secrets, output);
        AtomicReference<IOException> readError = new AtomicReference<>();
        // A blocked read cannot be interrupted, so the output is read on its own thread.
        Thread reader = new Thread(() -> {
            try (InputStream stdout = process.getInputStream()) {
                readLines(stdout, lines);
            } catch (IOException e) {
                readError.set(e);
            }
        }, "dv output: " + what);
        reader.setDaemon(true);
        try {
            // dv must fail, not wait, when it asks a question.
            process.getOutputStream().close();
            reader.start();
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                throw new VcsException("dv did not " + what + " within " + duration(timeoutMillis) + ", so it was"
                        + " stopped. Last output lines:\n" + lines.lastLines());
            }
            reader.join(OUTPUT_DRAIN_MILLIS);
            if (readError.get() != null) {
                throw new VcsException("Could not " + what + ": reading the output of dv failed. "
                        + DvCli.hide(String.valueOf(readError.get().getMessage()), secrets));
            }
            int exitCode = process.exitValue();
            if (exitCode != 0) {
                throw new VcsException("Could not " + what + " (dv exit code " + exitCode + "). Last output lines:\n"
                        + lines.lastLines());
            }
            return lines.kept();
        } catch (IOException e) {
            throw new VcsException("Could not " + what + ": " + DvCli.hide(String.valueOf(e.getMessage()), secrets));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VcsException("Stopped while waiting for dv to " + what + ". dv was stopped too.");
        } finally {
            if (process.isAlive()) {
                destroyTree(process);
            }
        }
    }

    /**
     * Stops the process and every process it started. Without this, a child of dv keeps running
     * after a timeout or a stopped build. Java 8 has no API for child processes, so there only the
     * process itself stops.
     */
    static void destroyTree(@NotNull Process process) {
        // Read the children first: once their parent ends, they are no longer its descendants.
        List<Object> descendants = descendants(process);
        process.destroyForcibly();
        for (Object handle : descendants) {
            try {
                DESTROY_FORCIBLY.invoke(handle);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // The child ended already, or the OS does not let us stop it.
            }
        }
    }

    @NotNull
    private static List<Object> descendants(@NotNull Process process) {
        if (TO_HANDLE == null) {
            return Collections.emptyList();
        }
        try {
            Stream<?> handles = (Stream<?>) DESCENDANTS.invoke(TO_HANDLE.invoke(process));
            return handles.collect(Collectors.<Object>toList());
        } catch (ReflectiveOperationException | RuntimeException e) {
            return Collections.emptyList();
        }
    }

    @NotNull
    private static String duration(long millis) {
        long hours = TimeUnit.MILLISECONDS.toHours(millis);
        return hours > 0 && TimeUnit.HOURS.toMillis(hours) == millis ? hours + " hours" : millis + " ms";
    }

    /**
     * Splits the output on "\n" only, and drops one "\r" before it. A bare "\r" is not a line end:
     * otherwise a commit message or file name with "\r" could add a line that looks like dv output.
     */
    static void readLines(@NotNull InputStream in, @NotNull Output sink) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) >= 0) {
            for (int i = 0; i < count; i++) {
                byte b = buffer[i];
                if (b == '\n') {
                    sink.line(decode(line, true));
                    line.reset();
                } else {
                    line.write(b);
                    if (line.size() >= MAX_LINE_BYTES) {
                        sink.line(decode(line, false));
                        line.reset();
                    }
                }
            }
        }
        if (line.size() > 0) {
            sink.line(decode(line, true));
        }
    }

    @NotNull
    private static String decode(@NotNull ByteArrayOutputStream line, boolean dropCarriageReturn) {
        byte[] bytes = line.toByteArray();
        int length = bytes.length;
        if (dropCarriageReturn && length > 0 && bytes[length - 1] == '\r') {
            length--;
        }
        return new String(bytes, 0, length, StandardCharsets.UTF_8);
    }

    private static final class Lines implements Output {
        private final List<String> secrets;
        private final Output output;
        private final DvOutputFilter filter = new DvOutputFilter(System::currentTimeMillis);
        private final StringBuilder kept = new StringBuilder();

        Lines(@NotNull List<String> secrets, @NotNull Output output) {
            this.secrets = secrets;
            this.output = output;
        }

        // The reader thread writes; the waiting thread reads after a timeout or the end.
        synchronized String lastLines() {
            return filter.lastLines();
        }

        synchronized String kept() {
            return kept.toString();
        }

        @Override
        public synchronized void line(@NotNull String raw) {
            String line = DvCli.hide(raw, secrets);
            if (kept.length() < MAX_KEPT_OUTPUT_CHARS) {
                kept.append(line).append('\n');
            }
            if (filter.accept(line)) {
                output.line(line);
            }
        }
    }
}
