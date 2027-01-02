package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.solve.UtcZone;
import de.timscho.mccallgraphs.solve.digest.DigestProgram;
import de.timscho.mccallgraphs.solve.digest.FlowDigest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Makes the digest of a run's flows in a process of its own, as it needs more memory than this one has.
 *
 * <p>What the process says stands in the file {@code digest.txt} in the folder of the run.
 */
final class DigestStep {

    /** With what Java needs beside its heap, the process stays below 5 GB. */
    private static final String HEAP = "-Xmx4g";

    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

    /** The name of a rule, of a plug-in and of a kind of flow, a count and a sum. No name of the game fits in between. */
    private static final Pattern KIND = Pattern.compile("[A-Za-z0-9_$/-]+ [0-9]+ [0-9a-f]{32}");

    /**
     * What may be told.
     *
     * @param kinds one line for each kind of row: its name, the number of rows and their sum
     * @param apart the same for the rows the digest does not hold, or holds in another form
     * @param digest the digest of all rows
     */
    record Made(List<String> kinds, List<String> apart, String digest) {

        /** Says it, line by line. */
        void tell(final Consumer<String> say) {
            this.kinds.forEach(line -> say.accept("digest of a kind: " + line));
            this.apart.forEach(line -> say.accept("digest, not compared: " + line));
            say.accept("digest: " + this.digest);
        }
    }

    private DigestStep() {}

    /**
     * Makes the digest.
     *
     * @return the digest and what it is made of
     * @throws RefusedException if the process found a fault in the flows or ended badly
     */
    static Made run(final RunFolder folder) throws IOException, InterruptedException, RefusedException {
        final Process process = new ProcessBuilder(List.of(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        UtcZone.ARGUMENT,
                        HEAP,
                        "-XX:+UseSerialGC",
                        "-cp",
                        SolverJars.placeOf(DigestProgram.class).toString(),
                        DigestProgram.class.getName(),
                        folder.root().resolve("raw2").toString()))
                .redirectErrorStream(true)
                .redirectOutput(folder.digest().toFile())
                .start();
        try {
            process.getOutputStream().close();
            process.waitFor();
        } finally {
            process.destroyForcibly();
        }
        final List<String> lines = Files.readAllLines(folder.digest());
        final String last = lines.isEmpty() ? "" : lines.getLast();
        final String digest = last.startsWith(DigestProgram.LAST) ? last.substring(DigestProgram.LAST.length()) : "";
        if (process.exitValue() != 0 || !DIGEST.matcher(digest).matches()) {
            throw new RefusedException(
                    Fault.Kind.RESULT, "the digest ended with code " + process.exitValue() + ", see digest.txt");
        }
        final List<Fault> faults = lines.stream()
                .filter(line -> line.startsWith(FlowDigest.FAULT))
                .map(line -> new Fault(Fault.Kind.RESULT, line))
                .toList();
        if (!faults.isEmpty()) {
            throw new RefusedException(faults);
        }
        return new Made(kinds(lines), apart(lines), digest);
    }

    /** The lines that name a kind of row which the digest does not hold, without the word before them. */
    static List<String> apart(final List<String> lines) {
        return kinds(lines.stream()
                .filter(line -> line.startsWith(FlowDigest.APART))
                .map(line -> line.substring(FlowDigest.APART.length()))
                .toList());
    }

    /** The lines that name a kind of row. */
    static List<String> kinds(final List<String> lines) {
        return lines.stream().filter(line -> KIND.matcher(line).matches()).toList();
    }
}
