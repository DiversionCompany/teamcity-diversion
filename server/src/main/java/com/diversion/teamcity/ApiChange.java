package com.diversion.teamcity;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** One item of the Diversion API's tree compare: a path that differs between two commits. */
final class ApiChange {

    // ObjectStatus in the API
    static final int ADDED = 2;
    static final int MODIFIED = 3;
    static final int DELETED = 4;

    // FileMode in the API: Unix modes. 0 means the API sent no mode.
    static final int MODE_UNKNOWN = 0;
    static final int MODE_TREE = 16877;
    /** A submodule: another repo mounted at this path. dv download skips it. */
    static final int MODE_SUBMODULE = 57344;

    final int status;
    @Nullable
    final Entry base;
    @Nullable
    final Entry other;

    ApiChange(int status, @Nullable Entry base, @Nullable Entry other) {
        this.status = status;
        this.base = base;
        this.other = other;
    }

    /** One side of the change: the file or folder in the base commit or in the other commit. */
    static final class Entry {
        @NotNull
        final String path;
        /** Set on the other side when the item was moved or renamed. */
        @Nullable
        final String prevPath;
        final int mode;

        Entry(@NotNull String path, @Nullable String prevPath, int mode) {
            this.path = path;
            this.prevPath = prevPath;
            this.mode = mode;
        }
    }
}
