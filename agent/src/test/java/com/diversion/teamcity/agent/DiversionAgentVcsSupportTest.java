package com.diversion.teamcity.agent;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class DiversionAgentVcsSupportTest {

    @Test
    public void progressKindMatchesDvProgressLines() {
        // dv starts the spinner line with a terminal "clear line" code.
        assertEquals("Sync in progress",
                DiversionAgentVcsSupport.progressKind("\u001B[2KSync in progress (press Ctrl-C to stop waiting) |"));
        assertEquals("Inbound changes", DiversionAgentVcsSupport.progressKind("Inbound changes:  0 / 14 (224.0kB / 4.5MB)"));
        assertEquals("Downloading ", DiversionAgentVcsSupport.progressKind("  Downloading Content/Big1.uasset: 2.08% (64.0kB/3.0MB)"));
        assertEquals("active blob transfers", DiversionAgentVcsSupport.progressKind("3 active blob transfers:"));
    }

    @Test
    public void progressKindIgnoresOtherLines() {
        assertNull(DiversionAgentVcsSupport.progressKind("Sync complete"));
        assertNull(DiversionAgentVcsSupport.progressKind("Error: file is locked by another process"));
    }
}
