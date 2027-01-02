package de.timscho.mccallgraphs.solve.start;

/** The disk has less room than a run needs. */
final class NoRoomException extends Exception {

    private static final long serialVersionUID = 1L;

    NoRoomException(final long free, final long needed) {
        super(free + " MB of disk are free, a run needs " + needed);
    }
}
