package de.timscho.mccallgraphs.store;

import de.timscho.mccallgraphs.fetch.Checksum;
import de.timscho.mccallgraphs.fetch.WantedFile;
import java.net.URI;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The file {@code files.tsv} of a release: everything that is needed to make the graph again, each with address, size
 * and SHA-256. The first two rows name the form and the graph, so that an old list put up under a new name is refused.
 *
 * <p>The list comes from elsewhere. Its names become files on this machine, so each has to be one of a few forms, and
 * none can lead out of its folder.
 */
public final class ReleaseList {

    /** The name of the list in a release. */
    public static final String FILE = "files.tsv";

    /** In place of an address: the file is one of the same release. */
    public static final String SAME_RELEASE = "-";

    private static final String FORM = "form\t1";
    private static final String GRAPH = "graph\t";
    private static final int COLUMNS = 5;
    private static final int HEAD = 2;

    private final Map<Role, List<Entry>> entries;

    private ReleaseList(final Map<Role, List<Entry>> entries) {
        this.entries = entries;
    }

    /** What a file is for, and which names it may have. */
    public enum Role {
        /** A file of the graph in its published form. */
        PUBLISHED("[a-z]{1,40}(-[a-z0-9]{1,20})?\\.(txt|bin)\\.xz|contents\\.tsv|inputs\\.tsv|digests\\.txt"),
        /** The jar of the game. */
        PROGRAM("[A-Za-z0-9][A-Za-z0-9._+-]{0,150}\\.jar"),
        /** A library of the game; their order is that of the class path. */
        LIBRARY("[A-Za-z0-9][A-Za-z0-9._+-]{0,150}\\.jar"),
        /** A file of the Java the game comes with. */
        RUNTIME("release|lib/modules"),
        /** A jar of the solver, which makes the bodies of the methods from the jars; in order, too. */
        SOLVER("[A-Za-z0-9][A-Za-z0-9._+-]{0,150}\\.jar");

        private final Pattern names;

        Role(final String names) {
            this.names = Pattern.compile(names);
        }

        /** The word in the list. */
        String word() {
            return this.name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * A file.
     *
     * @param role what it is for
     * @param name its name
     * @param address where it is, or {@link #SAME_RELEASE}
     * @param bytes its size
     * @param sha256 its checksum
     */
    public record Entry(Role role, String name, String address, long bytes, String sha256) {

        WantedFile wanted(final URI release) throws StoreException {
            try {
                final URI at =
                        this.address.equals(SAME_RELEASE) ? release.resolve(this.name) : URI.create(this.address);
                return new WantedFile(at, this.bytes, List.of(Checksum.sha256(this.sha256)));
            } catch (final IllegalArgumentException e) {
                throw new StoreException("the list of files has a wrong address or checksum for " + this.name, e);
            }
        }
    }

    /**
     * Writes a list.
     *
     * @param graph the name of the graph
     * @param entries its files
     * @return the content of the file
     * @throws StoreException if {@link #read} would not take it
     */
    public static String write(final GraphName graph, final List<Entry> entries) throws StoreException {
        final StringBuilder text = new StringBuilder(FORM + "\n" + GRAPH + graph + "\n");
        for (final Entry entry : entries) {
            text.append(String.join(
                            "\t",
                            entry.role().word(),
                            entry.name(),
                            entry.address(),
                            Long.toString(entry.bytes()),
                            entry.sha256()))
                    .append('\n');
        }
        read(text.toString(), graph);
        return text.toString();
    }

    /**
     * Reads a list.
     *
     * @param text its content
     * @param graph the graph it has to be of
     * @return the list
     * @throws StoreException if it is of another graph, of another form, or has not every file that is needed
     */
    static ReleaseList read(final String text, final GraphName graph) throws StoreException {
        final List<String> rows = text.lines().toList();
        if (rows.size() < HEAD || !rows.getFirst().equals(FORM)) {
            throw new StoreException("the list of files of " + graph + " has a form this version does not know");
        }
        if (!rows.get(1).equals(GRAPH + graph)) {
            throw new StoreException("the list of files is not that of " + graph + " but says: " + rows.get(1));
        }
        final Map<Role, List<Entry>> entries = new EnumMap<>(Role.class);
        for (final Role role : Role.values()) {
            entries.put(role, new ArrayList<>());
        }
        final Set<String> names = new HashSet<>();
        for (final String row : rows.subList(HEAD, rows.size())) {
            final Entry entry = entry(row);
            // two names that differ in the case only are one file on some systems
            if (!names.add(entry.role() + " " + entry.name().toLowerCase(Locale.ROOT))) {
                throw new StoreException("the list of files names a file twice: " + row);
            }
            entries.computeIfAbsent(entry.role(), _ -> new ArrayList<>()).add(entry);
        }
        final ReleaseList list = new ReleaseList(entries);
        if (!list.isWhole()) {
            throw new StoreException("the list of files of " + graph + " has not every file that is needed");
        }
        return list;
    }

    private boolean isWhole() {
        return this.of(Role.PROGRAM).size() == 1
                && this.of(Role.RUNTIME).size() == 2
                && !this.of(Role.SOLVER).isEmpty()
                && this.of(Role.PUBLISHED).stream().anyMatch(one -> one.name().equals("contents.tsv"));
    }

    private static Entry entry(final String row) throws StoreException {
        final List<String> columns = List.of(row.split("\t", -1));
        if (columns.size() == COLUMNS && columns.get(3).matches("[0-9]{1,12}")) {
            for (final Role role : Role.values()) {
                if (role.word().equals(columns.getFirst())
                        && role.names.matcher(columns.get(1)).matches()) {
                    return new Entry(
                            role, columns.get(1), columns.get(2), Long.parseLong(columns.get(3)), columns.get(4));
                }
            }
        }
        throw new StoreException("a row of the list of files has another form: " + row);
    }

    /** The files of a role, in the order of the list. */
    List<Entry> of(final Role role) {
        return List.copyOf(this.entries.getOrDefault(role, List.of()));
    }
}
