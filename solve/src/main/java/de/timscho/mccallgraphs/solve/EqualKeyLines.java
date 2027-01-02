package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Key lines that differ in text and stand for the same result, each proven and read by a person ({@value #RESOURCE}).
 *
 * <p>A graph stays current when one of its lines was replaced by an equal one. The list is for changes that cannot
 * touch what a solve computes, such as another name of a class. A row names the SHA-256 of the whole old and of the
 * whole new line, the reason, and the program that proves that both give the same facts; a row that lacks one is
 * refused. A row may lead on to a later row, never back.
 *
 * <p>A jar of the solver is known by its file name and its checksum. A key may name the jar's group before the file name
 * ({@code taie <group>:<name>:<version>/<file> <sha256>}) or not ({@code taie <file> <sha256>}): both are one line, and the
 * rows name its short form.
 */
final class EqualKeyLines {

    /** The list, beside this class. */
    static final String RESOURCE = "equal-key-lines.tsv";

    /** The components a row may be about: names in them can change without the result. Another one needs a decision. */
    private static final Set<String> COMPONENTS =
            Set.of("solve-plugin", "text-plugin", "data", "taie", "options", "table");

    private static final int COLUMNS = 5;
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern PROOF = Pattern.compile("[a-z][a-z0-9]*(?:\\.[a-z][a-z0-9]*)+\\.[A-Z]\\w*");

    /** The jars of the solver; the group is all before the last slash. */
    private static final String SOLVER_JAR = "taie ";

    /** What an old line became. */
    private record Row(String component, String newDigest) {}

    private final Map<String, Row> newer;

    private EqualKeyLines(final Map<String, Row> newer) {
        this.newer = newer;
    }

    /** The list of this module. */
    static EqualKeyLines ofModule() {
        try (InputStream in = EqualKeyLines.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("the module misses its resource " + RESOURCE);
            }
            return of(new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .toList());
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A list from its lines. Columns, separated by a tab: the line's component, the digest of the old line, the digest
     * of the new line, the reason, the program that proves it. A line that starts with {@code #} is a comment.
     *
     * @throws IllegalArgumentException if a row is not complete, names an old line twice or leads back
     */
    static EqualKeyLines of(final List<String> lines) {
        final Map<String, Row> newer = new HashMap<>();
        for (final String line : lines) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            final String[] cells = line.split("\t", -1);
            if (!isWhole(cells)) {
                throw new IllegalArgumentException("not a complete row of " + RESOURCE + ": " + line);
            }
            if (newer.containsKey(cells[2]) || cells[1].equals(cells[2])) {
                throw new IllegalArgumentException("a row of " + RESOURCE + " leads back: " + line);
            }
            if (newer.put(cells[1], new Row(cells[0], cells[2])) != null) {
                throw new IllegalArgumentException("two rows of " + RESOURCE + " for one old line: " + line);
            }
        }
        return new EqualKeyLines(newer);
    }

    private static boolean isWhole(final String[] cells) {
        return cells.length == COLUMNS
                && COMPONENTS.contains(cells[0].split(" ", 2)[0])
                && DIGEST.matcher(cells[1]).matches()
                && DIGEST.matcher(cells[2]).matches()
                && !cells[3].isBlank()
                && PROOF.matcher(cells[4]).matches();
    }

    /**
     * The lines that stand in no form among others.
     *
     * @param lines the lines of one key
     * @param others the lines of the other key
     * @return the lines without those that are among the others or equal one of them
     */
    Set<String> without(final Set<String> lines, final Set<String> others) {
        final Set<String> newest = new HashSet<>();
        others.forEach(line -> newest.add(this.newest(line)));
        final Set<String> left = new HashSet<>(lines);
        left.removeIf(line -> newest.contains(this.newest(line)));
        return left;
    }

    /** The digest of the last line the rows lead to from this one. */
    private String newest(final String line) {
        String digest = digest(shortForm(line));
        for (Row row = this.newer.get(digest); row != null; row = this.newer.get(digest)) {
            if (!line.startsWith(row.component() + " ")) {
                throw new IllegalStateException(
                        "a row of " + RESOURCE + " for " + row.component() + " names the line " + line);
            }
            digest = row.newDigest();
        }
        return digest;
    }

    /** The line without the group of a jar of the solver. */
    private static String shortForm(final String line) {
        return line.startsWith(SOLVER_JAR)
                ? SOLVER_JAR + line.substring(Math.max(line.lastIndexOf('/') + 1, SOLVER_JAR.length()))
                : line;
    }

    /** The digest a row names a line by. */
    static String digest(final String line) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(line.getBytes(StandardCharsets.UTF_8)));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java has SHA-256", e);
        }
    }
}
