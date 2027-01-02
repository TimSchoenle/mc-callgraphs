package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * The key of a cached call graph: one line per input the analysis result depends on, sorted by UTF-8 bytes. The client
 * jar ({@code client <sha256>}), each library ({@code lib <coordinate> <sha256>}), the analysed JDK ({@code jdk
 * <runtime version> <sha256 of lib/modules>}), each jar of the analysis ({@code taie <coordinate> <sha256>}), this
 * project's jar in three digests over what runs ({@link PluginFiles}: each class file in its canonical form, without
 * debug attributes and in one member order, each resource by its bytes): the dump side ({@code dump-plugin <sha256>},
 * every file of the package {@code dump}, which only reads the solved result and writes the graph), the text side
 * ({@code text-plugin <sha256>}, the class files of the classes that write the graph's text from a solved export and the
 * world, {@link #TEXT_CLASSES}) and the solve side ({@code solve-plugin <sha256>}, every other file, which can change
 * what the analysis computes, except the tables read by hand), the tables read by hand ({@code table <file> <sha256>},
 * one line per table of {@link HandReadTables}, over only the rows that apply to the program: the rows of the release's
 * client, of the program's library jars and of the JDK, by the rule the readers take them by), the library data that
 * applies to the program
 * ({@code data <directory> <sha256>}, one line per directory of the program's library jars and of the JDK below the
 * library data directory, {@link HandReadTables#libraryDataLines}), the analysis options in canonical form without
 * those at their default value ({@code options ...}, {@link OptionDefaults}; a jar an option names is a placeholder,
 * {@link ProfilePaths}), the entries with the main class, the fingerprint roots and the fingerprint scopes ({@code entries <sha256>}) and the format ({@code format <n>}). The key
 * holds content hashes and versions only, never a path or a time.
 *
 * <p>The plugin digests are over the bytecode that runs, not the source text: a comment, Javadoc, a format change, a
 * renamed local variable or parameter, or a moved method without lambdas or anonymous classes leaves them equal (javac
 * numbers those in source order); a changed instruction, constant, signature,
 * flag or annotation changes them. The compiler is the build's own (Java 25 by its toolchain, which
 * pins the language version only, not the vendor or the update), the same toolchain as the analysed JDK of the {@code
 * jdk} line. Another javac that writes other bytecode for the same source changes the digest, which is sound (the
 * bytecode is what runs) and costs a solve; one that writes the same bytecode changes nothing. No line names the
 * compiler, as that would restale a graph whose code did not change.
 *
 * <p>A cached graph is current exactly when its {@code key.txt} equals the key computed from the current inputs; the
 * analysis runs only when it is not, and only when someone asks for it. A graph whose key still has the single {@code
 * plugin} line of the earlier key layout is stale: its {@code plugin}, {@code solve-plugin} and {@code dump-plugin}
 * components differ. So is a graph whose key has no {@code table} lines (the layout before the tables left the {@code
 * solve-plugin} digest): its {@code table} and {@code solve-plugin} components differ. The {@code format} line names the
 * text format of the graph's files ({@link CallGraphWriter#FORMAT}), which neither layout change touched.
 *
 * <p>What restales what. The tables and the library data are kept apart so that a new release's rows and data restale
 * no other release's graph:
 *
 * <ul>
 *   <li>A row of a library jar (its file name holds the version) changes the {@code table} line of the releases that
 *       ship that jar only; a row of a release's client ({@code client@<release>}) that release's only; a row of the JDK
 *       ({@code jdk}) every release's, as is the JDK itself (the {@code jdk} line).
 *   <li>The upcall table's reader also reads the registering method of every row (a program that holds one without a
 *       row of its own jars is refused, {@link HandReadTables#crossValues}): a row that names a registering method no
 *       other row names restales every release; one more jar's row of a named one only the releases of that jar.
 *   <li>Library data below {@code <dir>/<jar file name>/} restales the releases that ship the jar; below {@code
 *       <dir>/jdk/} every release.
 *   <li>A comment, a blank line or the header of a table, and a row's form check, restale nothing (a malformed row
 *       fails every run). A row's reason text counts: an edit of it restales the releases the row applies to.
 *   <li>A change of the bytecode of a reader of the tables, of the analysis code or of the Tai-e fork's code restales
 *       every graph ({@code solve-plugin}, {@code taie}); a change of only comments, names of locals or member order
 *       (without lambdas or anonymous classes, which javac numbers in source order) restales none; a dump side or text
 *       side change restales the dump or the text only (a replay, no solve).
 *   <li>An analysis option set to its default value is not in the {@code options} line, so writing a default out
 *       restales nothing; any other option change restales the releases of that profile.
 * </ul>
 *
 * <p>The split is sound only while no file of the solve side depends on a file of the dump side, and while the solve's
 * facts (the solved export, {@link SolvedExport}) depend on no file of the text side: a dump or text side edit leaves
 * the {@code solve-plugin} line unchanged, so a replay ({@link CallGraphRun#replay}) keeps the export's {@code
 * solve-plugin} line and writes the current {@code text-plugin} line beside it. A text side class the solve side
 * calls only to write the text after the export ({@link CallGraphDump}) keeps the split sound; a class of the text side
 * that a solve fact comes to depend on must leave {@link #TEXT_CLASSES}.
 */
public final class CallGraphKey {

    private static final String SHA_256 = "SHA-256";

    /** The path of this package below a source root, with a trailing slash. */
    private static final String PACKAGE = CallGraphKey.class.getPackageName().replace('.', '/') + "/";

    /** The path of the dump side's package below a source root, with a trailing slash. */
    private static final String DUMP_PACKAGE = PACKAGE + "dump/";

    /**
     * The internal names of the text side's classes: the classes that write the graph's text from a solved export and
     * the world, which no solve fact depends on; each with its nested, local and anonymous classes (the class files
     * whose name starts with it and {@code $}). A writer class missing here counts on the solve side, which only makes
     * the {@code solve-plugin} line change more often.
     */
    static final Set<String> TEXT_CLASSES = Set.of(
            PACKAGE + SolvedGraphDump.class.getSimpleName(),
            PACKAGE + CallGraphWriter.class.getSimpleName(),
            PACKAGE + LibraryPassages.class.getSimpleName(),
            PACKAGE + LibraryDowncalls.class.getSimpleName(),
            PACKAGE + AbsentReceivers.class.getSimpleName(),
            PACKAGE + SyntheticSites.class.getSimpleName(),
            PACKAGE + BciIndex.class.getSimpleName());

    private static final String CLASS_SUFFIX = ".class";

    /**
     * The paths in this project's jar of the files on no side: the tables read by hand ({@link HandReadTables}), as each
     * has a key line of its own over the rows that apply to the program, and the list of equal key lines ({@link
     * EqualKeyLines}), which is about keys and never read by a solve.
     */
    private static final Set<String> NO_SIDE = Stream.concat(
                    Stream.of(HandReadTables.Table.values()).map(HandReadTables.Table::resource),
                    Stream.of(PACKAGE + EqualKeyLines.RESOURCE))
            .collect(Collectors.toUnmodifiableSet());

    private CallGraphKey() {}

    /**
     * A library jar of the analysed class path.
     *
     * @param coordinate the library's coordinate, such as {@code group:name:version}
     * @param jar the jar
     */
    public record Library(String coordinate, Path jar) {}

    /**
     * Everything the analysis result depends on.
     *
     * @param client the client jar
     * @param release the client's release as the build names it ({@value CallGraphRun#RELEASE}), which selects the
     *     client's rows of the tables read by hand ({@link HandReadTables#jarNames})
     * @param libraries the libraries of the client
     * @param jdkVersion the analysed JDK's {@code java.runtime.version}
     * @param jdkHome the analysed JDK's home, which holds {@code lib/modules}
     * @param analysis every jar of the analysis's run time class path (Tai-e and what it depends on), except this
     *     project's own, which {@code plugin} covers
     * @param plugin this project's class path entry: its jar, or a directory of its compiled classes and resources
     * @param libraryData the directory of the library data (the Tai-e fork's option {@code library-data}), which need
     *     not exist; null when the run names none
     * @param options the analysis options, {@code name:value} separated by {@code ;}
     * @param main the main class the analysis starts from, as a binary name
     * @param entries further entry methods, as method keys
     * @param roots the fingerprint roots, as method keys (entries the client may not declare)
     * @param scopes the fingerprint scopes, as internal name prefixes (where a scope selector gives contexts)
     */
    public record Inputs(
            Path client,
            String release,
            List<Library> libraries,
            String jdkVersion,
            Path jdkHome,
            List<Library> analysis,
            Path plugin,
            @Nullable Path libraryData,
            String options,
            String main,
            List<String> entries,
            List<String> roots,
            List<String> scopes) {}

    /**
     * Computes the key of the inputs.
     *
     * @param inputs the inputs
     * @return the key's lines, sorted by UTF-8 bytes
     * @throws IOException if an input cannot be read
     * @throws IllegalArgumentException if the options are malformed or name a path, or two libraries share a coordinate
     */
    public static List<String> compute(final Inputs inputs) throws IOException {
        final NavigableSet<String> lines = new TreeSet<>(CallGraphText.BYTE_ORDER);
        lines.add("client " + sha256(inputs.client()));
        addJars(lines, "lib", inputs.libraries());
        lines.add("jdk " + inputs.jdkVersion() + " "
                + sha256(inputs.jdkHome().resolve("lib").resolve("modules")));
        if (inputs.analysis().isEmpty()) {
            throw new IllegalArgumentException("the analysis class path is empty");
        }
        addJars(lines, "taie", inputs.analysis());
        final NavigableMap<String, String> files = PluginFiles.digests(inputs.plugin());
        final NavigableMap<String, String> solveFiles = new TreeMap<>(CallGraphText.BYTE_ORDER);
        final NavigableMap<String, String> dumpFiles = new TreeMap<>(CallGraphText.BYTE_ORDER);
        final NavigableMap<String, String> textFiles = new TreeMap<>(CallGraphText.BYTE_ORDER);
        splitFiles(files, solveFiles, dumpFiles, textFiles);
        if (solveFiles.isEmpty()) {
            throw new IOException("no solve side file in " + inputs.plugin());
        }
        lines.add("solve-plugin " + filesDigest(solveFiles));
        lines.add("dump-plugin " + filesDigest(dumpFiles));
        lines.add("text-plugin " + filesDigest(textFiles));
        final List<Path> libraryJars =
                inputs.libraries().stream().map(Library::jar).toList();
        final Set<String> jars = HandReadTables.jarNames(inputs.release(), libraryJars);
        for (final HandReadTables.Table table : HandReadTables.Table.values()) {
            final byte[] text = PluginFiles.read(inputs.plugin(), table.resource());
            lines.add(HandReadTables.keyLine(
                    table, text == null ? null : new String(text, StandardCharsets.UTF_8), jars));
        }
        lines.addAll(HandReadTables.libraryDataLines(inputs.libraryData(), libraryJars));
        ProfilePaths.requireNoPath(inputs.options());
        lines.add("options "
                + OptionDefaults.withoutDefaults(canonicalOptions(inputs.options()), OptionDefaults.pointerAnalysis()));
        final NavigableSet<String> entries = new TreeSet<>(CallGraphText.BYTE_ORDER);
        entries.addAll(inputs.entries());
        final List<String> entryLines = new ArrayList<>();
        entryLines.add("main " + inputs.main());
        entryLines.addAll(entries);
        final NavigableSet<String> roots = new TreeSet<>(CallGraphText.BYTE_ORDER);
        roots.addAll(inputs.roots());
        roots.forEach(root -> entryLines.add("root " + root));
        final NavigableSet<String> scopes = new TreeSet<>(CallGraphText.BYTE_ORDER);
        scopes.addAll(inputs.scopes());
        scopes.forEach(scope -> entryLines.add("scope " + scope));
        lines.add("entries " + sha256(CallGraphText.lines(entryLines).getBytes(StandardCharsets.UTF_8)));
        lines.add("format " + CallGraphWriter.FORMAT);
        return List.copyOf(lines);
    }

    /** Adds one line {@code component coordinate sha256} per jar; a coordinate may appear once. */
    private static void addJars(final Set<String> lines, final String component, final List<Library> jars)
            throws IOException {
        final Set<String> coordinates = new HashSet<>();
        for (final Library library : jars) {
            if (!coordinates.add(library.coordinate())) {
                throw new IllegalArgumentException(
                        "two " + component + " jars have the coordinate " + library.coordinate());
            }
            lines.add(component + " " + library.coordinate() + " " + sha256(library.jar()));
        }
    }

    /**
     * Returns analysis options in canonical form: {@code name:value} pairs sorted by name, separated by {@code ;}.
     *
     * @param options the options, {@code name:value} separated by {@code ;}
     * @return the canonical form
     * @throws IllegalArgumentException if a pair has no name or a name repeats
     */
    public static String canonicalOptions(final String options) {
        final NavigableMap<String, String> pairs = new TreeMap<>(CallGraphText.BYTE_ORDER);
        for (final String pair : options.split(";", -1)) {
            final String trimmed = pair.strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            final int colon = trimmed.indexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("not an option name:value: " + trimmed);
            }
            final String name = trimmed.substring(0, colon).strip();
            if (pairs.put(name, trimmed.substring(colon + 1).strip()) != null) {
                throw new IllegalArgumentException("the option " + name + " repeats");
            }
        }
        final List<String> canonical = new ArrayList<>();
        pairs.forEach((name, value) -> canonical.add(name + ":" + value));
        return String.join(";", canonical);
    }

    /**
     * Returns whether the call graph in a directory is current: its {@code key.txt} equals the key, line by line or by
     * the list and the rule of {@link EqualKeyLines}.
     *
     * @param directory the version's call graph directory
     * @param key the key computed from the current inputs
     * @return whether it is current
     * @throws IOException if the key file exists but cannot be read
     */
    public static boolean isCurrent(final Path directory, final List<String> key) throws IOException {
        return stale(directory, key).isEmpty();
    }

    /**
     * Fails unless the call graph in a directory is current; never starts the analysis.
     *
     * @param directory the version's call graph directory
     * @param key the key computed from the current inputs
     * @param command the command that brings the call graph up to date
     * @throws IOException if the key file exists but cannot be read
     * @throws IllegalStateException naming the components that differ, or that no graph is cached, and the command, if
     *     it is not current
     */
    public static void requireCurrent(final Path directory, final List<String> key, final String command)
            throws IOException {
        if (!Files.isRegularFile(directory.resolve(CallGraphWriter.KEY))) {
            throw new IllegalStateException("no call graph " + directory.getFileName() + " is cached; run: " + command);
        }
        final List<String> stale = stale(directory, key);
        if (!stale.isEmpty()) {
            throw new IllegalStateException("the call graph " + directory.getFileName() + " is not current ("
                    + String.join(", ", stale) + " changed); run: " + command);
        }
    }

    /** The components whose line differs between the stored key and the key, sorted; all of them without a file. */
    private static List<String> stale(final Path directory, final List<String> key) throws IOException {
        final Path file = directory.resolve(CallGraphWriter.KEY);
        final List<String> stored = Files.isRegularFile(file)
                ? List.of(Files.readString(file, StandardCharsets.UTF_8).split("\n", -1))
                : List.of();
        final NavigableSet<String> components = new TreeSet<>(CallGraphText.BYTE_ORDER);
        final Set<String> storedLines = new HashSet<>(stored);
        storedLines.remove("");
        final Set<String> keyLines = new HashSet<>(key);
        final EqualKeyLines equal = EqualKeyLines.ofModule();
        equal.without(keyLines, storedLines).forEach(line -> components.add(component(line)));
        equal.without(storedLines, keyLines).forEach(line -> components.add(component(line)));
        return List.copyOf(components);
    }

    /**
     * The component a key line belongs to: its first word, and the coordinate of a library, the file of a table or the
     * directory of library data.
     */
    private static String component(final String line) {
        final String[] words = line.split(" ", -1);
        final boolean named = words[0].equals("lib")
                || words[0].equals("taie")
                || words[0].equals("table")
                || words[0].equals("data");
        return named && words.length > 1 ? words[0] + " " + words[1] : words[0];
    }

    /**
     * Sorts the files of this project's class path entry, by their path in it, into the solve, the dump and the text
     * side: a file is on the dump side when its path starts with {@link #DUMP_PACKAGE}, on the text side when it is a
     * class file of one of {@link #TEXT_CLASSES} or of a class nested in one; a file of
     * {@link #NO_SIDE} is on none.
     */
    private static void splitFiles(
            final Map<String, String> files,
            final Map<String, String> solve,
            final Map<String, String> dump,
            final Map<String, String> text) {
        for (final Map.Entry<String, String> file : files.entrySet()) {
            final String path = file.getKey();
            if (NO_SIDE.contains(path)) {
                continue;
            }
            if (path.startsWith(DUMP_PACKAGE)) {
                dump.put(path, file.getValue());
            } else if (textClass(path)) {
                text.put(path, file.getValue());
            } else {
                solve.put(path, file.getValue());
            }
        }
    }

    /** Whether a path is the class file of a text side class or of a class nested in one. */
    private static boolean textClass(final String path) {
        if (!path.endsWith(CLASS_SUFFIX)) {
            return false;
        }
        final String name = path.substring(0, path.length() - CLASS_SUFFIX.length());
        final int nested = name.indexOf('$', PACKAGE.length());
        return TEXT_CLASSES.contains(nested < 0 ? name : name.substring(0, nested));
    }

    /** SHA-256 over files, each by its path and its digest ({@link PluginFiles}), in the map's order. */
    private static String filesDigest(final NavigableMap<String, String> files) {
        final MessageDigest digest = digest();
        for (final Map.Entry<String, String> file : files.entrySet()) {
            digest.update(file.getKey().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(file.getValue().getBytes(StandardCharsets.US_ASCII));
            digest.update((byte) '\n');
        }
        return CallGraphText.hex(digest.digest());
    }

    private static String sha256(final Path file) throws IOException {
        final MessageDigest digest = digest();
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return CallGraphText.hex(digest.digest());
    }

    private static String sha256(final byte[] bytes) {
        return CallGraphText.hex(digest().digest(bytes));
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance(SHA_256);
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform provides SHA-256", e);
        }
    }
}
