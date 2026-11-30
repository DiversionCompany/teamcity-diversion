package com.diversion.teamcity;

import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.vcs.VcsChange;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Turns tree compare items into file edits, the way {@code dv show --name-status} reads them:
 * ADDED is "A", DELETED is "D", MODIFIED is "M", or "R" when the path changed. A rename becomes a
 * removal of the old path plus an addition of the new one.
 */
final class ChangeMapper {

    private static final Logger LOG = Logger.getInstance(ChangeMapper.class.getName());

    enum Kind { REMOVE, ADD, CHANGE }

    /** One edit to the checkout dir. A folder edit has {@code folder} set. */
    static final class Edit {
        @NotNull
        final Kind kind;
        @NotNull
        final String path;
        final boolean folder;

        Edit(@NotNull Kind kind, @NotNull String path, boolean folder) {
            this.kind = kind;
            this.path = path;
            this.folder = folder;
        }

        @Override
        public String toString() {
            return kind + (folder ? " folder " : " ") + path;
        }
    }

    private ChangeMapper() {
    }

    /**
     * The edits of compare items, removals first: a patch applied in order then never deletes a
     * file that a rename swap or chain (a -> b, b -> c) adds back. Unsafe paths are dropped.
     */
    @NotNull
    static List<Edit> edits(@NotNull List<ApiChange> changes) {
        List<RawEdit> raw = new ArrayList<>();
        for (ApiChange change : changes) {
            addEdits(change, raw);
        }
        markFoldersWithoutMode(raw);
        List<Edit> removals = new ArrayList<>();
        List<Edit> writes = new ArrayList<>();
        for (RawEdit edit : raw) {
            if (!DiversionPaths.isSafeRelativePath(edit.path)) {
                LOG.warn("Diversion: skipping unsafe path from the API: " + edit.path);
                continue;
            }
            Edit result = new Edit(edit.kind, edit.path, edit.folder);
            (edit.kind == Kind.REMOVE ? removals : writes).add(result);
        }
        removals.addAll(writes);
        return removals;
    }

    /** The file changes of one commit for TeamCity. Folders are left out: they are not files to patch. */
    @NotNull
    static List<VcsChange> vcsChanges(@NotNull List<ApiChange> changes, @NotNull String commitId,
                                      @Nullable String parentId) {
        List<VcsChange> result = new ArrayList<>();
        for (Edit edit : edits(changes)) {
            if (edit.folder) {
                continue;
            }
            switch (edit.kind) {
                case REMOVE:
                    result.add(vcsChange(VcsChange.Type.REMOVED, edit.path, parentId, null));
                    break;
                case ADD:
                    result.add(vcsChange(VcsChange.Type.ADDED, edit.path, null, commitId));
                    break;
                default:
                    result.add(vcsChange(VcsChange.Type.CHANGED, edit.path, parentId, commitId));
                    break;
            }
        }
        return result;
    }

    @NotNull
    private static VcsChange vcsChange(@NotNull VcsChange.Type type, @NotNull String path,
                                       @Nullable String before, @Nullable String after) {
        return new VcsChange(type, type.name().toLowerCase() + ": " + path, path, path, before, after);
    }

    private static void addEdits(@NotNull ApiChange change, @NotNull List<RawEdit> out) {
        ApiChange.Entry base = change.base;
        ApiChange.Entry other = change.other;
        if (base == null && other == null) {
            return;
        }
        ApiChange.Entry either = other != null ? other : base;
        switch (change.status) {
            case ApiChange.ADDED:
                out.add(new RawEdit(Kind.ADD, either.path, either.mode));
                break;
            case ApiChange.DELETED: {
                ApiChange.Entry removed = base != null ? base : other;
                out.add(new RawEdit(Kind.REMOVE, removed.path, removed.mode));
                break;
            }
            case ApiChange.MODIFIED: {
                int baseMode = base != null ? base.mode : either.mode;
                int otherMode = other != null ? other.mode : baseMode;
                String oldPath = renamedFrom(base, other);
                if (oldPath != null) {
                    out.add(new RawEdit(Kind.REMOVE, oldPath, baseMode));
                    out.add(new RawEdit(Kind.ADD, other.path, otherMode));
                } else if (isFolder(baseMode) != isFolder(otherMode)) {
                    // A file became a folder, or the other way around.
                    out.add(new RawEdit(Kind.REMOVE, either.path, baseMode));
                    out.add(new RawEdit(Kind.ADD, either.path, otherMode));
                } else {
                    out.add(new RawEdit(Kind.CHANGE, either.path, otherMode));
                }
                break;
            }
            default:
                // INTACT: nothing changed at this path.
                break;
        }
    }

    /** The old path of a moved item, or null. Same rules as dv's writeNameStatus. */
    @Nullable
    private static String renamedFrom(@Nullable ApiChange.Entry base, @Nullable ApiChange.Entry other) {
        if (other == null) {
            return null;
        }
        if (other.prevPath != null && !other.prevPath.isEmpty() && !other.prevPath.equals(other.path)) {
            return other.prevPath;
        }
        if (base != null && !base.path.equals(other.path)) {
            return base.path;
        }
        return null;
    }

    private static boolean isFolder(int mode) {
        return mode == ApiChange.MODE_TREE;
    }

    /**
     * For items the API sent without a mode, decide folders per side, as for dv show output: a
     * removed path is a folder when other removed paths are under it, an added path when other
     * added or changed paths are under it. So "D dir/a.txt" + "A dir" keeps the new file "dir".
     */
    private static void markFoldersWithoutMode(@NotNull List<RawEdit> edits) {
        Set<String> removedFolders = new HashSet<>();
        Set<String> writtenFolders = new HashSet<>();
        for (RawEdit edit : edits) {
            addParentFolders(edit.path, edit.kind == Kind.REMOVE ? removedFolders : writtenFolders);
        }
        for (RawEdit edit : edits) {
            if (edit.mode != ApiChange.MODE_UNKNOWN) {
                continue;
            }
            switch (edit.kind) {
                case REMOVE:
                    edit.folder = removedFolders.contains(edit.path);
                    break;
                case ADD:
                    edit.folder = writtenFolders.contains(edit.path);
                    break;
                default:
                    edit.folder = removedFolders.contains(edit.path) || writtenFolders.contains(edit.path);
                    break;
            }
        }
    }

    private static void addParentFolders(@NotNull String path, @NotNull Set<String> folders) {
        for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
            folders.add(path.substring(0, slash));
        }
    }

    private static final class RawEdit {
        final Kind kind;
        final String path;
        final int mode;
        boolean folder;

        RawEdit(Kind kind, String path, int mode) {
            this.kind = kind;
            this.path = path;
            this.mode = mode;
            this.folder = isFolder(mode);
        }
    }
}
