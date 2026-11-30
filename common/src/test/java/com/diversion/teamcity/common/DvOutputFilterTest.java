package com.diversion.teamcity.common;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DvOutputFilterTest {

    @Test
    public void progressKindMatchesDvProgressLines() {
        // dv starts the spinner line with a terminal "clear line" code.
        assertEquals("Sync in progress",
                DvOutputFilter.progressKind("\u001B[2KSync in progress (press Ctrl-C to stop waiting) |"));
        assertEquals("Inbound changes", DvOutputFilter.progressKind("Inbound changes:  0 / 14 (224.0kB / 4.5MB)"));
        assertEquals("Downloading ", DvOutputFilter.progressKind("  Downloading Content/Big1.uasset: 2.08% (64.0kB/3.0MB)"));
        assertEquals("active blob transfers", DvOutputFilter.progressKind("3 active blob transfers:"));
        assertEquals("Waiting ", DvOutputFilter.progressKind("Waiting Content/Big2.uasset: 0.00% (0B/3.0MB)"));
        assertEquals("Compressing ", DvOutputFilter.progressKind("Compressing Content/Big3.uasset: 10.00% (1.0MB/10.0MB)"));
        assertEquals("... and ", DvOutputFilter.progressKind("... and 12 more"));
        assertEquals("Last error", DvOutputFilter.progressKind("Last error: connection reset by peer"));
        assertEquals("The last clone attempt failed",
                DvOutputFilter.progressKind("The last clone attempt failed, retrying"));
    }

    @Test
    public void progressKindIgnoresOtherLines() {
        assertNull(DvOutputFilter.progressKind("Sync complete"));
        assertNull(DvOutputFilter.progressKind("Error: file is locked by another process"));
    }

    @Test
    public void acceptLogsEachProgressKindOncePerInterval() {
        AtomicLong now = new AtomicLong(1_000);
        DvOutputFilter filter = new DvOutputFilter(now::get);

        assertTrue(filter.accept("Inbound changes: 0 / 14"));
        assertTrue(filter.accept("Outbound changes: 0 / 3"));
        assertTrue(filter.accept("Cloning repository"));
        now.addAndGet(DvOutputFilter.PROGRESS_LOG_INTERVAL_MILLIS - 1);
        assertFalse(filter.accept("Inbound changes: 5 / 14"));
        assertTrue(filter.accept("Cloning repository"));
        now.addAndGet(1);
        assertTrue(filter.accept("Inbound changes: 9 / 14"));
    }

    @Test
    public void lastLinesKeepsTheTailIncludingSkippedLines() {
        DvOutputFilter filter = new DvOutputFilter(() -> 0L);
        for (int i = 0; i < DvOutputFilter.MAX_REPORTED_LINES + 5; i++) {
            filter.accept("Inbound changes: " + i);
        }

        String[] lines = filter.lastLines().split("\n");
        assertEquals(DvOutputFilter.MAX_REPORTED_LINES, lines.length);
        assertEquals("Inbound changes: 5", lines[0]);
        assertEquals("Inbound changes: " + (DvOutputFilter.MAX_REPORTED_LINES + 4), lines[lines.length - 1]);
    }
}
