package de.timscho.mccallgraphs.solve.digest;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.IntStream;
import java.util.zip.GZIPInputStream;
import org.jspecify.annotations.Nullable;

/** The rows of a packed text file. Each ends with a line feed and with nothing else. */
final class Rows implements Closeable {

    private static final int BUFFER = 1 << 20;

    private final InputStream in;
    private byte[] buffer = new byte[BUFFER];
    private int at;
    private int end;

    Rows(final Path file) throws IOException {
        this.in = new GZIPInputStream(Files.newInputStream(file), 1 << 16);
    }

    /**
     * The next row without its line feed, one character for each byte; null at the end.
     *
     * @throws IOException if the last row has no line feed: the file is not whole
     */
    @Nullable
    String next() throws IOException {
        int look = this.at;
        while (true) {
            while (look < this.end) {
                if (this.buffer[look] == '\n') {
                    final String row = new String(this.buffer, this.at, look - this.at, StandardCharsets.ISO_8859_1);
                    this.at = look + 1;
                    return row;
                }
                look++;
            }
            look -= this.at;
            if (!this.more()) {
                if (look > 0) {
                    throw new IOException("the last row has no end");
                }
                return null;
            }
        }
    }

    /** Moves the begun row to the front and reads on. */
    private boolean more() throws IOException {
        final int begun = this.end - this.at;
        final byte[] target = begun > this.buffer.length / 2 ? new byte[this.buffer.length * 2] : this.buffer;
        System.arraycopy(this.buffer, this.at, target, 0, begun);
        this.buffer = target;
        this.at = 0;
        this.end = begun;
        final int read = this.in.read(this.buffer, begun, this.buffer.length - begun);
        this.end += Math.max(read, 0);
        return read >= 0;
    }

    /** The numbers of a text such as {@code 1,2,3}; none for an empty one. */
    static IntStream numbers(final String text) {
        return text.isEmpty()
                ? IntStream.empty()
                : Arrays.stream(text.split(",", -1)).mapToInt(Integer::parseInt);
    }

    /** The objects of a set, which a row writes as {@code [1,2,3]}. */
    static IntStream objects(final String text) {
        return numbers(text.substring(1, text.length() - 1));
    }

    @Override
    public void close() throws IOException {
        this.in.close();
    }
}
