package de.timscho.mccallgraphs.solve.start;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reads the log of a run. */
final class LogText {

    private LogText() {}

    /**
     * Opens a log. A byte that is no UTF-8 becomes a replacement character: a system may write the name of a folder in
     * another way, and that must neither hide the cause of a broken run nor throw away a finished one.
     */
    static BufferedReader open(final Path log) throws IOException {
        return new BufferedReader(new InputStreamReader(Files.newInputStream(log), StandardCharsets.UTF_8));
    }
}
