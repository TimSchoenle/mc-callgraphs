package de.timscho.mccallgraphs.rules;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * The rows of a text file of a result, without the first and the last one. Only a line feed ends a row. A file without
 * its last row, or with another number of rows than it says, was cut off and is refused. The code counts in its own way,
 * which {@link Code} checks.
 */
final class Rows implements Closeable {
    private static final int BUFFER = 1 << 16;
    private static final String FIRST = "# raw ";
    private static final String LAST = "# end ";

    private final String name;
    private final InputStream in;
    private final List<String> head;
    private byte[] data = new byte[BUFFER];
    private int from;
    private int to = -1;
    private int filled;
    private long count;
    private List<String> end = List.of();

    private Rows(final String name, final InputStream in) throws IOException {
        this.name = name;
        this.in = in;
        if (!this.move() || !this.row().startsWith(FIRST)) {
            throw new IOException(name + " is no file of a result");
        }
        this.head = List.of(this.row().split(" ", -1));
    }

    static Rows open(final Path file) throws IOException {
        final InputStream in = new GZIPInputStream(Files.newInputStream(file), BUFFER);
        try {
            return new Rows(String.valueOf(file.getFileName()), in);
        } catch (final IOException e) {
            in.close();
            throw e;
        }
    }

    /** The cells of the first row: {@code # raw <format> <kind> <run>}. */
    List<String> head() {
        return this.head;
    }

    /** The cells of the last row, once {@link #next} has said that no row follows. */
    List<String> end() {
        return this.end;
    }

    /** Goes to the next row; false if there is none. */
    boolean next() throws IOException {
        if (!this.move()) {
            throw new IOException(this.name + " has no last row");
        }
        if (this.data[this.from] != '#' || this.from == this.to || !this.row().startsWith(LAST)) {
            this.count++;
            return true;
        }
        this.end = List.of(this.row().split(" ", -1));
        final boolean isCounted = this.end.size() == 3;
        if ((isCounted && !this.end.get(2).equals(Long.toString(this.count))) || this.move()) {
            throw new IOException(this.name + " has " + this.count + " rows, which is not what it says");
        }
        return false;
    }

    /** The row with one char for each byte. */
    String row() {
        return new String(this.data, this.from, this.to - this.from, StandardCharsets.ISO_8859_1);
    }

    /** The bytes that hold the row, from {@link #from} to before {@link #to}, until the next one is asked for. */
    byte[] data() {
        return this.data;
    }

    int from() {
        return this.from;
    }

    int to() {
        return this.to;
    }

    private boolean move() throws IOException {
        this.from = this.to + 1;
        int at = this.from;
        while (true) {
            while (at < this.filled) {
                if (this.data[at] == '\n') {
                    this.to = at;
                    return true;
                }
                at++;
            }
            at -= this.from;
            this.makeRoom();
            final int read = this.in.read(this.data, this.filled, this.data.length - this.filled);
            if (read < 0) {
                if (this.filled > 0) {
                    throw new IOException(this.name + " ends inside a row");
                }
                return false;
            }
            this.filled += read;
        }
    }

    private void makeRoom() {
        this.filled -= this.from;
        System.arraycopy(this.data, this.from, this.data, 0, this.filled);
        this.from = 0;
        if (this.filled == this.data.length) {
            this.data = Arrays.copyOf(this.data, this.filled * 2);
        }
    }

    @Override
    public void close() throws IOException {
        this.in.close();
    }
}
