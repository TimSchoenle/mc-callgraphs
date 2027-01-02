package de.timscho.mccallgraphs.solve.digest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.SortedMap;

/**
 * The digest of a solve's flows: equal for two solves with the same result, although their files differ.
 *
 * @param lines one line for each kind of row
 * @param apart one line for each kind of row that does not count, or counts in another form. Two equal results may differ
 *     here, so the digest does not hold them
 * @param faults what is wrong in the file, by kind; empty for a good one
 * @param digest the SHA-256 of all this
 */
public record FlowDigest(List<String> lines, List<String> apart, SortedMap<String, Long> faults, String digest) {

    /** The word before a line of {@link #apart()}. */
    public static final String APART = "apart ";

    /** The word before a fault. */
    public static final String FAULT = "fault ";

    /**
     * Makes the digest.
     *
     * @param raw the folder with the raw files of a solve
     * @return the digest
     * @throws IOException if a file is missing, not whole, or not of a form this program knows
     */
    public static FlowDigest of(final Path raw) throws IOException {
        final Faults faults = new Faults();
        final FlowRows flows = new FlowRows(faults);
        flows.read(raw.resolve("flows.txt.gz"));
        new HubCheck(raw, flows, faults).check();
        final List<String> lines = flows.lines();
        final MessageDigest whole = Mark.sha256();
        lines.forEach(line -> whole.update((line + "\n").getBytes(StandardCharsets.ISO_8859_1)));
        faults.counts()
                .forEach((kind, count) ->
                        whole.update((FAULT + kind + " " + count + "\n").getBytes(StandardCharsets.ISO_8859_1)));
        return new FlowDigest(
                lines, flows.apart(), faults.counts(), HexFormat.of().formatHex(whole.digest()));
    }
}
