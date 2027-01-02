package de.timscho.mccallgraphs.solve.digest;

import java.util.Collection;

/** How many rows there are and the sum of their marks modulo 2^128: the order of the rows has no influence. */
final class RowSum {

    private long count;
    private long high;
    private long low;

    static RowSum of(final Collection<Mark> marks) {
        final RowSum sum = new RowSum();
        marks.forEach(sum::add);
        return sum;
    }

    void add(final Mark mark) {
        this.count++;
        this.low += mark.low();
        final int carry = Long.compareUnsigned(this.low, mark.low()) < 0 ? 1 : 0;
        this.high += mark.high() + carry;
    }

    /** The count and the sum as 32 hexadecimal digits. */
    String text() {
        return this.count + " " + new Mark(this.high, this.low).text();
    }
}
