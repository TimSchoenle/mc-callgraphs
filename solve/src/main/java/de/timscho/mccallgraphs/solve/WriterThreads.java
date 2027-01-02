package de.timscho.mccallgraphs.solve;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Which parts of the writing after the solve run on a thread of their own: all, except those that the system property
 * {@link #ONE_THREAD} names, separated by commas. It is there to track a difference down to one of them and goes away once
 * a full solve written with all threads is accepted.
 */
final class WriterThreads {

    /** The system property. */
    static final String ONE_THREAD = "raw2.one-thread";

    /** The system property for the threads that make the rows of the flows, {@value #FLOWS} if it is not set; the file is the same with any number. */
    static final String FLOW_THREADS = "raw2.flow-threads";

    private static final int FLOWS = 5;
    /** The threads that make the rows of the flows and those that pack them, together; one packs in any case. */
    private static final int MOST = 8;

    /** The parts. */
    enum Part {
        /** The raw facts, beside the solved export and the call graph. */
        FACTS,
        /** The calls, the open places and the decided calls, beside the flows; only if the facts have a thread. */
        CALLS,
        /** The reach from the main thread, beside the graph's edges. */
        REACH
    }

    /** The parts that ran on a thread of their own since the last {@link #check}. */
    private static final Set<Part> RAN = Collections.synchronizedSet(EnumSet.noneOf(Part.class));

    private WriterThreads() {}

    /** Whether a part has a thread of its own. */
    static boolean isBeside(final Part part) {
        return !named().contains(part);
    }

    /**
     * Refuses before the solve what would be known only after it: a word that names no part, and an order of the plugins in which the raw facts cannot run beside the call graph though nobody
     * said that they shall not. The writer would then do everything on one thread and only be slower.
     *
     * @param plugins the names of the solver's plugins in their order
     * @throws IllegalArgumentException if a word names no part, or the threads of the flows are no number from 1 to 8
     * @throws IllegalStateException if the call graph is written, but not by the plugin directly behind the raw facts
     */
    static void check(final List<?> plugins) {
        RAN.clear();
        final int flows = flows();
        final Set<Part> named = named();
        final boolean isGraphWritten = plugins.contains(CallGraphDump.class.getName());
        if (!named.contains(Part.FACTS)
                && plugins.contains(RawFacts2.class.getName())
                && isGraphWritten
                && !isGraphNext(plugins)) {
            throw new IllegalStateException("REFUSED: the raw facts cannot have a thread of their own, for "
                    + CallGraphDump.class.getSimpleName() + " does not stand directly behind "
                    + RawFacts2.class.getSimpleName() + " in the list of plugins; change the order, or say -D"
                    + ONE_THREAD + "=facts");
        }
        RunLog.line("STEP threads | asked for: "
                + (isGraphWritten ? EnumSet.complementOf(EnumSet.copyOf(named)) : "none, no call graph is written")
                + " | for the flows: " + flows);
    }

    /**
     * How many threads may make the rows of the flows.
     *
     * @param isExported whether the solved export was written. Without it the solver may lack entries of calls, and who asks for one makes it ({@link RawPlaces#edges}): that is for one thread.
     */
    static int flows(final boolean isExported) {
        return isExported ? flows() : 1;
    }

    /** How many threads are asked for to make the rows of the flows. */
    static int flows() {
        final int threads = Integer.parseInt(System.getProperty(FLOW_THREADS, Integer.toString(FLOWS)));
        if (threads < 1 || threads > MOST) {
            throw new IllegalArgumentException(FLOW_THREADS + " is no number from 1 to " + MOST + ": " + threads);
        }
        return threads;
    }

    /** How many threads pack the flows beside so many that make the rows. */
    static int packers(final int flows) {
        return Math.max(1, MOST - flows);
    }

    /** Whether the plugin behind the raw facts writes the call graph, and so waits for them. */
    static boolean isGraphNext(final List<?> plugins) {
        final int next = plugins.indexOf(RawFacts2.class.getName()) + 1;
        return next > 0
                && next < plugins.size()
                && CallGraphDump.class.getName().equals(plugins.get(next));
    }

    /** A part starts on a thread of its own. */
    static void started(final Part part) {
        RAN.add(part);
    }

    /** Says which parts had a thread of their own and which had none, whatever was asked for. */
    static String told() {
        final Set<Part> ran = EnumSet.noneOf(Part.class);
        synchronized (RAN) {
            ran.addAll(RAN);
        }
        return "STEP threads | had one of their own: " + ran + " | had none: "
                + EnumSet.complementOf(EnumSet.copyOf(ran));
    }

    private static Set<Part> named() {
        final Set<Part> parts = EnumSet.noneOf(Part.class);
        for (final String one : System.getProperty(ONE_THREAD, "").split(",", -1)) {
            if (!one.isBlank()) {
                parts.add(Part.valueOf(one.strip().toUpperCase(Locale.ROOT)));
            }
        }
        return parts;
    }
}
