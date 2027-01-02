package de.timscho.mccallgraphs.solve;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * The calls that folding the client takes out of the graph. They are found by comparing the client with its folded copy, so no
 * rule of the fold is written twice. A row is {@code caller \t bci \t folded|dead \t callee}: {@code folded} = the call runs
 * in the client and only its result is replaced by the premise; {@code dead} = under the premise the code around it never runs.
 */
final class FoldedCalls {

    private static final String NAME = "folded";
    private static final String CLASS = ".class";
    private static final String HEAD = "# raw ";
    private static final int WORD_OF_THE_NAME = 3;
    private static final int WORDS = 5;

    private FoldedCalls() {}

    /**
     * Writes the list beside the raw facts, with the first line they all have.
     *
     * @param facts the folder of the raw facts
     * @param rows the calls
     */
    static void write(final Path facts, final SortedSet<String> rows) throws IOException {
        final String head = head(facts.resolve("classes.txt.gz"));
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(facts.resolve(NAME + ".txt.gz")))) {
            out.write((head + "\n").getBytes(StandardCharsets.UTF_8));
            for (final String row : rows) {
                out.write((row + "\n").getBytes(StandardCharsets.UTF_8));
            }
            out.write((RawFacts2.END + rows.size() + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String head(final Path other) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(other));
                BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            final String line = reader.readLine();
            final List<String> words = line == null ? List.of() : Arrays.asList(line.split(" ", -1));
            if (words.size() != WORDS || !line.startsWith(HEAD)) {
                throw new IOException(other.getFileName() + " has no first line of the raw facts");
            }
            words.set(WORD_OF_THE_NAME, NAME);
            return String.join(" ", words);
        }
    }

    /**
     * Compares the two jars.
     *
     * @param client the client as it is
     * @param folded its folded copy
     * @return the rows in the order of their bytes
     */
    static SortedSet<String> between(final Path client, final Path folded) throws IOException {
        final SortedSet<String> rows = new TreeSet<>(CallGraphText.BYTE_ORDER);
        try (ZipFile before = new ZipFile(client.toFile());
                ZipFile after = new ZipFile(folded.toFile())) {
            for (final ZipEntry entry : before.stream().toList()) {
                final String name = entry.getName();
                if (name.endsWith(CLASS)) {
                    final byte[] old = content(before, name);
                    final byte[] now = content(after, name);
                    if (!Arrays.equals(old, now)) {
                        compare(name.substring(0, name.length() - CLASS.length()), old, now, rows);
                    }
                }
            }
        }
        return rows;
    }

    private static byte[] content(final ZipFile zip, final String name) throws IOException {
        final ZipEntry entry = zip.getEntry(name);
        if (entry == null) {
            throw new ZipException("no " + name + " in the folded copy");
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    private static void compare(final String type, final byte[] old, final byte[] now, final Set<String> rows)
            throws IOException {
        final Map<String, BciIndex.Code> kept = BciIndex.parse(now);
        for (final Map.Entry<String, BciIndex.Code> method : BciIndex.parse(old).entrySet()) {
            final BciIndex.Code code = kept.get(method.getKey());
            if (code == null) {
                throw new ZipException("no " + type + "#" + method.getKey() + " in the folded copy");
            }
            final Set<BciIndex.Site> sites = new HashSet<>(code.invokes());
            for (final BciIndex.Site site : method.getValue().invokes()) {
                if (!sites.contains(site)) {
                    // A folded call is "pop nop nop"; code without a way to it is "nop ... athrow".
                    final String kind = code.nops().contains(site.bci()) ? "dead" : "folded";
                    rows.add(type + "#" + method.getKey() + "\t" + site.bci() + "\t" + kind + "\t" + site.key());
                }
            }
        }
    }
}
