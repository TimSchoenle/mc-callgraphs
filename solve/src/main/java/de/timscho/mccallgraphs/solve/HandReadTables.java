package de.timscho.mccallgraphs.solve;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * The tables read by hand that the analysis reads beside its sources ({@link UnsafeOffsetUses#LIST}, {@link
 * ForeignUpcalls#LIST}, {@link UpcallPlugin#LIST}), and the one rule that decides which of their rows apply to an
 * analysed program: the readers take only those rows ({@link #applying}), and the key of a call graph has one line per
 * table over exactly those rows ({@link #keyLine}), so a row for a jar the program does not have neither changes what
 * the analysis reads nor the key of its graph.
 *
 * <p>Every table names a jar in one column ({@link #jarNames}): {@code client@<release>} for the client of one release
 * (the release as the build names it, {@value CallGraphRun#RELEASE}; the client of another release has other code), the
 * file name of a library jar (which holds the library's version), or {@value #JDK} for the analysed JDK. A row applies
 * when its jar is one of the program's. A row read for several releases' clients or several jars is one row per
 * release or jar. A row that names the client without its release fails every run that reads the table; the readers
 * check the form of every row of every jar they read, so a malformed row fails the runs that read it, and needs no key
 * line: it never gives a graph.
 *
 * <p>One reader reads one column of every row besides the rows that apply: the upcall plugin refuses a program that holds
 * a registering method some row names when no row of the program's jars names it ({@link Table#UPCALLS}), so that a new
 * version of a library is not analysed without its upcalls. The key line of that table covers that column of every row
 * too ({@link #crossValues}): a new registering method restales every graph, a row of a known registering method for
 * one jar only the graphs of that jar.
 */
final class HandReadTables {

    /** The value of {@link Table#crossColumn} of a table whose readers read no column of the rows of other jars. */
    private static final int NO_CROSS = -1;
    /** The header of a table that has none. */
    private static final String NO_HEADER = "";

    /** The jar name of the analysed JDK in the tables (never a jar file name: it does not end in .jar). */
    static final String JDK = "jdk";

    /** The directory of the library data of the analysed JDK, named as the JDK is in the tables. */
    static final String LIBRARY_DATA_JDK = JDK;

    /** The start of the jar name of a release's client in the tables: {@code client@<release>}. */
    static final String CLIENT_PREFIX = "client@";

    /** A client jar name without its release, which no row may have. */
    private static final String BARE_CLIENT = "client";

    private static final String PACKAGE = HandReadTables.class.getPackageName().replace('.', '/');

    private HandReadTables() {}

    /** A table read by hand. */
    enum Table {
        /** The read offset sites of {@code Unsafe} ({@link UnsafeOffsetUses}): jar, method, digest, reason[, fields]. */
        UNSAFE_OFFSET_USES(UnsafeOffsetUses.LIST, 0, NO_HEADER, NO_CROSS),
        /** The read uses of the foreign function API ({@link ForeignUpcalls}): kind, jar, method, digest, reason[, type]. */
        FOREIGN_USES(ForeignUpcalls.LIST, 1, NO_HEADER, NO_CROSS),
        /**
         * The registrations of upcalls ({@link UpcallPlugin}): a header line, then jar, registering method, argument,
         * callback, at, about. Its reader reads the registering method of every row ({@link #crossValues}).
         */
        UPCALLS(UpcallPlugin.LIST, 0, "jar\tregister\targument\tcallback\tat\tabout", 1);

        private final String file;
        private final int jarColumn;
        private final String header;
        private final int crossColumn;

        Table(final String file, final int jarColumn, final String header, final int crossColumn) {
            this.file = file;
            this.jarColumn = jarColumn;
            this.header = header;
            this.crossColumn = crossColumn;
        }

        /** The table's file name, beside the classes of this package. */
        String file() {
            return this.file;
        }

        /** The table's resource name on the class path, its path in this project's jar. */
        String resource() {
            return PACKAGE + "/" + this.file;
        }
    }

    /**
     * The rows of every copy of a table on the class path, in the order of the copies and their lines: no blank line, no
     * comment and no header line. A test adds its fixtures' rows with a resource of the same name.
     *
     * @param table the table
     * @return the row lines
     * @throws IOException if a copy cannot be read
     */
    static List<String> resourceRows(final Table table) throws IOException {
        final List<String> rows = new ArrayList<>();
        for (final URL copy :
                Collections.list(HandReadTables.class.getClassLoader().getResources(table.resource()))) {
            try (BufferedReader reader =
                    new BufferedReader(new InputStreamReader(copy.openStream(), StandardCharsets.UTF_8))) {
                rows.addAll(rows(table, reader));
            }
        }
        return List.copyOf(rows);
    }

    /**
     * The row lines of one copy of a table: no blank line, no comment and, for a table that has one, no header.
     *
     * @param table the table
     * @param reader the copy's lines
     * @return the row lines
     * @throws IOException if the copy cannot be read
     * @throws IllegalStateException if a row names the client without its release, or the first line of a table that
     *     has a header is not that header (a deleted header would drop the first row unseen)
     */
    static List<String> rows(final Table table, final BufferedReader reader) throws IOException {
        final List<String> rows = new ArrayList<>();
        boolean header = !table.header.isEmpty();
        for (String line = reader.readLine(); line != null; line = reader.readLine()) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            if (header) {
                if (!line.equals(table.header)) {
                    throw new IllegalStateException("the first line of " + table.file() + " is not its header ("
                            + table.header.replace("\t", "\\t") + "): " + line);
                }
                header = false;
                continue;
            }
            final String[] columns = line.split("\t", -1);
            if (columns.length > table.jarColumn
                    && (columns[table.jarColumn].equals(BARE_CLIENT)
                            || columns[table.jarColumn].equals(CLIENT_PREFIX))) {
                throw new IllegalStateException("a row of " + table.file() + " names the client without its release ("
                        + CLIENT_PREFIX + "<release>): " + line);
            }
            rows.add(line);
        }
        return rows;
    }

    /**
     * The release the run is for, as the build names it ({@value CallGraphRun#RELEASE}): it selects the client's rows.
     *
     * @return the release
     * @throws IllegalStateException if the run names none
     */
    static String release() {
        final String release = System.getProperty(CallGraphRun.RELEASE, "");
        if (release.isBlank()) {
            throw new IllegalStateException("the run names no release (" + CallGraphRun.RELEASE
                    + "), which selects the client's rows of the tables read by hand");
        }
        return release;
    }

    /**
     * The jar name of a release's client in the tables.
     *
     * @param release the release
     * @return {@code client@<release>}
     */
    static String client(final String release) {
        return CLIENT_PREFIX + release;
    }

    /**
     * The names under which the rows name the jars of a program: {@code client@<release>} for the client's ({@link
     * #client}), {@value #JDK} for the analysed JDK, and the file name of each library jar.
     *
     * @param release the release of the program's client ({@link #release})
     * @param libraries the library jars, as the analysis reads them or as the key names them (a view of a jar keeps its
     *     file name, {@link MultiReleaseJars})
     * @return the names
     */
    static Set<String> jarNames(final String release, final Collection<Path> libraries) {
        final Set<String> names = new LinkedHashSet<>();
        names.add(client(release));
        names.add(JDK);
        libraries.forEach(jar -> names.add(jar.getFileName().toString()));
        return names;
    }

    /**
     * The rows of a table that apply to a program, in their order: those whose jar is one of the program's. A row too
     * short to have the jar column applies, so its reader refuses it.
     *
     * @param table the table
     * @param rows the row lines, as {@link #resourceRows} gives them
     * @param jars the program's jar names ({@link #jarNames})
     * @return the row lines that apply
     */
    static List<String> applying(final Table table, final List<String> rows, final Set<String> jars) {
        return rows.stream()
                .filter(line -> {
                    final String[] columns = line.split("\t", -1);
                    return columns.length <= table.jarColumn || jars.contains(columns[table.jarColumn]);
                })
                .toList();
    }

    /**
     * The values of a table's cross column over every row of every jar, each once, sorted by UTF-8 bytes; empty for a
     * table whose reader reads no column of other jars' rows ({@link Table#UPCALLS} has one: the registering method). A
     * row too short to have the column has none (its reader refuses it).
     *
     * @param table the table
     * @param rows the row lines of every jar, as {@link #resourceRows} gives them
     * @return the values
     */
    static NavigableSet<String> crossValues(final Table table, final List<String> rows) {
        final NavigableSet<String> values = new TreeSet<>(CallGraphText.BYTE_ORDER);
        if (table.crossColumn == NO_CROSS) {
            return values;
        }
        for (final String line : rows) {
            final String[] columns = line.split("\t", -1);
            if (columns.length > table.crossColumn) {
                values.add(columns[table.crossColumn]);
            }
        }
        return values;
    }

    /**
     * The key line of a table for a program: {@code table <file> <sha256>}, the SHA-256 over the rows that apply
     * ({@link #applying}) in their order, each whole (its reason too) and ended by a line feed; for a table with a cross
     * column then a zero byte and that column of every row ({@link #crossValues}), each ended by a line feed. Comments,
     * blank lines, the header and the other columns of other jars' rows do not count. A table missing from this
     * project's jar gives the digest of no
     * rows: the readers of the offset and the foreign table then read none, and the upcall plugin fails without its
     * table. The key reads the copy in this project's jar, the readers every copy on the class path; a run's class path
     * holds only that one.
     *
     * @param table the table
     * @param text the table's text in this project's jar, or null if the jar has none
     * @param jars the program's jar names ({@link #jarNames})
     * @return the key line
     * @throws IOException if the table cannot be read
     */
    static String keyLine(final Table table, final @Nullable String text, final Set<String> jars) throws IOException {
        final List<String> rows;
        if (text == null) {
            rows = List.of();
        } else {
            try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
                rows = rows(table, reader);
            }
        }
        final MessageDigest digest = sha256();
        digest.update(CallGraphText.lines(applying(table, rows, jars)).getBytes(StandardCharsets.UTF_8));
        if (table.crossColumn != NO_CROSS) {
            digest.update((byte) 0);
            digest.update(
                    CallGraphText.lines(List.copyOf(crossValues(table, rows))).getBytes(StandardCharsets.UTF_8));
        }
        return "table " + table.file() + " " + CallGraphText.hex(digest.digest());
    }

    /**
     * The directories of the library data (the Tai-e fork's analysis option {@code library-data}) that apply to a
     * program, by the rule the fork opens them by: {@code <dir>/<name>/} for the file name of each library jar the
     * program has, and {@code <dir>/}{@value #LIBRARY_DATA_JDK}{@code /} for the analysed JDK. The key is sound only
     * while the fork opens no other path below the data directory (no file directly in it, no directory of a client
     * or a release): that is a requirement on the fork (its library data layout), which the pinned fork meets (it opens
     * only the directories of the class path and application class path jars and {@code jdk/}, its LibraryData
     * test); a fork that reads such a path must first get its key line here.
     *
     * @param libraries the library jars, as the key names them (a view of a jar keeps its file name)
     * @return the directory names, sorted by UTF-8 bytes
     */
    static NavigableSet<String> libraryDataDirectories(final Collection<Path> libraries) {
        final NavigableSet<String> names = new TreeSet<>(CallGraphText.BYTE_ORDER);
        names.add(LIBRARY_DATA_JDK);
        libraries.forEach(jar -> names.add(jar.getFileName().toString()));
        return names;
    }

    /**
     * The key lines of the library data that applies to a program ({@link #libraryDataDirectories}): one line {@code
     * data <name> <sha256>} per such directory that exists below the data directory, the SHA-256 over each of its files
     * (any depth) by its relative path and the SHA-256 of its bytes, sorted by path. A directory of a jar the program
     * does not have changes neither what the analysis reads nor the key; a directory added, removed or changed for one
     * of its jars changes its line.
     *
     * @param data the data directory, or null when the run names none (then no option can name one: a path in the
     *     options is refused, {@link ProfilePaths})
     * @param libraries the library jars, as the key names them
     * @return the lines, sorted by UTF-8 bytes
     * @throws IOException if a data file cannot be read
     */
    static List<String> libraryDataLines(final @Nullable Path data, final Collection<Path> libraries)
            throws IOException {
        if (data == null) {
            return List.of();
        }
        final List<String> lines = new ArrayList<>();
        for (final String name : libraryDataDirectories(libraries)) {
            final Path directory = data.resolve(name);
            if (!Files.isDirectory(directory)) {
                continue;
            }
            final NavigableMap<String, Path> files = new TreeMap<>(CallGraphText.BYTE_ORDER);
            try (Stream<Path> walk = Files.walk(directory)) {
                for (final Path file : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                    files.put(directory.relativize(file).toString().replace('\\', '/'), file);
                }
            }
            final MessageDigest digest = sha256();
            for (final Map.Entry<String, Path> file : files.entrySet()) {
                digest.update(file.getKey().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(CallGraphText.hex(sha256().digest(Files.readAllBytes(file.getValue())))
                        .getBytes(StandardCharsets.US_ASCII));
                digest.update((byte) '\n');
            }
            lines.add("data " + name + " " + CallGraphText.hex(digest.digest()));
        }
        return List.copyOf(lines);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform provides SHA-256", e);
        }
    }
}
