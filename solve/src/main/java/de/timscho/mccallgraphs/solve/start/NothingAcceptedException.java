package de.timscho.mccallgraphs.solve.start;

/** Nobody has accepted a graph of this version and side, so there is nothing to compare a run with. */
final class NothingAcceptedException extends Exception {

    private static final long serialVersionUID = 1L;

    NothingAcceptedException() {
        super("nobody has accepted a graph of this version, so nothing was compared");
    }
}
