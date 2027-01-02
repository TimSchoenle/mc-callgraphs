package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The files of this repository a run reads.
 *
 * @param module the folder of the module {@code solve}
 * @param version the version of the game
 * @param side the side of the game
 */
record Repository(Path module, String version, Side side) {

    /** The file name of the page of premises. */
    static final String PREMISES = "premises.md";

    /** The lists of containers and the options that name them, which also name the folders. */
    static final Map<String, String> LISTS = Map.of(
            "container-owners", "container-receiver-owners",
            "shared-containers", "container-receiver-shared");

    private static final Pattern VERSION = Pattern.compile("[0-9]+(\\.[0-9]+)+");

    /**
     * The files for one version.
     *
     * @throws RefusedException if there is no folder for the version
     */
    static Repository of(final Path module, final String version, final Side side) throws RefusedException {
        if (!VERSION.matcher(version).matches()) {
            throw new RefusedException(Fault.Kind.USE, "no version number: " + version);
        }
        final Repository repository = new Repository(module, version, side);
        if (!Files.isDirectory(repository.folder())) {
            throw new RefusedException(Fault.Kind.USE, "no folder for version " + version);
        }
        return repository;
    }

    private Path folder() {
        return this.module.resolve("versions").resolve(this.version);
    }

    /** A file of the version. */
    Path file(final String name) {
        return this.folder().resolve(name);
    }

    /**
     * A list of containers.
     *
     * @throws RefusedException if it is not the one whose checksum the version names
     */
    String list(final String name) throws IOException, RefusedException {
        final Path file = this.file(name + ".txt");
        final String held = Digests.of(file);
        for (final List<String> row : Table.read(this.file("lists.tsv"), 2)) {
            if (row.getFirst().equals(name + ".txt")) {
                if (row.get(1).equals(held)) {
                    return Files.readString(file);
                }
                throw new RefusedException(
                        Fault.Kind.LIST_CHECKSUM, name + " has SHA-256 " + held + ", lists.tsv says " + row.get(1));
            }
        }
        throw new RefusedException(Fault.Kind.LIST_CHECKSUM, "lists.tsv has no row for " + name);
    }

    Path libraryNotes() {
        return this.module.resolve("libraries");
    }

    /** The table of the one Java the solver may run on. */
    Path solverJava() {
        return this.module.resolve("solver-java.tsv");
    }

    /** The page with everything the analysis takes for granted. */
    Path premises() {
        return this.module.resolveSibling("docs").resolve("reference").resolve(PREMISES);
    }

    Path messages() {
        return this.module.resolve("messages.tsv");
    }

    /** The settings all client runs have. */
    Path commonProfile() {
        return this.module.resolve("profiles").resolve("client.properties");
    }

    List<InputFile> inputs() throws IOException, RefusedException {
        final List<InputFile> files = new ArrayList<>();
        for (final List<String> row : Table.read(this.file("inputs.tsv"), InputFile.COLUMNS)) {
            files.add(InputFile.of(row));
        }
        return List.copyOf(files);
    }

    /** The changes of the common settings for this side and version, in the order they are made. */
    List<Setting> settings() throws IOException, RefusedException {
        final List<Setting> settings = new ArrayList<>();
        final Path profiles = this.module.resolve("profiles");
        for (final List<String> row : Table.read(profiles.resolve("client-run.tsv"), Setting.COLUMNS)) {
            settings.add(Setting.of(row));
        }
        if (this.side == Side.SERVER) {
            for (final List<String> row : Table.read(profiles.resolve("server.tsv"), Setting.COLUMNS)) {
                settings.add(Setting.of(row));
            }
        }
        for (final List<String> row : Table.read(this.file("settings.tsv"), Setting.COLUMNS + 1)) {
            if (this.side.has(row.getFirst())) {
                settings.add(Setting.of(row.subList(1, row.size())));
            }
        }
        return List.copyOf(settings);
    }

    /** The line the analysis must write about the classes it reads, if the version knows it for this side. */
    Optional<String> world() throws IOException, RefusedException {
        for (final List<String> row : this.rows("world.tsv", 4)) {
            if (row.get(1).equals("run")) {
                return Optional.of(row.get(2) + " classes with " + row.get(3) + " methods in the world");
            }
        }
        return Optional.empty();
    }

    /** The checksum of the accepted graph's calls, if there is an accepted graph for this side. */
    Optional<String> calls() throws IOException, RefusedException {
        final List<List<String>> rows = this.rows("calls.tsv", 2);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst().get(1));
    }

    /** The rows of this side in an optional file of the version; the side is the first column. */
    List<List<String>> rows(final String name, final int columns) throws IOException, RefusedException {
        final Path file = this.file(name);
        if (!Files.exists(file)) {
            return List.of();
        }
        return Table.read(file, columns).stream()
                .filter(row -> this.side.has(row.getFirst()))
                .toList();
    }
}
