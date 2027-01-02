package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** A text file with one row per line, columns separated by one tab and comments behind {@code #}. */
final class Table {

    private Table() {}

    /**
     * The rows of a file.
     *
     * @throws RefusedException if a row has another number of columns
     */
    static List<List<String>> read(final Path file, final int columns) throws IOException, RefusedException {
        final List<List<String>> rows = new ArrayList<>();
        for (final String line : lines(file)) {
            final List<String> row = List.of(line.split("\t", -1));
            if (row.size() != columns) {
                throw new RefusedException(
                        file.getFileName() + ": " + row.size() + " columns instead of " + columns + ": " + line);
            }
            rows.add(row);
        }
        return List.copyOf(rows);
    }

    /** The lines of a file without the empty ones and the comments. */
    static List<String> lines(final Path file) throws IOException {
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                .filter(line -> !line.isBlank() && !line.startsWith("#"))
                .toList();
    }
}
