package de.timscho.mccallgraphs.solve;

import pascal.taie.analysis.graph.callgraph.CallKind;

/** The numbers of the call kinds in a stored result. They are written down here, so that another order in Tai-e changes no stored byte. */
final class CallKinds {
    private CallKinds() {}

    /**
     * The number a stored result holds for a call kind.
     *
     * @param kind the call kind
     * @return its number, from 0 to 5
     */
    static int number(final CallKind kind) {
        return switch (kind) {
            case INTERFACE -> 0;
            case VIRTUAL -> 1;
            case SPECIAL -> 2;
            case STATIC -> 3;
            case DYNAMIC -> 4;
            case OTHER -> 5;
        };
    }

    /**
     * The call kind a stored number stands for.
     *
     * @param number the number a stored result holds
     * @return the call kind
     * @throws IllegalArgumentException if no call kind has the number
     */
    static CallKind of(final int number) {
        return switch (number) {
            case 0 -> CallKind.INTERFACE;
            case 1 -> CallKind.VIRTUAL;
            case 2 -> CallKind.SPECIAL;
            case 3 -> CallKind.STATIC;
            case 4 -> CallKind.DYNAMIC;
            case 5 -> CallKind.OTHER;
            default -> throw new IllegalArgumentException("no call kind has the number " + number);
        };
    }
}
