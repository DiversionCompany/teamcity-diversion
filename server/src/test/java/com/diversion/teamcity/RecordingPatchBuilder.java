package com.diversion.teamcity;

import jetbrains.buildServer.vcs.patches.PatchBuilder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Records each patch operation as a line, with the content of written files. */
final class RecordingPatchBuilder implements PatchBuilder {
    final List<String> calls = new ArrayList<>();

    private static String path(File file) {
        return file.getPath().replace('\\', '/');
    }

    private static String content(InputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int count;
        while ((count = in.read(buffer)) >= 0) {
            bytes.write(buffer, 0, count);
        }
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }

    @Override
    public void deleteFile(File file, boolean b) {
        calls.add("delete " + path(file));
    }

    @Override
    public void deleteDirectory(File file, boolean b) {
        calls.add("delete dir " + path(file));
    }

    @Override
    public void createDirectory(File file) {
        calls.add("create dir " + path(file));
    }

    @Override
    public void renameFile(File from, File to, boolean b) {
        calls.add("rename " + path(from) + " " + path(to));
    }

    @Override
    public void renameDirectory(File from, File to, boolean b) {
        calls.add("rename dir " + path(from) + " " + path(to));
    }

    @Override
    public void setWorkingDirectory(File file, boolean b) {
    }

    @Override
    public void setLastModified(File file, long l) {
    }

    @Override
    public void changeOrCreateTextFile(File file, String mode, InputStream in, long length, byte[] lineSeparator) {
        calls.add("change text " + path(file) + " mode=" + mode);
    }

    @Override
    public void changeOrCreateBinaryFile(File file, String mode, InputStream in, long length) throws IOException {
        calls.add("change " + path(file) + " mode=" + mode + " = " + content(in));
    }

    @Override
    public void createBinaryFile(File file, String mode, InputStream in, long length) throws IOException {
        calls.add("create " + path(file) + " mode=" + mode + " = " + content(in));
    }

    @Override
    public void createTextFile(File file, String mode, InputStream in, long length, byte[] lineSeparator) {
        calls.add("create text " + path(file) + " mode=" + mode);
    }
}
