package com.diversion.teamcity;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Date;
import java.util.List;

/** A commit as the Diversion API lists it. */
final class ApiCommit {
    @NotNull
    final String id;
    final long number;
    /** The first parent is the commit before this one on its branch. */
    @NotNull
    final List<String> parents;
    @NotNull
    final Date date;
    @NotNull
    final String message;
    /** "Full Name <email>", as TeamCity shows VCS user names. */
    @NotNull
    final String author;

    ApiCommit(@NotNull String id, long number, @NotNull List<String> parents, @NotNull Date date,
              @NotNull String message, @NotNull String author) {
        this.id = id;
        this.number = number;
        this.parents = parents;
        this.date = date;
        this.message = message;
        this.author = author;
    }

    @Nullable
    String firstParent() {
        return parents.isEmpty() ? null : parents.get(0);
    }
}
