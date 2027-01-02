package de.timscho.mccallgraphs.solve;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.TreeSet;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import org.jspecify.annotations.Nullable;

/**
 * The files with the method bodies, {@code code} and {@code unreached}, made from the jars again, without a solve. They
 * are no part of a release. What the jars do not give is the rest, which is: the bodies the solver made itself.
 *
 * <pre>
 *   BodyFiles arguments
 * </pre>
 *
 * <p>{@code arguments} is a file with one value per row: the step, the folder of the graph, the file of the rest, the
 * game's jar, the folder of the Java runtime, and the libraries in the order of the class path. The step {@code rest}
 * writes the rest of a whole graph. The step {@code bodies} writes the files into a folder that has all others. Copies
 * of the jars that the analysis needs go beside {@code arguments}.
 *
 * <p>The rest begins with a row {@code part <file> <methods>} for each file, in order. Then come the bodies, as they
 * stand in the files.
 */
public final class BodyFiles {
    private static final String CODE = "code";
    private static final String UNREACHED = "unreached";
    private static final String PART = "part ";
    private static final String METHODS = "methods";
    private static final String BODY = "M ";
    private static final String HANDLER = "H ";
    private static final String REACHED = "reached";
    private static final String ABSTRACT = "abstract";
    private static final int NATIVE = 0x100;
    private static final int FIXED_ROWS = 5;

    private final Path folder;
    private final BodyWorld world;

    private BodyFiles(final Path folder, final BodyWorld world) {
        this.folder = folder;
        this.world = world;
    }

    /**
     * Writes the rest or the files with the bodies.
     *
     * @param arguments the file with the arguments
     * @throws IOException if a file cannot be read or written
     */
    public static void main(final String[] arguments) throws IOException {
        if (!UtcZone.isSet()) {
            throw new IllegalStateException("the bodies must be made with " + UtcZone.ARGUMENT);
        }
        final Path given = Path.of(arguments[0]).toAbsolutePath();
        final List<String> rows = Files.readAllLines(given);
        final Path folder = Path.of(rows.get(1));
        final Path rest = Path.of(rows.get(2));
        final Path client = Path.of(rows.get(3));
        final Path work = Objects.requireNonNull(given.getParent()).resolve("front-end");
        System.setProperty(AnalysedJdk.HOME, rows.get(4));
        final Key key = Key.read(folder.resolve("key.txt"));
        key.requireClient(client);
        // the world reads no library data: the options only have to name a folder
        System.setProperty(CallGraphRun.LIBRARY_DATA, work.toString());
        CallGraphRun.world(
                client,
                key.libraries(rows.subList(FIXED_ROWS, rows.size()).stream()
                        .map(Path::of)
                        .toList()),
                Integer.parseInt(key.one("client-java")),
                key.one("options"),
                key.oneOrEmpty("server-getter"),
                key.oneOrEmpty("client-side-getter"),
                Files.createDirectories(work));
        final BodyFiles files = new BodyFiles(folder, BodyWorld.of(StoredRows.all(folder, "fields")));
        switch (rows.getFirst()) {
            case "rest" -> files.writeRest(rest);
            case "bodies" -> files.writeBodies(client, rest);
            default -> throw new IllegalArgumentException("no step of this program: " + rows.getFirst());
        }
    }

    private void writeRest(final Path rest) throws IOException {
        final StringBuilder parts = new StringBuilder();
        final StringBuilder bodies = new StringBuilder();
        for (final String name : List.of(CODE, UNREACHED)) {
            for (int part = 1; part == 1 || StoredRows.isThere(this.folder, file(name, part)); part++) {
                parts.append(PART)
                        .append(file(name, part))
                        .append(' ')
                        .append(this.addOthers(file(name, part), bodies))
                        .append('\n');
            }
        }
        Files.writeString(rest, parts.append(bodies), StandardCharsets.ISO_8859_1);
    }

