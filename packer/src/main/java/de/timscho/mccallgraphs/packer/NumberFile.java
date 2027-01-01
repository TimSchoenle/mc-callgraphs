package de.timscho.mccallgraphs.packer;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;

/**
 * Goes through a binary file of a graph once, from one form of its whole numbers to the other. The few texts among the
 * numbers are rows like those of a text file. Nothing is kept in memory but the row in work.
 */
final class NumberFile {
    /** No text in such a file is longer; a larger size is a damaged file. */
    private static final int LONGEST_TEXT = 1 << 24;

    private final PushbackInputStream in;
    private final OutputStream out;
    private final NumberForm from;
    private final NumberForm to;
    private final RowChange change;

    /** How many sets of contexts were spelled out so far in the calls. */
    private long sets;

    NumberFile(
            final InputStream in,
            final OutputStream out,
            final NumberForm from,
            final NumberForm to,
            final RowChange change) {
        this.in = new PushbackInputStream(in);
        this.out = out;
        this.from = from;
        this.to = to;
        this.change = change;
    }

    /** Copies the file of this name. Each name has its own shape, and one without a shape is refused. */
    void copy(final String name) throws IOException, PackException {
        this.row();
        switch (name) {
            case "calls.bin" -> {
                this.calls();
                this.row();
                this.requireEnd();
            }
            case "variables.bin" -> {
                this.variables();
                this.row();
                this.requireEnd();
            }
            case "heap.bin", "sets.bin" -> this.numbersToTheEnd();
            default -> throw new PackException(PackException.Code.UNKNOWN_FORM, "a file of numbers of no known kind");
        }
    }

    private void requireEnd() throws IOException {
        if (this.in.read() >= 0) {
            throw new IOException("a file of numbers that goes on behind its end");
        }
    }

    /** The last row counts as numbers here, as only the end of the file tells where it begins. */
    private void numbersToTheEnd() throws IOException {
        int next = this.in.read();
        while (next >= 0) {
            this.in.unread(next);
            this.number();
            next = this.in.read();
        }
    }

    /** The first row, or the last one of a file whose end is known by its numbers. */
    private void row() throws IOException, PackException {
        final ByteArrayOutputStream row = new ByteArrayOutputStream();
        int one = this.in.read();
        while (one != '\n') {
            if (one < 0 || row.size() > LONGEST_TEXT) {
                throw new EOFException("a file without its first or last row");
            }
            row.write(one);
            one = this.in.read();
        }
        this.out.write(this.changed(row.toByteArray()));
        this.out.write('\n');
    }

    /** The calls: two lists of texts, then for each method its places, for each place its targets. */
    private void calls() throws IOException, PackException {
        this.number();
        this.texts();
        this.texts();
        final long methods = this.number();
        for (long i = 0; i < methods; i++) {
            this.number();
            this.places();
        }
    }

    private void places() throws IOException, PackException {
        final long places = this.number();
        for (long i = 0; i < places; i++) {
            this.number();
            this.targets();
        }
    }

    private void targets() throws IOException, PackException {
        final long targets = this.number();
        for (long i = 0; i < targets; i++) {
            if (this.number() == 0) {
                this.text(); // a target that is on no list
            }
            if (this.number() == this.sets) {
                this.sets++; // a set is spelled out where it comes first
                this.groups(3);
            }
        }
    }

    /** The variables: for each method its name and its variables, for each variable its pairs. */
    private void variables() throws IOException, PackException {
        final long methods = this.number();
        for (long i = 0; i < methods; i++) {
            this.text();
            this.variablesOfMethod();
        }
    }

    private void variablesOfMethod() throws IOException {
        final long variables = this.number();
        for (long i = 0; i < variables; i++) {
            this.number();
            this.groups(2);
        }
    }

    /** A count and as many groups of numbers. */
    private void groups(final int size) throws IOException {
        final long numbers = this.number() * size;
        for (long i = 0; i < numbers; i++) {
            this.number();
        }
    }

    private void texts() throws IOException, PackException {
        final long texts = this.number();
        for (long i = 0; i < texts; i++) {
            this.text();
        }
    }

    private long number() throws IOException {
        final long value = this.from.read(this.in);
        this.to.write(value, this.out);
        return value;
    }

    private void text() throws IOException, PackException {
        final long size = this.from.read(this.in);
        if (size < 0 || size > LONGEST_TEXT) {
            throw new IOException("a text with a size that cannot be");
        }
        final byte[] text = this.in.readNBytes((int) size);
        if (text.length < size) {
            throw new EOFException("a file that ends inside a text");
        }
        final byte[] made = this.changed(text);
        this.to.write(made.length, this.out);
        this.out.write(made);
    }

    private byte[] changed(final byte[] text) throws PackException {
        return this.change.of(new String(text, StandardCharsets.ISO_8859_1)).getBytes(StandardCharsets.ISO_8859_1);
    }
}
