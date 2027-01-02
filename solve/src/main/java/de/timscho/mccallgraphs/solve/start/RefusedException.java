package de.timscho.mccallgraphs.solve.start;

import java.util.List;

/** A step cannot go on. The faults may name parts of the game, so they belong into a file and not on the console. */
final class RefusedException extends Exception {

    private static final long serialVersionUID = 1L;

    private final List<String> faults;

    RefusedException(final String fault) {
        this(List.of(fault));
    }

    RefusedException(final List<String> faults) {
        super(String.join(System.lineSeparator(), faults));
        if (faults.isEmpty()) {
            throw new IllegalArgumentException("refused without a fault");
        }
        this.faults = List.copyOf(faults);
    }

    List<String> faults() {
        return this.faults;
    }
}