    /** Adds the bodies of a file that the jars do not give, and returns the number of all its bodies. */
    private int addOthers(final String file, final StringBuilder others) throws IOException {
        int count = 0;
        try (StoredRows rows = StoredRows.open(this.folder, file)) {
            rows.next();
            String row = rows.next();
            while (row != null && row.startsWith(BODY)) {
                count++;
                final String method = method(row);
                final StringBuilder stored = new StringBuilder(row).append('\n');
                for (row = rows.next();
                        row != null && !row.startsWith(BODY) && !row.startsWith(RawFacts2.END);
                        row = rows.next()) {
                    stored.append(row).append('\n');
                }
                final Body made = this.world.body(method);
                if (made == null || !made.rows().contentEquals(stored)) {
                    others.append(stored);
                }
            }
            if (row == null) {
                throw new IOException(file + " has no last row");
            }
        }
        return count;
    }

    private void writeBodies(final Path client, final Path rest) throws IOException {
        final Map<String, Integer> parts = new LinkedHashMap<>();
        final Map<String, StringBuilder> given = new LinkedHashMap<>();
        readRest(rest, parts, given);
        final ClientClasses ofClient = ClientClasses.of(client);
        // the bytes of a row are its characters here, so the order of the texts is that of the bytes
        final NavigableSet<String> reached = new TreeSet<>();
        final NavigableSet<String> unreached = new TreeSet<>();
        for (final String row : StoredRows.all(this.folder, METHODS)) {
            final String[] cells = row.split("\t", -1);
            if (cells[1].startsWith(REACHED)) {
                reached.add(cells[0]);
            } else if (!cells[1].equals(ABSTRACT)
                    && (Integer.parseInt(cells[2]) & NATIVE) == 0
                    && ofClient.containsInternalName(cells[0].substring(0, cells[0].indexOf('#')))) {
                unreached.add(cells[0]);
            }
        }
        // a method of a class that was made during the solve stands on no list of the world
        given.keySet().stream().filter(method -> !unreached.contains(method)).forEach(reached::add);
        this.writeParts(CODE, reached, parts, given);
        this.writeParts(UNREACHED, unreached, parts, given);
    }

    private static void readRest(
            final Path rest, final Map<String, Integer> parts, final Map<String, StringBuilder> given)
            throws IOException {
        try (StoredRows rows = StoredRows.plain(rest)) {
            StringBuilder body = null;
            for (String row = rows.next(); row != null; row = rows.next()) {
                if (row.startsWith(PART)) {
                    final String[] cells = row.split(" ", -1);
                    parts.put(cells[1], Integer.valueOf(cells[2]));
                    continue;
                }
                if (row.startsWith(BODY)) {
                    body = new StringBuilder();
                    given.put(method(row), body);
                }
                if (body == null) {
                    throw new IOException("the rest has a row before its first body");
                }
                body.append(row).append('\n');
            }
        }
    }

    private void writeParts(
            final String name,
            final Collection<String> methods,
            final Map<String, Integer> parts,
            final Map<String, StringBuilder> given)
            throws IOException {
        final Deque<String> left = new ArrayDeque<>(methods);
        final String head;
        try (StoredRows rows = StoredRows.open(this.folder, METHODS)) {
            head = Objects.requireNonNull(rows.next());
        }
        for (int part = 1; part == 1 || parts.containsKey(file(name, part)); part++) {
            final String file = file(name, part);
            final Integer count = parts.get(file);
            if (count == null || count > left.size()) {
                throw new IOException("the rest names " + count + " methods for " + file + ", left are " + left.size());
            }
            long statements = 0;
            try (OutputStream out = new Light(Files.newOutputStream(StoredRows.path(this.folder, file)))) {
                write(out, head.replace(" " + METHODS + " ", " " + file + " ") + "\n");
                for (int i = 0; i < count; i++) {
                    final Body body = this.body(left.remove(), given);
                    statements += body.statements();
                    write(out, body.rows());
                }
                final String next = parts.containsKey(file(name, part + 1)) ? "next" : "last";
                write(out, RawFacts2.END + count + " " + statements + " " + next + "\n");
            }
        }
        if (!left.isEmpty()) {
            throw new IOException(left.size() + " methods stand in no part of " + name);
        }
    }

