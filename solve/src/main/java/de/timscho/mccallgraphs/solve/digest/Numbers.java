package de.timscho.mccallgraphs.solve.digest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;

/**
 * The content of one of the packed files of numbers. A number has seven bits in each byte, the lowest first, and the
 * highest bit says that another byte follows. A text is its length and its bytes.
 */
final class Numbers {

    private static final byte[] LAST_LINE = "# end".getBytes(StandardCharsets.US_ASCII);
    private static final int SEVEN_BITS = 0x7f;
    private static final int MOST_BITS = 31;

    private final byte[] data;
    private final int end;
    private int at;

    Numbers(final Path file) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(file), 1 << 16)) {
            this.data = in.readAllBytes();
        }
        int first = 0;
        while (first < this.data.length && this.data[first] != '\n') {
            first++;
        }
        this.at = first + 1;
        int last = this.data.length - LAST_LINE.length;
        while (last >= this.at && !this.isLastLine(last)) {
            last--;
        }
        if (last < this.at) {
            throw new IOException("the last line is missing in " + file.getFileName());
        }
        this.end = last;
    }

    private boolean isLastLine(final int from) {
        for (int index = 0; index < LAST_LINE.length; index++) {
            if (this.data[from + index] != LAST_LINE[index]) {
                return false;
            }
        }
        return true;
    }

    boolean hasMore() {
        return this.at < this.end;
    }

    int place() {
        return this.at;
    }

    void goTo(final int place) {
        this.at = place;
    }

    int next() throws IOException {
        int value = 0;
        for (int shift = 0; shift < MOST_BITS && this.at < this.end; shift += 7) {
            final byte one = this.data[this.at++];
            value |= (one & SEVEN_BITS) << shift;
            if (one >= 0 && value >= 0) {
                return value;
            }
        }
        throw new IOException("a number that is too long or has no end");
    }

    String text() throws IOException {
        final int size = this.next();
        if (size > this.end - this.at) {
            throw new IOException("a text that has no end");
        }
        this.at += size;
        return new String(this.data, this.at - size, size, StandardCharsets.ISO_8859_1);
    }
}
