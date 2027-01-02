package de.timscho.mccallgraphs.finish;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;

/** Writes packed files of text. */
final class Packed {
    private Packed() {}

    static Path write(final Path file, final String... rows) throws IOException {
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write((String.join("\n", rows) + "\n").getBytes(StandardCharsets.ISO_8859_1));
        }
        return file;
    }
}
