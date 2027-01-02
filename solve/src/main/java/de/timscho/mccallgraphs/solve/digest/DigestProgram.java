package de.timscho.mccallgraphs.solve.digest;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;

/** Writes the digest of a solve's flows to the output: the kinds of rows, the faults, and the digest itself. */
public final class DigestProgram {

    /** The word before the digest, which stands in the last line. */
    public static final String LAST = "DIGEST ";

    private DigestProgram() {}

    /**
     * Writes the digest.
     *
     * @param arguments the folder {@code raw2}
     * @throws IOException if there is no digest
     */
    public static void main(final String[] arguments) throws IOException {
        write(FlowDigest.of(Path.of(arguments[0])), System.out);
    }

    private static void write(final FlowDigest made, final PrintStream out) {
        made.lines().forEach(out::println);
        made.apart().forEach(line -> out.println(FlowDigest.APART + line));
        made.faults().forEach((kind, count) -> out.println(FlowDigest.FAULT + count + ": " + kind));
        out.println(LAST + made.digest());
    }
}
