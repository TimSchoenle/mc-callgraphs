package de.timscho.mccallgraphs.packer;

import java.util.ArrayList;
import java.util.List;

/** The checksums that stand in the rows of a graph: a row gives the place in this list. */
final class Digests {
    private final List<String> all;

    Digests(final List<String> known) {
        this.all = new ArrayList<>(known);
    }

    /** The number of a checksum, which is added if it is new. */
    int number(final String digest) {
        final int known = this.all.indexOf(digest);
        if (known >= 0) {
            return known;
        }
        this.all.add(digest);
        return this.all.size() - 1;
    }

    List<String> all() {
        return List.copyOf(this.all);
    }
}
