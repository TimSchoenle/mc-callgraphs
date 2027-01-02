package de.timscho.mccallgraphs.solve;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.jspecify.annotations.Nullable;

/**
 * The rows of a text file of a graph. Each character is one byte of the file, so a row is written again as it was. A row
 * ends at a line feed only: a carriage return may stand in a name.
 */
final class StoredRows implements AutoCloseable {
    private static final int BUFFER = 1 << 16;

    private final BufferedReader in;

    private StoredRows(final InputStream in) {
        this.in = new BufferedReader(new InputStreamReader(in, StandardCharsets.ISO_8859_1), BUFFER);
    }

    static Path path(final Path folder, final String name) {
        return folder.resolve(name + ".txt.gz");
    }

    static boolean isThere(final Path folder, final String name) {
        return Files.exists(path(folder, name));
    }

    static StoredRows open(final Path folder, final String name) throws IOException {
        return new StoredRows(new GZIPInputStream(Files.newInputStream(path(folder, name)), BUFFER));
    }

    /** The rows of a file that is not packed. */
    static StoredRows plain(final Path file) throws IOException {
        return new StoredRows(Files.newInputStream(file));
    }

    /** All rows between the first and the last one. */
    static List<String> all(final Path folder, final String name) throws IOException {
        final List<String> all = new ArrayList<>();
        try (StoredRows rows = open(folder, name)) {
            rows.next();
            for (String row = rows.next(); row != null; row = rows.next()) {
                if (row.startsWith(RawFacts2.END)) {
                    return all;
                }
                all.add(row);
            }
        }
        throw new IOException(name + " has no last row");
    }

    /** The next row without its end, or null after the last one. */
    @Nullable
    String next() throws IOException {
        final StringBuilder row = new StringBuilder();
        for (int one = this.in.read(); one >= 0; one = this.in.read()) {
            if (one == '\n') {
                return row.toString();
            }
            row.append((char) one);
        }
        return row.isEmpty() ? null : row.toString();
    }

    @Override
    public void close() throws IOException {
        this.in.close();
    }
}
