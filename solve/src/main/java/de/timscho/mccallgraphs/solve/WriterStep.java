package de.timscho.mccallgraphs.solve;

import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/**
 * One step of the writing after the solve. It says when it begins and when it ends and on which thread, so that two runs
 * can be compared step by step; a step without an end is the one that failed.
 */
final class WriterStep {
    private final String name;
    private final long started = System.nanoTime();

    private WriterStep(final String name) {
        this.name = name;
    }

    /** Begins a step. */
    static WriterStep begin(final String name) {
        say("begin", name, "");
        return new WriterStep(name);
    }

    /** Ends the step. */
    void end() {
        say("end", this.name, " | " + (System.nanoTime() - this.started) / 1_000_000 + " ms");
    }

    private static void say(final String what, final String name, final String more) {
        RunLog.line("STEP " + what + " | " + name + " | "
                + LocalTime.now(ZoneId.systemDefault()).truncatedTo(ChronoUnit.MILLIS) + " | "
                + Thread.currentThread().getName() + more);
    }
}