    private Body body(final String method, final Map<String, StringBuilder> given) throws IOException {
        final StringBuilder rows = given.get(method);
        if (rows != null) {
            final String text = rows.toString();
            return new Body(
                    text,
                    text.lines()
                            .filter(row -> !row.startsWith(BODY) && !row.startsWith(HANDLER))
                            .count());
        }
        final Body made = this.world.body(method);
        if (made == null) {
            throw new IOException("a method is neither in the jars nor in the rest: " + method);
        }
        return made;
    }

    private static void write(final OutputStream out, final String rows) throws IOException {
        out.write(rows.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String method(final String row) {
        return row.split(" ", 3)[1];
    }

    private static String file(final String name, final int part) {
        return part == 1 ? name : name + "-" + part;
    }

    /**
     * A body as it stands in a file.
     *
     * @param rows its rows, each character one byte
     * @param statements the number of its statements
     */
    record Body(String rows, long statements) {}

    /** What the key of a graph says about the inputs, by the first word of its rows. */
    private record Key(Map<String, List<String>> rows) {
        static Key read(final Path file) throws IOException {
            final Map<String, List<String>> rows = new HashMap<>();
            for (final String row : Files.readAllLines(file)) {
                final int blank = row.indexOf(' ');
                rows.computeIfAbsent(row.substring(0, blank), word -> new ArrayList<>())
                        .add(row.substring(blank + 1));
            }
            return new Key(rows);
        }

        String one(final String word) {
            final List<String> values = this.rows.getOrDefault(word, List.of());
            if (values.size() != 1) {
                throw new IllegalArgumentException(
                        "the key has " + values.size() + " rows with the word " + word + ", not one");
            }
            return values.getFirst();
        }

        String oneOrEmpty(final String word) {
            return this.rows.containsKey(word) ? this.one(word) : "";
        }

        void requireClient(final Path client) throws IOException {
            if (!CallGraphKey.sha256(client).equals(this.one("client"))) {
                throw new IllegalArgumentException("the game's jar is not the one of the key");
            }
        }

        /** The jars with the coordinates the key gives them, which the options name; the key must list just these. */
        List<CallGraphKey.Library> libraries(final List<Path> jars) throws IOException {
            final Map<String, Deque<String>> coordinates = new HashMap<>();
            for (final String row : this.rows.getOrDefault("lib", List.of())) {
                final int blank = row.lastIndexOf(' ');
                coordinates
                        .computeIfAbsent(row.substring(blank + 1), sum -> new ArrayDeque<>())
                        .add(row.substring(0, blank));
            }
            final List<CallGraphKey.Library> libraries = new ArrayList<>();
            for (final Path jar : jars) {
                final @Nullable Deque<String> named = coordinates.get(CallGraphKey.sha256(jar));
                if (named == null || named.isEmpty()) {
                    throw new IllegalArgumentException("a library is not in the key: " + jar.getFileName());
                }
                libraries.add(new CallGraphKey.Library(named.remove(), jar));
            }
            coordinates.values().removeIf(Deque::isEmpty);
            if (!coordinates.isEmpty()) {
                throw new IllegalArgumentException("libraries of the key are missing: " + coordinates.values());
            }
            return libraries;
        }
    }

    /** Packs at the lowest level. */
    private static final class Light extends BufferedOutputStream {
        private static final int BUFFER = 1 << 16;

        Light(final OutputStream file) throws IOException {
            super(
                    new GZIPOutputStream(new BufferedOutputStream(file, BUFFER), BUFFER) {
                        {
                            this.def.setLevel(Deflater.BEST_SPEED);
                        }
                    },
                    BUFFER);
        }
    }
}
