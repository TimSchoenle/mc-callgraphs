package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * The checksum over all calls of a written graph. Two graphs with the same one have exactly the same methods, calls and
 * passages through libraries: the writer sorts and numbers all of them by their names, so the order of the solve does
 * not show.
 */
final class GraphCalls {

    private static final List<String> FILES = Stream.concat(
                    Stream.of("names.txt", "contexts.txt", "passages.txt"),
                    "0123456789abcdef".chars().mapToObj(digit -> (char) digit + ".txt"))
            .toList();

    private GraphCalls() {}

    /**
     * The checksum.
     *
     * @throws RefusedException if a file of the graph is missing
     */
    static String checksum(final Path graph) throws IOException, RefusedException {
        final List<String> missing = FILES.stream()
                .filter(name -> !Files.isRegularFile(graph.resolve(name)))
                .toList();
        if (!missing.isEmpty()) {
            throw new RefusedException(Fault.Kind.RESULT, "the graph has no " + missing);
        }
        final StringBuilder lines = new StringBuilder();
        for (final String name : FILES) {
            lines.append(name)
                    .append(' ')
                    .append(Digests.of(graph.resolve(name)))
                    .append('\n');
        }
        return Digests.of(lines.toString());
    }

    /** The names of the files that differ between two graphs. */
    static String differences(final Path one, final Path other) throws IOException {
        final StringBuilder found = new StringBuilder();
        for (final String name : FILES) {
            if (Files.mismatch(one.resolve(name), other.resolve(name)) >= 0) {
                found.append(found.isEmpty() ? "" : " ").append(name);
            }
        }
        return found.toString();
    }
}
