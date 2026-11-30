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

    private static final Logger LOG = DiversionLog.LOG;

    enum Kind { REMOVE, ADD, CHANGE }

    /** One edit to the checkout dir. A folder edit has {@code folder} set. */
    static final class Edit {
        @NotNull
        final Kind kind;
        @NotNull
        final String path;
        /** The API's file mode, or {@link ApiChange#MODE_UNKNOWN}. */
        final int mode;
        boolean folder;

        Edit(@NotNull Kind kind, @NotNull String path, int mode) {
            this.kind = kind;
            this.path = path;
            this.mode = mode;
            this.folder = mode == ApiChange.MODE_TREE;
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
        List<Edit> all = new ArrayList<>();
        for (ApiChange change : changes) {
            addEdits(change, all);
        }
        markFoldersWithoutMode(all);
        List<Edit> removals = new ArrayList<>();
        List<Edit> writes = new ArrayList<>();
        for (Edit edit : all) {
            if (edit.mode == ApiChange.MODE_SUBMODULE) {
                // No file to write or remove: dv download skips submodules too.
                continue;
            }
            if (!DiversionPaths.isSafeRelativePath(edit.path)) {
                LOG.warn("Diversion: skipping unsafe path from the API: " + edit.path);
                continue;
            }
            (edit.kind == Kind.REMOVE ? removals : writes).add(edit);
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

    private static void addEdits(@NotNull ApiChange change, @NotNull List<Edit> out) {
        ApiChange.Entry base = change.base;
        ApiChange.Entry other = change.other;
        if (base == null && other == null) {
            return;
        }
        ApiChange.Entry either = other != null ? other : base;
        switch (change.status) {
            case ApiChange.ADDED:
                out.add(new Edit(Kind.ADD, either.path, either.mode));
                break;
            case ApiChange.DELETED: {
                ApiChange.Entry removed = base != null ? base : other;
                out.add(new Edit(Kind.REMOVE, removed.path, removed.mode));
                break;
            }
            case ApiChange.MODIFIED: {
                int baseMode = base != null ? base.mode : either.mode;
                int otherMode = other != null ? other.mode : baseMode;
                String oldPath = renamedFrom(base, other);
                if (oldPath != null) {
                    out.add(new Edit(Kind.REMOVE, oldPath, baseMode));
                    out.add(new Edit(Kind.ADD, other.path, otherMode));
                } else if (isFolder(baseMode) != isFolder(otherMode)) {
                    // A file became a folder, or the other way around.
                    out.add(new Edit(Kind.REMOVE, either.path, baseMode));
                    out.add(new Edit(Kind.ADD, either.path, otherMode));
                } else {
                    out.add(new Edit(Kind.CHANGE, either.path, otherMode));
                }
                break;
            }
            default:
                // INTACT: nothing changed at this path.
                break;
        }
    }

    /**
     * The old path of a moved item, or null. Like dv download's changesSince: with a base item, its
     * path is the old one. prev_path counts only without a base item, because it can name a move
     * older than the compared range, whose old path is a live file again.
     */
    @Nullable
    private static String renamedFrom(@Nullable ApiChange.Entry base, @Nullable ApiChange.Entry other) {
        if (other == null) {
            return null;
        }
        if (base != null) {
            return base.path.equals(other.path) ? null : base.path;
        }
        if (other.prevPath != null && !other.prevPath.isEmpty() && !other.prevPath.equals(other.path)) {
            return other.prevPath;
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
    private static void markFoldersWithoutMode(@NotNull List<Edit> edits) {
        Set<String> removedFolders = new HashSet<>();
        Set<String> writtenFolders = new HashSet<>();
        for (Edit edit : edits) {
            addParentFolders(edit.path, edit.kind == Kind.REMOVE ? removedFolders : writtenFolders);
        }
        for (Edit edit : edits) {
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
}
