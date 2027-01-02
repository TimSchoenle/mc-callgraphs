package de.timscho.mccallgraphs.rules;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;

/**
 * A binary file of a result: whole numbers with seven bits in each byte, the lowest first, and texts with their size in
 * front. It is read in pieces, as unpacked it can have some hundred megabytes.
 */
final class Numbers implements Closeable {
    private static final int BUFFER = 1 << 16;

    /** The last row is {@code # end <bytes between the first and the last row>}. */
    private static final int LONGEST_END = 32;

    private final String name;
    private final InputStream in;
    private byte[] data = new byte[BUFFER];
    private int at;
    private int filled;
    private long read;

    private Numbers(final String name, final InputStream in) throws IOException {
        this.name = name;
        this.in = in;
        int sign = this.next();
        while (sign != '\n') {
            sign = this.next();
        }
        this.read = 0;
    }

    static Numbers open(final Path file) throws IOException {
        final InputStream in = new GZIPInputStream(Files.newInputStream(file), BUFFER);
        try {
            return new Numbers(String.valueOf(file.getFileName()), in);
        } catch (final IOException e) {
            in.close();
            throw e;
        }
    }

    int number() throws IOException {
        long value = 0;
        for (int shift = 0; shift < Integer.SIZE; shift += 7) {
            final int one = this.next();
            value |= (one & 127L) << shift;
            if (one < 128) {
                return Math.toIntExact(value);
            }
        }
        throw new IOException(this.name + " has a number that is too large");
    }

    /** A text with one char for each byte. */
    String text() throws IOException {
        final int size = this.number();
        if (!this.has(size)) {
            throw new IOException(this.name + " ends inside a text");
        }
        final String text = new String(this.data, this.at, size, StandardCharsets.ISO_8859_1);
        this.at += size;
        this.read += size;
        return text;
    }

    /** Whether only the last row is left. Its first byte alone does not tell, a number can have it too. */
    boolean isAtEnd() throws IOException {
        if (!this.has(1)) {
            throw new IOException(this.name + " has no last row");
        }
        if (this.data[this.at] != '#' || this.has(LONGEST_END + 1)) {
            return false;
        }
        return new String(this.data, this.at, this.filled - this.at, StandardCharsets.ISO_8859_1)
                .equals("# end " + this.read + "\n");
    }

    void requireEnd() throws IOException {
        if (!this.isAtEnd()) {
            throw new IOException(this.name + " was not read to its end");
        }
    }

    private int next() throws IOException {
        if (this.at == this.filled && !this.has(1)) {
            throw new IOException(this.name + " ends too early");
        }
        final int one = this.data[this.at] & 255;
        this.at++;
        this.read++;
        return one;
    }

    /** Whether so many bytes are left; they are in the buffer then. */
    private boolean has(final int bytes) throws IOException {
        if (this.filled - this.at >= bytes) {
            return true;
        }
        this.filled -= this.at;
        final byte[] larger = bytes > this.data.length ? new byte[bytes] : this.data;
        System.arraycopy(this.data, this.at, larger, 0, this.filled);
        this.data = larger;
        this.at = 0;
        this.filled += this.in.readNBytes(this.data, this.filled, this.data.length - this.filled);
        return this.filled >= bytes;
    }

    @Override
    public void close() throws IOException {
        this.in.close();
    }
}
