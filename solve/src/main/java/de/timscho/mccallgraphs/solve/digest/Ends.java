package de.timscho.mccallgraphs.solve.digest;

import java.util.Arrays;

/** What leads into each relay of a hub and out of it. There are millions, so they stand in two plain lists. */
final class Ends {

    private final Longs spots = new Longs();
    private final Longs places = new Longs();
    private long[] sorted = {};
    private int[] starts = {};

    /**
     * Adds a row.
     *
     * @param relay the index of the relay
     * @param isTarget false if the spot leads into the relay, true if the relay leads to it
     * @param spot the variable at the other end
     */
    void add(final int relay, final boolean isTarget, final long spot) {
        this.places.add(2L * relay + (isTarget ? 1 : 0));
        this.spots.add(spot);
    }

    int size() {
        return this.spots.size();
    }

    /** Puts the rows of each relay together; afterwards they can be asked for. */
    void sort(final int relays) {
        this.starts = new int[2 * relays + 1];
        for (int row = 0; row < this.places.size(); row++) {
            this.starts[(int) this.places.get(row) + 1]++;
        }
        for (int place = 1; place < this.starts.length; place++) {
            this.starts[place] += this.starts[place - 1];
        }
        final int[] next = this.starts.clone();
        this.sorted = new long[this.spots.size()];
        for (int row = 0; row < this.places.size(); row++) {
            this.sorted[next[(int) this.places.get(row)]++] = this.spots.get(row);
        }
    }

    long[] sources(final Relay relay) {
        return this.of(2 * relay.index());
    }

    long[] targets(final Relay relay) {
        return this.of(2 * relay.index() + 1);
    }

    private long[] of(final int place) {
        return Arrays.copyOfRange(this.sorted, this.starts[place], this.starts[place + 1]);
    }
}
