package de.timscho.mccallgraphs.finish;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;
import org.jspecify.annotations.Nullable;

/** The rows of a packed text file of a run between its first and its last one. */
final class FactRows implements Closeable {
    private static final int BUFFER = 1 << 16;
    private static final String END = "# end ";

    private final BufferedReader in;
    private final String head;
    private long count;
    private @Nullable String row;

    FactRows(final InputStream packed) throws IOException {
        this.in = new BufferedReader(
                new InputStreamReader(new GZIPInputStream(packed, BUFFER), StandardCharsets.ISO_8859_1), BUFFER);
        final String first = this.in.readLine();
        if (first == null) {
            throw new IOException("a file of the run is empty");
        }
        this.head = first;
    }

    String head() {
        return this.head;
    }

    /** The row last read. */
    String row() {
        if (this.row == null) {
            throw new IllegalStateException("no row was read");
        }
        return this.row;
    }

    /** How many rows were read. */
    long count() {
        return this.count;
    }

    /** Reads the next row; false at the last one, which begins with this and the number of rows before it. */
    boolean next() throws IOException {
        this.row = this.in.readLine();
        if (this.row == null) {
            throw new IOException("a file of the run is cut off");
        }
        if (!this.row.startsWith(END)) {
            this.count++;
            return true;
        }
        if (!this.row.split(" ", -1)[2].equals(Long.toString(this.count)) || this.in.readLine() != null) {
            throw new IOException("a file of the run has other rows than its last one says");
        }
        return false;
    }

    @Override
    public void close() throws IOException {
        this.in.close();
    }
}
