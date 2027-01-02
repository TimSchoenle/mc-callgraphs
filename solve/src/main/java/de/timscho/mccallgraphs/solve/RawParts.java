package de.timscho.mccallgraphs.solve;

import java.io.BufferedOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;

/**
 * A file of statements in parts, so that none passes the limit of a committed file. The first part has the plain name ({@code code.txt.gz}), the
 * next ones {@code code-2.txt.gz} and so on. A new part begins with the first class after the compressed size of the part has passed
 * {@link #PART}; methods come in the byte order of their keys, so a class is never divided. Each part has the first line with its own name and ends with
 * {@code # end <methods> <statements> next} or, the last one, {@code # end <methods> <statements> last}.
 */
final class RawParts implements AutoCloseable {
    /** Compressed bytes after which the next class begins a new part; system property {@code tai.raw2.part} for tests. */
    static final long PART = Long.getLong("tai.raw2.part", 36_000_000L);
    /** No part may be larger: what a class and the buffers add stays far below the difference. */
    static final long LIMIT = 40_000_000L;

    private final Path directory;
    private final String name;
    private int part = 1;
    private Counted file;
    private OutputStream out;
    private String owner = "";
    private long methods;
    private long statements;

    RawParts(final Path directory, final String name) throws IOException {
        this.directory = directory;
        this.name = name;
        this.open();
    }

    /** Before the first row of a method: here a new part may begin. */
    void method(final String key) throws IOException {
        final String next = key.substring(0, key.indexOf('#'));
        if (!next.equals(this.owner) && this.file.written >= PART) {
            this.end("next");
            this.part++;
            this.open();
        }
        this.owner = next;
        this.methods++;
    }

    void statement(final String row) throws IOException {
        this.statements++;
        this.print(row);
    }

    void print(final String row) throws IOException {
        this.out.write(RawFacts2.utf8(row));
    }

    @Override
    public void close() throws IOException {
        this.end("last");
    }

    private void open() throws IOException {
        final String own = this.part == 1 ? this.name : this.name + "-" + this.part;
        this.file = new Counted(
                new BufferedOutputStream(Files.newOutputStream(this.directory.resolve(own + ".txt.gz")), 1 << 16));
        this.out = new BufferedOutputStream(new GZIPOutputStream(this.file, 1 << 16), 1 << 16);
        this.print(RawFacts2.head(own));
    }

    private void end(final String what) throws IOException {
        this.print(RawFacts2.END + this.methods + " " + this.statements + " " + what + "\n");
        this.out.close();
        this.methods = 0;
        this.statements = 0;
        if (this.file.written > LIMIT) {
            throw new IOException(
                    this.name + " part " + this.part + " has " + this.file.written + " bytes, more than " + LIMIT);
        }
    }

    /** Counts the compressed bytes. */
    private static final class Counted extends FilterOutputStream {
        private long written;

        Counted(final OutputStream out) {
            super(out);
        }

        @Override
        public void write(final int one) throws IOException {
            this.out.write(one);
            this.written++;
        }

        @Override
        public void write(final byte[] bytes, final int from, final int count) throws IOException {
            this.out.write(bytes, from, count);
            this.written += count;
        }
    }
}
