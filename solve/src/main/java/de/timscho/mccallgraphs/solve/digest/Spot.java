package de.timscho.mccallgraphs.solve.digest;

import java.io.IOException;

/** A variable of a method in one context, as one number: 21 bits method, 21 bits variable, 22 bits context. */
final class Spot {

    private static final int CONTEXT_BITS = 22;
    private static final int VARIABLE_BITS = 21;
    private static final int METHOD_BITS = 21;
    private static final int PARTS = 4;

    private Spot() {}

    static long of(final int method, final int variable, final int context) throws IOException {
        if (method >>> METHOD_BITS != 0 || variable >>> VARIABLE_BITS != 0 || context >>> CONTEXT_BITS != 0) {
            throw new IOException("a variable with a number that is negative or too large");
        }
        return ((long) method << (VARIABLE_BITS + CONTEXT_BITS)) | ((long) variable << CONTEXT_BITS) | context;
    }

    /** Another variable of the same method in the same context. */
    static long at(final long spot, final int variable) {
        return (spot & ~((long) ((1 << VARIABLE_BITS) - 1) << CONTEXT_BITS)) | ((long) variable << CONTEXT_BITS);
    }

    static int method(final long spot) {
        return (int) (spot >>> (VARIABLE_BITS + CONTEXT_BITS));
    }

    static int variable(final long spot) {
        return (int) (spot >>> CONTEXT_BITS) & ((1 << VARIABLE_BITS) - 1);
    }

    static int context(final long spot) {
        return (int) spot & ((1 << CONTEXT_BITS) - 1);
    }

    /** As the rows of the flows write it. */
    static String text(final long spot) {
        return "v:" + method(spot) + ":" + variable(spot) + ":" + context(spot);
    }

    /**
     * Reads what {@link #text} writes.
     *
     * @throws IOException if it is no variable
     */
    static long read(final String text) throws IOException {
        final String[] parts = text.split(":", -1);
        if (parts.length != PARTS || !parts[0].equals("v")) {
            throw new IOException("no variable where there must be one");
        }
        return of(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
    }
}
