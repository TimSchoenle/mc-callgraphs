package de.timscho.mccallgraphs.finish;

import de.timscho.mccallgraphs.packer.FileFact;
import de.timscho.mccallgraphs.store.GraphName;
import de.timscho.mccallgraphs.store.ReleaseList;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Makes the list of files for the release of a packed run: the published files, and everything of the recipe that is
 * needed to make the graph again. The solver's jars that no public place has are put beside it, as they have to go into
 * the release.
 */
final class ReleaseFiles {

    /** The folder with the solver's jars that belong into the release. */
    static final String SOLVER = "solver";

    private static final int COLUMNS = 7;
    private static final int NAME = 1;
    private static final int VALUE = 2;
    private static final int BYTES = 3;
    private static final int SHA_256 = 5;
    private static final int ADDRESS = 6;

    private final Path folder;
    private final GraphName graph;
    private final Map<String, String> addresses;
    private final List<List<String>> recipe;

    private ReleaseFiles(
            final Path folder,
            final GraphName graph,
            final Map<String, String> addresses,
            final List<List<String>> recipe) {
        this.folder = folder;
        this.graph = graph;
        this.addresses = addresses;
        this.recipe = recipe;
    }

    /**
     * Writes the list, and the jars that go with it.
     *
     * @param folder the folder of a packed run
     * @param graph the name its release gets
     * @param solverAddresses for each jar of the solver its address, or {@link ReleaseList#SAME_RELEASE}
     * @return the list
     */
    static FileFact write(final Path folder, final GraphName graph, final Path solverAddresses) throws IOException {
        final Map<String, String> addresses = new HashMap<>();
        for (final List<String> row : rows(solverAddresses, 2)) {
            addresses.put(row.getFirst(), row.getLast());
        }
        return new ReleaseFiles(folder, graph, addresses, rows(folder.resolve("recipe.tsv"), COLUMNS)).write();
    }

    private FileFact write() throws IOException {
        this.requireFact("game", this.graph.version());
        this.requireFact("side", this.graph.side());
        if (!this.graph.side().equals("client")) {
            // its program lies in a jar with other jars, which the store cannot take apart yet
            throw new IOException("only the graph of a client can be released");
        }
        final List<ReleaseList.Entry> entries = new ArrayList<>(this.published());
        entries.addAll(this.inputs());
        entries.addAll(this.solver());
        final Path list = this.folder.resolve(FinishCommand.PACK).resolve(ReleaseList.FILE);
        Files.writeString(list, ReleaseList.write(this.graph, entries));
        return Sums.fact(list, ReleaseList.FILE);
    }

    private void requireFact(final String name, final String value) throws IOException {
        final List<String> held = this.recipe.stream()
                .filter(row -> row.getFirst().equals("RECIPE") && row.get(NAME).equals(name))
                .map(row -> row.get(VALUE))
                .toList();
        if (!held.equals(List.of(value))) {
            throw new IOException("the recipe names " + name + " " + held + ", the release would be " + this.graph);
        }
    }

    private List<ReleaseList.Entry> published() throws IOException {
        final List<Path> files;
        try (Stream<Path> all =
                Files.list(this.folder.resolve(FinishCommand.PACK).resolve(FinishCommand.PUBLISHED))) {
            files = all.sorted().toList();
        }
        final List<ReleaseList.Entry> entries = new ArrayList<>();
        for (final Path file : files) {
            final FileFact fact = Sums.fact(file, String.valueOf(file.getFileName()));
            entries.add(new ReleaseList.Entry(
                    ReleaseList.Role.PUBLISHED, fact.file(), ReleaseList.SAME_RELEASE, fact.bytes(), fact.sha256()));
        }
        return entries;
    }

    private List<ReleaseList.Entry> inputs() throws IOException {
        final List<ReleaseList.Entry> entries = new ArrayList<>();
        for (final List<String> row : this.recipe) {
            if (!row.getFirst().equals("INPUT")) {
                continue;
            }
            final String[] what = row.get(NAME).split(" ", 2);
            final String file = row.get(ADDRESS).substring(row.get(ADDRESS).lastIndexOf('/') + 1);
            switch (what[0]) {
                case "CLIENT" -> entries.add(entry(ReleaseList.Role.PROGRAM, file, row));
                case "LIBRARY" -> entries.add(entry(ReleaseList.Role.LIBRARY, file, row));
                case "RUNTIME" -> entries.add(entry(ReleaseList.Role.RUNTIME, what[1], row));
                case "VERSION" -> {
                    // It only names the other files.
                }
                default -> throw new IOException("the recipe has an input of another kind: " + row.get(NAME));
            }
        }
        return entries;
    }

    private static ReleaseList.Entry entry(final ReleaseList.Role role, final String name, final List<String> row) {
        return new ReleaseList.Entry(role, name, row.get(ADDRESS), Long.parseLong(row.get(BYTES)), row.get(SHA_256));
    }

    /** The jars the run used, each compared with the recipe once more. */
    private List<ReleaseList.Entry> solver() throws IOException {
        final Map<String, String> wanted = new HashMap<>();
        for (final List<String> row : this.recipe) {
            if (row.getFirst().equals("SOLVER")) {
                wanted.put(row.get(NAME), row.get(BYTES) + " " + row.get(SHA_256));
            }
        }
        final Path ours =
                Files.createDirectories(this.folder.resolve(FinishCommand.PACK).resolve(SOLVER));
        final List<ReleaseList.Entry> entries = new ArrayList<>();
        for (final Path jar : RunCommand.read(this.folder.resolve("start").resolve("command.txt"))
                .solver()) {
            final FileFact fact = Sums.fact(jar, String.valueOf(jar.getFileName()));
            if (!(fact.bytes() + " " + fact.sha256()).equals(wanted.remove(fact.file()))) {
                throw new IOException("a jar of the solver is not the one of the recipe: " + fact.file());
            }
            final String address = this.addresses.get(fact.file());
            if (address == null) {
                throw new IOException("no address is known for a jar of the solver: " + fact.file());
            }
            if (address.equals(ReleaseList.SAME_RELEASE)) {
                Files.copy(jar, ours.resolve(fact.file()));
            }
            entries.add(
                    new ReleaseList.Entry(ReleaseList.Role.SOLVER, fact.file(), address, fact.bytes(), fact.sha256()));
        }
        if (!wanted.isEmpty()) {
            throw new IOException("the recipe names jars of the solver that the run did not use: " + wanted.keySet());
        }
        return entries;
    }

    private static List<List<String>> rows(final Path file, final int columns) throws IOException {
        final List<List<String>> rows = new ArrayList<>();
        for (final String line : Files.readAllLines(file)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            final List<String> row = List.of(line.split("\t", -1));
            if (row.size() != columns) {
                throw new IOException(file.getFileName() + " has a row of another form");
            }
            rows.add(row);
        }
        return rows;
    }
}
