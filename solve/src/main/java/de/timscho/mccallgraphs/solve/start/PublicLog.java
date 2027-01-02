package de.timscho.mccallgraphs.solve.start;

import java.io.PrintStream;

/**
 * The lines that everybody may read. A workflow shows only lines with this beginning, so they hold no name of the game:
 * names of steps and checks, numbers, checksums and verdicts.
 *
 * @param stream where the lines go
 */
record PublicLog(PrintStream stream) {

    private static final String BEGINNING = "public: ";

    void say(final String text) {
        text.lines().forEach(line -> this.stream.println(BEGINNING + line));
    }
}
