package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.solve.UtcZone;
import de.timscho.mccallgraphs.solve.digest.DigestProgram;
import de.timscho.mccallgraphs.solve.digest.FlowDigest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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

    private DigestStep() {}

    /**
     * Makes the digest.
     *
     * @return the digest
     * @throws RefusedException if the process found a fault in the flows or ended badly
     */
    static String run(final RunFolder folder) throws IOException, InterruptedException, RefusedException {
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
        return digest;
    }
}
