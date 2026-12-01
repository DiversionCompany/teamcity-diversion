package com.diversion.teamcity.common;

import org.junit.Assume;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Skips tests that need a feature of the OS, and makes Windows junctions. */
final class TestOs {

    static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");

    private TestOs() {
    }

    static void assumeWindows() {
        Assume.assumeTrue("needs Windows", WINDOWS);
    }

    /** Windows lets only an admin, or a user in developer mode, make a symbolic link. */
    static void assumeSymlinks() throws IOException {
        Path dir = Files.createTempDirectory("symlink-check");
        try {
            Files.createSymbolicLink(dir.resolve("link"), dir.resolve("target"));
        } catch (IOException | UnsupportedOperationException e) {
            Assume.assumeNoException("this user cannot make symbolic links", e);
        } finally {
            Files.deleteIfExists(dir.resolve("link"));
            Files.delete(dir);
        }
    }

    /** Makes a Windows junction. Java has no API for it, and unlike a symbolic link it needs no admin. */
    static void junction(Path link, Path target) throws IOException, InterruptedException {
        String output = runCmd("mklink", "/J", link.toString(), target.toString());
        if (!Files.isDirectory(link)) {
            throw new IOException("mklink /J failed: " + output);
        }
    }

    /** Runs a cmd.exe command and returns its output. */
    static String runCmd(String... args) throws IOException, InterruptedException {
        String[] command = new String[args.length + 2];
        command[0] = "cmd";
        command[1] = "/c";
        System.arraycopy(args, 0, command, 2, args.length);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        process.getOutputStream().close();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (InputStream in = process.getInputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) >= 0) {
                bytes.write(buffer, 0, count);
            }
        }
        process.waitFor();
        return new String(bytes.toByteArray(), Charset.defaultCharset());
    }
}
