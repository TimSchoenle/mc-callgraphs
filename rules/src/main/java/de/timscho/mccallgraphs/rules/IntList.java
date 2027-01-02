package de.timscho.mccallgraphs.rules;

import java.util.Arrays;

/** Whole numbers in the order they were added. */
final class IntList {
    private int[] values = new int[4];
    private int size;

    void add(final int value) {
        if (this.size == this.values.length) {
            this.values = Arrays.copyOf(this.values, this.size * 2);
        }
        this.values[this.size] = value;
        this.size++;
    }

    /** Adds the value unless it was the last one added. */
    void addNew(final int value) {
        if (this.size == 0 || this.values[this.size - 1] != value) {
            this.add(value);
        }
    }

    int size() {
        return this.size;
    }

    int get(final int place) {
        return this.values[place];
    }
}
