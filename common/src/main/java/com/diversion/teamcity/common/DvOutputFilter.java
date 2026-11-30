package com.diversion.teamcity.common;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Chooses which dv output lines go to the build log, and keeps the last lines for an error
 * message. Without a terminal, dv reprints its sync progress block every 200 ms, so each kind
 * of progress line is logged at most once per interval.
 */
final class DvOutputFilter {

    static final long PROGRESS_LOG_INTERVAL_MILLIS = 30_000;
    static final int MAX_REPORTED_LINES = 50;

    // The lines dv prints while it waits for a sync or downloads; each one is reprinted on every refresh.
    private static final String[] PROGRESS_PREFIXES = {
            "Sync in progress", "Local workspace is syncing", "Inbound changes", "Outbound changes",
            "Queued filesystem events", "Currently syncing", "Downloading ", "Uploading ",
            "Waiting ", "Compressing ", "... and ", "Last error", "The last clone attempt failed"
    };
    private static final Pattern TERMINAL_CODES = Pattern.compile("\u001B\\[[0-9;]*[A-Za-z]");
    private static final Pattern ACTIVE_TRANSFERS = Pattern.compile("^\\d+ active blob transfers");

    private final LongSupplier clock;
    private final Deque<String> lastLines = new ArrayDeque<>();
    private final Map<String, Long> lastLoggedMillis = new HashMap<>();

    DvOutputFilter(LongSupplier clock) {
        this.clock = clock;
    }

    /** Record the line for the error message, and return true when it should be logged. */
    boolean accept(String line) {
        lastLines.addLast(line);
        if (lastLines.size() > MAX_REPORTED_LINES) {
            lastLines.removeFirst();
        }
        String kind = progressKind(line);
        if (kind == null) {
            return true;
        }
        long now = clock.getAsLong();
        Long last = lastLoggedMillis.get(kind);
        if (last != null && now - last < PROGRESS_LOG_INTERVAL_MILLIS) {
            return false;
        }
        lastLoggedMillis.put(kind, now);
        return true;
    }

    /** The last lines dv printed, logged or not. */
    String lastLines() {
        return String.join("\n", lastLines);
    }

    /** The kind of a dv progress line, or null when the line is not progress. */
    static String progressKind(String line) {
        // dv starts some progress lines with a terminal "clear line" code.
        String trimmed = TERMINAL_CODES.matcher(line).replaceAll("").trim();
        for (String prefix : PROGRESS_PREFIXES) {
            if (trimmed.startsWith(prefix)) {
                return prefix;
            }
        }
        return ACTIVE_TRANSFERS.matcher(trimmed).find() ? "active blob transfers" : null;
    }
}
