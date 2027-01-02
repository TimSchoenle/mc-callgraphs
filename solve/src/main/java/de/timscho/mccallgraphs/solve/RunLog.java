package de.timscho.mccallgraphs.solve;

import java.io.PrintStream;

/**
 * The lines a run writes about itself. They are data: the checks after a run read them from its log and refuse one they
 * do not know, so each stands alone, whole and at once, without the time and the name a logger puts before it.
 */
final class RunLog {

    private RunLog() {}

    /** Writes one line. */
    static void line(final String text) {
        out().println(text);
    }

    /** Writes one line to the error stream. */
    static void error(final String text) {
        failures().println(text);
    }

    /** Writes text that has its line ends already. */
    static void text(final String text) {
        out().print(text);
    }

    private static PrintStream out() {
        return System.out;
    }

    private static PrintStream failures() {
        return System.err;
    }
}
