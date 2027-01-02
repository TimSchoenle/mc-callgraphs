package de.timscho.mccallgraphs.solve.digest;

import java.util.Collections;
import java.util.SortedMap;
import java.util.TreeMap;

/** What is wrong, by its kind. The kinds are fixed texts of this program and never hold a name of the game. */
final class Faults {

    private final SortedMap<String, Long> counts = new TreeMap<>();

    void add(final String kind, final long count) {
        if (count != 0) {
            this.counts.merge(kind, count, Long::sum);
        }
    }

    SortedMap<String, Long> counts() {
        return Collections.unmodifiableSortedMap(this.counts);
    }
}
