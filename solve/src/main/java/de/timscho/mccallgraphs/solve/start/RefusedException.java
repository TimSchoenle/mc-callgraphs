package de.timscho.mccallgraphs.solve.start;

import java.util.List;
import java.util.stream.Collectors;

/** A step cannot go on. The faults may name parts of the game, so they belong into a file and not on the console. */
final class RefusedException extends Exception {

    private static final long serialVersionUID = 1L;

    private final transient List<Fault> faults;

    RefusedException(final Fault.Kind kind, final String fault) {
        this(kind, List.of(fault));
    }

    RefusedException(final Fault.Kind kind, final List<String> faults) {
        this(faults.stream().map(fault -> new Fault(kind, fault)).toList());
    }

    RefusedException(final List<Fault> faults) {
        super(faults.stream().map(Fault::text).collect(Collectors.joining(System.lineSeparator())));
        if (faults.isEmpty()) {
            throw new IllegalArgumentException("refused without a fault");
        }
        this.faults = List.copyOf(faults);
    }

    List<Fault> faults() {
        return this.faults;
    }
}
