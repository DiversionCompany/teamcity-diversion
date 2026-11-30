package com.diversion.teamcity.common;

import jetbrains.buildServer.vcs.VcsException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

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

    /**
     * Runs the command and waits for it to end.
     *
     * @param secrets values that never reach the output, the log or an error message
     * @param what    what the command does, for the error message: "sign in to Diversion"
     * @return the output, at most the first 64K characters, with the secrets hidden
     * @throws VcsException when dv cannot start or ends with an exit code other than 0
     */
    @NotNull
    public static String run(@NotNull List<String> command, @Nullable File workingDir,
                             @NotNull Map<String, String> env, @NotNull List<String> secrets,
                             @NotNull Output output, @NotNull String what) throws VcsException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        if (workingDir != null) {
            builder.directory(workingDir);
        }
        builder.environment().putAll(env);
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new VcsException("Could not " + what + ": cannot run " + command.get(0) + ". Install the Diversion CLI"
                    + " or set the Diversion executable of the VCS root. " + DvCli.hide(String.valueOf(e.getMessage()), secrets));
        }
        try {
            // dv must fail, not wait, when it asks a question.
            process.getOutputStream().close();
            Lines lines = new Lines(secrets, output);
            readLines(process.getInputStream(), lines);
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                throw new VcsException("Could not " + what + " (dv exit code " + exitCode + "). Last output lines:\n"
                        + lines.filter.lastLines());
            }
            return lines.kept.toString();
        } catch (IOException e) {
            throw new VcsException("Could not " + what + ": reading the output of dv failed. "
                    + DvCli.hide(String.valueOf(e.getMessage()), secrets));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VcsException("Stopped while waiting for dv to " + what);
        } finally {
            if (process.isAlive()) {
                process.destroy();
            }
        }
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
        final DvOutputFilter filter = new DvOutputFilter(System::currentTimeMillis);
        final StringBuilder kept = new StringBuilder();

        Lines(@NotNull List<String> secrets, @NotNull Output output) {
            this.secrets = secrets;
            this.output = output;
        }

        @Override
        public void line(@NotNull String raw) {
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
