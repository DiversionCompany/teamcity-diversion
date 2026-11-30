package com.diversion.teamcity;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class DiversionCommandExecutorTest {

    @Test
    public void normalizeOutputJoinsWindowsLineEnds() {
        assertEquals("a\nb", DiversionCommandExecutor.normalizeOutput("a\r\nb\r\n"));
        assertEquals("a\n", DiversionCommandExecutor.normalizeOutput("a\n\n"));
        assertEquals("", DiversionCommandExecutor.normalizeOutput(""));
    }

    @Test
    public void normalizeOutputKeepsABareCarriageReturnInsideItsLine() {
        // A commit message must not be able to start a fake file or commit line.
        String output = "\tmessage\rD\tSource/Main.cpp\n\tmore\rcommit dv.commit.9 (dv.branch.1)\n";
        assertEquals("\tmessage\rD\tSource/Main.cpp\n\tmore\rcommit dv.commit.9 (dv.branch.1)",
                DiversionCommandExecutor.normalizeOutput(output));
    }
}
