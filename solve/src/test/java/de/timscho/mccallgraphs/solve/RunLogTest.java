package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

/** The lines of a run are read by its checks, so they arrive whole, at the start of a line and without anything before them. */
@ResourceLock(Resources.SYSTEM_OUT)
@ResourceLock(Resources.SYSTEM_ERR)
class RunLogTest {

    @Test
    void aLineGoesOutAsItIs() {
        final PrintStream before = System.out;
        final ByteArrayOutputStream written = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream(written, true, StandardCharsets.UTF_8)) {
            System.setOut(out);
            RunLog.line("RAW2 FAULT two objects of one text: a");
            RunLog.text("whole\n");
        } finally {
            System.setOut(before);
        }

        assertThat(written.toString(StandardCharsets.UTF_8))
                .isEqualTo("RAW2 FAULT two objects of one text: a" + System.lineSeparator() + "whole\n");
    }

    @Test
    void anErrorGoesToTheErrorStream() {
        final PrintStream before = System.err;
        final ByteArrayOutputStream written = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream(written, true, StandardCharsets.UTF_8)) {
            System.setErr(out);
            RunLog.error("no room");
        } finally {
            System.setErr(before);
        }

        assertThat(written.toString(StandardCharsets.UTF_8)).isEqualTo("no room" + System.lineSeparator());
    }
}
