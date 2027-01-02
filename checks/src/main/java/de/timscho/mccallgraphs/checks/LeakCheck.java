package de.timscho.mccallgraphs.checks;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Checks that a published graph holds no name, no text and no code of the game or of a library, only numbers. It shares
 * no code with the program that writes the numbers: it goes over the bytes of every file, splits them at everything
 * that is no letter or digit, and looks each word up; {@link NumbersCheck} does so for the files of numbers. The console
 * and the report get counts only. The refused words are names of the game, so they are written only if a caller on his
 * own machine asks for them.
 */
public final class LeakCheck {
    private static final String GREEN = "# leak check 1 green";
    private static final String RED = "# leak check 1 red";
    private static final String UNKNOWN = "(unknown file)";

    /** What stands behind the name of the report in the name of the file with the refused words. */
    private static final String PRIVATE = ".private.tsv";

    private static final Set<String> TEXTS = Set.of(
            "starts",
            "folded",
            "classes",
            "contexts",
            "fields",
            "open",
            "methods",
            "decided",
            "objects",
            "rest",
            "derived",
            "merged-arrays",
            "settings",
            "flows");
    private static final Set<String> NUMBERS = Set.of("calls", "variables", "heap", "sets");

    /** The method bodies that are published, all of them made by the solver. */
    private static final String REST = "rest.txt.xz";

    private static final String DIGESTS = "digests.txt";
    private static final String INPUTS = "inputs.tsv";
    private static final String CONTENTS = "contents.tsv";

    /** The files of a graph that are made from others when it is rebuilt, and the two notes of the list of contents. */
    private static final Set<String> MADE = Set.of("key", "code", "code-2", "unreached", "format", "left", "out");

    /** What the list of inputs says about a file, and the names of our own small tables. */
    private static final Set<String> INPUT_WORDS = Set.of(
            "client",
            "client-java",
            "data",
            "dump-plugin",
            "entries",
            "format",
            "java-packages-closed",
            "jdk",
            "lib",
            "solve-plugin",
            "static-final-own-stores",
            "system",
            "table",
            "taie",
            "text-plugin",
            "unified-summaries",
            "taken",
            "on",
            "windows",
            "linux",
            "foreign-uses.tsv",
            "unsafe-offset-uses.tsv",
            "upcalls.tsv");

    /** A jar of this repository on the class path of the solve. */
    private static final Pattern MODULE =
            Pattern.compile("(checks|fetch|packer|reader|solve)-[0-9]+(\\.[0-9]+)*(-SNAPSHOT)?\\.jar");

    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern FIGURES = Pattern.compile("[0-9.]+");

    private final JarWords.Found ofJars;
    private final Set<String> own;
    private final Set<String> open;

    private LeakCheck(final JarWords.Found ofJars, final Set<String> own, final Set<String> open) {
        this.ofJars = ofJars;
        this.own = own;
        this.open = open;
    }

    /**
     * Checks a folder and writes the report. The refused words are not kept, and a file with those of an earlier check
     * is deleted.
     *
     * @param published the folder with the files as they would be published
     * @param pinned the jars the graph was made from, and the folder of its Java runtime
     * @param publicNames files of this repository that name public libraries: lists with their addresses, Gradle's list
     *     of checksums, and the version catalogue for the solver
     * @param report the report to write
     * @return whether the folder is clean
     * @throws IOException if the check could not be made; the folder then counts as not clean
     */
    public static boolean isClean(
            final Path published, final List<Path> pinned, final List<Path> publicNames, final Path report)
            throws IOException {
        return isClean(published, pinned, publicNames, report, false);
    }

    /**
     * Checks a folder as {@link #isClean(Path, List, List, Path)} does, and can keep the refused words for a search on
     * one's own machine. They are names of the game: the file may never be uploaded or printed.
     *
     * @param published the folder with the files as they would be published
     * @param pinned the jars the graph was made from, and the folder of its Java runtime
     * @param publicNames files of this repository that name public libraries
     * @param report the report to write
     * @param keepsRefused whether the refused words go to a file with {@code .private.tsv} behind the report's name
     * @return whether the folder is clean
     * @throws IOException if the check could not be made; the folder then counts as not clean
     */
    public static boolean isClean(
            final Path published,
            final List<Path> pinned,
            final List<Path> publicNames,
            final Path report,
            final boolean keepsRefused)
            throws IOException {
        Files.deleteIfExists(report);
        final Path refused = report.resolveSibling(report.getFileName() + PRIVATE);
        Files.deleteIfExists(refused);
        final JarWords.Found ofJars = JarWords.read(pinned);
        if (ofJars.words().isEmpty()) {
            throw new IOException("the pinned files hold no class");
        }
        return new LeakCheck(ofJars, OwnWords.read(), PublicNames.read(publicNames))
                .folder(published, report, keepsRefused ? refused : null);
    }

    /**
     * Whether a folder holds exactly the files, byte for byte, that a green report was written for.
     *
     * @param report the report of {@link #isClean}
     * @param published the folder
     * @return whether it does
     * @throws IOException if a file cannot be read
     */
    public static boolean covers(final Path report, final Path published) throws IOException {
        final List<String> rows = Files.readAllLines(report);
        if (rows.isEmpty() || !rows.getFirst().equals(GREEN)) {
            return false;
        }
        final Map<String, String> wanted = new HashMap<>();
        for (final String row : rows) {
            if (!row.startsWith("#")) {
                final String[] columns = row.split("\t", -1);
                wanted.put(columns[0], columns[2]);
            }
        }
        for (final String name : names(published)) {
            final Path path = published.resolve(name);
            if (!Files.isRegularFile(path) || !digest(Files.readAllBytes(path)).equals(wanted.remove(name))) {
                return false;
            }
        }
        return wanted.isEmpty();
    }

