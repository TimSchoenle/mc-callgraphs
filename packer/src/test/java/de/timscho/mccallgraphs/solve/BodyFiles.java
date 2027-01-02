package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Stands in for the program of the module {@code solve} in the tests of the packer, whose graph is no result of a solve:
 * all bodies are given as rest, none is made.
 */
public final class BodyFiles {
    private static final String CODE = "code.txt.gz";

    private BodyFiles() {}

    /**
     * Writes the rest or the bodies.
     *
     * @param arguments a file with the step, the folder of the graph, the file of the rest, the program and the runtime
     * @throws IOException if a file is missing
     */
    public static void main(final String[] arguments) throws IOException {
        // asked of the argument: the zone itself would be right by accident on a computer that stands in it
        if (!"UTC".equals(System.getProperty("user.timezone"))) {
            throw new IllegalStateException("not started in the time zone of every run");
        }
        final List<String> rows = Files.readAllLines(Path.of(arguments[0]));
        final Path folder = Path.of(rows.get(1));
        final Path rest = Path.of(rows.get(2));
        if ("rest".equals(rows.getFirst())) {
            try (InputStream in = new GZIPInputStream(Files.newInputStream(folder.resolve(CODE)))) {
                Files.write(rest, in.readAllBytes());
            }
        } else {
            try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(folder.resolve(CODE)))) {
                Files.copy(rest, out);
            }
        }
    }
}
