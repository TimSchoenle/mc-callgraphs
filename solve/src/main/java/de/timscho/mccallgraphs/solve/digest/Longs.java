package de.timscho.mccallgraphs.solve.digest;

import java.util.Arrays;

/** A list of numbers that needs eight bytes for each. */
final class Longs {

    private static final int FIRST_ROOM = 8;

    private long[] values = new long[FIRST_ROOM];
    private int size;

    void add(final long value) {
        if (this.size == this.values.length) {
            this.values = Arrays.copyOf(this.values, this.size + (this.size >> 1));
        }
        this.values[this.size++] = value;
    }

    int size() {
        return this.size;
    }

    long get(final int index) {
        return this.values[index];
    }

    /** Each value once, in rising order. */
    long[] distinct() {
        return Arrays.stream(this.values, 0, this.size).sorted().distinct().toArray();
    }
}