    private boolean folder(final Path folder, final Path report, final @Nullable Path refused) throws IOException {
        final List<String> rows = new ArrayList<>();
        final List<String> hidden = new ArrayList<>();
        final Map<String, Long> used = new TreeMap<>();
        boolean isGood = true;
        for (final String name : names(folder)) {
            final WordCheck check = new WordCheck(this.ofJars.words(), this.own);
            final boolean isKnown = isKnown(name);
            byte[] data = {};
            if (!isKnown || !Files.isRegularFile(folder.resolve(name)) || Files.isSymbolicLink(folder.resolve(name))) {
                check.refuse("(no plain file with a name of the list)");
            } else {
                // what goes into the digest is what is looked at: one copy of the bytes
                data = Files.readAllBytes(folder.resolve(name));
                this.file(name, data, check);
            }
            final boolean isClean = check.refused().isEmpty();
            isGood &= isClean;
            rows.add(String.join(
                    "\t",
                    isKnown ? name : UNKNOWN,
                    Integer.toString(data.length),
                    digest(data),
                    isClean ? "green" : "red",
                    Integer.toString(check.refused().size()),
                    Long.toString(check.words())));
            check.refused().forEach((word, times) -> hidden.add(name + "\t" + times + "\t" + word));
            check.used().forEach((word, times) -> used.merge(word, times, Long::sum));
        }
        isGood &= !rows.isEmpty();
        used.forEach((word, times) -> rows.add("# own word\t" + word + "\t" + times));
        rows.addFirst(isGood ? GREEN : RED);
        if (refused != null) {
            write(refused, hidden);
        }
        write(report, rows);
        return isGood;
    }

    /** With the same line ends on every system. */
    private static void write(final Path file, final List<String> rows) throws IOException {
        Files.writeString(file, rows.stream().map(row -> row + "\n").collect(Collectors.joining()));
    }

    private static List<String> names(final Path folder) throws IOException {
        try (Stream<Path> all = Files.walk(folder)) {
            return all.filter(one -> !one.equals(folder))
                    .map(one -> folder.relativize(one).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        }
    }

    private static boolean isKnown(final String name) {
        return Set.of(DIGESTS, INPUTS, CONTENTS).contains(name)
                || isNumbers(name)
                || (name.endsWith(".txt.xz")
                        && TEXTS.contains(
                                name.substring(0, name.length() - 7).replaceFirst("^flows-[0-9]+$", "flows")));
    }

    private static boolean isNumbers(final String name) {
        return name.endsWith(".bin.xz") && NUMBERS.contains(name.substring(0, name.length() - 7));
    }

    private void file(final String name, final byte[] data, final WordCheck check) throws IOException {
        if (name.endsWith(".xz")) {
            this.packed(data, name, check);
            return;
        }
        for (final String row : new String(data, StandardCharsets.ISO_8859_1).split("\n", -1)) {
            for (final String column : row.split("[ \t]", -1)) {
                check.count();
                if (!column.isEmpty() && !this.isReadable(name, column)) {
                    check.refuse(column);
                }
            }
        }
    }

    /** Whether a column may stand in one of the three files that are published as they are. */
    private boolean isReadable(final String name, final String column) {
        if (DIGEST.matcher(column).matches()) {
            return true;
        }
        if (name.equals(DIGESTS)) {
            return false;
        }
        if (FIGURES.matcher(column).matches()) {
            return true;
        }
        if (name.equals(INPUTS)) {
            return INPUT_WORDS.contains(column)
                    || this.open.contains(column)
                    || MODULE.matcher(column).matches();
        }
        final String base = column.replaceFirst("\\.(txt|bin)(\\.gz)?$", "").replaceFirst("^flows-[0-9]+$", "flows");
        return TEXTS.contains(base) || NUMBERS.contains(base) || MADE.contains(base);
    }

    /**
     * Unpacks with the program xz, so that bytes behind the end of the packed data are an error. That holds only for its
     * own format, and only without options from outside.
     */
    private void packed(final byte[] data, final String name, final WordCheck check) throws IOException {
        final ProcessBuilder unpacker = new ProcessBuilder(XzProgram.find().toString(), "--format=xz", "-dc")
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        unpacker.environment().keySet().removeAll(Set.of("XZ_OPT", "XZ_DEFAULTS"));
        final Process xz = unpacker.start();
        final CompletableFuture<Void> feed = CompletableFuture.runAsync(() -> feed(xz, data));
        try (InputStream in = new BufferedInputStream(xz.getInputStream(), 1 << 16)) {
            if (isNumbers(name)) {
                new NumbersCheck(in, check).read(name.substring(0, name.length() - 7));
            } else if (name.equals(REST)) {
                final byte[] rows = in.readAllBytes();
                check.read(new ByteArrayInputStream(rows));
                RestRows.look(rows, this.ofJars.bodies(), check);
            } else {
                check.read(in);
            }
        }
        boolean isWhole;
        try {
            feed.join();
            isWhole = xz.waitFor() == 0;
        } catch (final CompletionException e) {
            isWhole = false; // xz ended before it had all bytes: they are no packed file, and the file is refused
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("stopped while unpacking", e);
        } finally {
            xz.destroy();
        }
        if (!isWhole) {
            check.refuse("(not to be unpacked)");
        }
    }

    private static void feed(final Process xz, final byte[] data) {
        try (OutputStream out = xz.getOutputStream()) {
            new ByteArrayInputStream(data).transferTo(out);
        } catch (final IOException e) {
            throw new CompletionException(e);
        }
    }

    private static String digest(final byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java has SHA-256", e);
        }
    }
}
