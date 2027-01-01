package de.timscho.mccallgraphs.packer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Walks a file of numbers in its stored and its published form at once, by the form the solver writes. Every number must
 * be the same in both. It uses nothing of the writer, as a fault the two share would be seen by neither.
 */
final class SideBySide {
    private static final String LAST_ROW = "# end ";

    private final InputStream stored;
    private final InputStream published;
    private final List<String> texts = new ArrayList<>();

    private SideBySide(final InputStream stored, final InputStream published) {
        this.stored = new BufferedInputStream(stored);
        this.published = new BufferedInputStream(published);
    }

    /** The texts of the published file in their order; all its other bytes are the numbers of the stored one. */
    static List<String> texts(final String name, final InputStream stored, final InputStream published)
            throws IOException {
        final SideBySide both = new SideBySide(stored, published);
        row(both.stored);
        both.texts.add(row(both.published));
        switch (name) {
            case "calls.bin" -> both.calls();
            case "variables.bin" -> both.variables();
            case "heap.bin" -> {
                both.groups(3);
                both.groups(2);
                both.groups(2);
                both.lastRowAsNumbers();
            }
            case "sets.bin" -> {
                while (!both.isAtLastRow()) {
                    both.groups(1);
                }
                both.lastRowAsNumbers();
            }
            default -> throw new IllegalArgumentException(name);
        }
        assertThat(both.stored.read()).isNegative();
        assertThat(both.published.read()).isNegative();
        return both.texts;
    }

    private void calls() throws IOException {
        this.number();
        for (int list = 0; list < 2; list++) {
            for (long left = this.number(); left > 0; left--) {
                this.text();
            }
        }
        long sets = 0;
        for (long methods = this.number(); methods > 0; methods--) {
            this.number();
            for (long places = this.number(); places > 0; places--) {
                this.number();
                sets = this.targets(sets);
            }
        }
        row(this.stored);
        this.texts.add(row(this.published));
    }

    private long targets(final long before) throws IOException {
        long sets = before;
        for (long targets = this.number(); targets > 0; targets--) {
            if (this.number() == 0) {
                this.text();
            }
            if (this.number() == sets) {
                sets++;
                this.groups(3);
            }
        }
        return sets;
    }

    private void variables() throws IOException {
        for (long methods = this.number(); methods > 0; methods--) {
            this.text();
            for (long variables = this.number(); variables > 0; variables--) {
                this.number();
                this.groups(2);
            }
        }
        row(this.stored);
        this.texts.add(row(this.published));
    }

    private void groups(final int size) throws IOException {
        for (long left = this.number() * size; left > 0; left--) {
            this.number();
        }
    }

    private boolean isAtLastRow() throws IOException {
        this.stored.mark(LAST_ROW.length());
        final byte[] next = this.stored.readNBytes(LAST_ROW.length());
        this.stored.reset();
        return new String(next, StandardCharsets.ISO_8859_1).equals(LAST_ROW);
    }

    private void lastRowAsNumbers() throws IOException {
        final StringBuilder row = new StringBuilder();
        while (row.isEmpty() || row.charAt(row.length() - 1) != '\n') {
            row.append((char) this.number());
        }
        assertThat(row.toString()).matches(LAST_ROW + "[0-9]+\n");
    }

    private long number() throws IOException {
        final long value = this.ofStored();
        assertThat(this.ofPublished()).isEqualTo(value);
        return value;
    }

    /** Seven bits in each byte, the lowest first. */
    private long ofStored() throws IOException {
        long value = 0;
        int one = next(this.stored);
        int shift = 0;
        while (one > 127) {
            value |= (one & 127L) << shift;
            shift += 7;
            one = next(this.stored);
        }
        return value | (long) one << shift;
    }

    /** To the base of 96 with the bytes that are no letter, no digit and not 1; the later half says that it goes on. */
    private long ofPublished() throws IOException {
        long value = 0;
        long unit = 1;
        while (true) {
            final int one = next(this.published);
            assertThat(one == 1 || Character.toString(one).matches("[A-Za-z0-9]"))
                    .isFalse();
            final int digit =
                    one - (one > 1 ? 1 : 0) - (one > '9' ? 10 : 0) - (one > 'Z' ? 26 : 0) - (one > 'z' ? 26 : 0);
            value += digit % 96 * unit;
            if (digit < 96) {
                return value;
            }
            unit *= 96;
        }
    }

    private void text() throws IOException {
        this.stored.skipNBytes(this.ofStored());
        this.texts.add(new String(this.published.readNBytes((int) this.ofPublished()), StandardCharsets.ISO_8859_1));
    }

    private static String row(final InputStream in) throws IOException {
        final StringBuilder row = new StringBuilder();
        for (int one = next(in); one != '\n'; one = next(in)) {
            row.append((char) one);
        }
        return row.toString();
    }

    private static int next(final InputStream in) throws IOException {
        final int one = in.read();
        if (one < 0) {
            throw new EOFException();
        }
        return one;
    }
}
