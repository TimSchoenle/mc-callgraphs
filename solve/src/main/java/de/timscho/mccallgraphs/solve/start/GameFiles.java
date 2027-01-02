package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.fetch.Fetcher;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;

/**
 * The files of the game a run reads.
 *
 * @param program the jar that is analysed
 * @param client the client's jar
 * @param libraries the libraries in the order of the class path
 * @param runtime the folder of the Java runtime
 */
record GameFiles(Path program, Path client, List<Library> libraries, Path runtime) {

    /** The name of the client in the folder of the inputs. */
    static final String CLIENT = "client.jar";

    /** The name of the version file there. */
    static final String VERSION = "version.json";

    private static final int BUNDLE_COLUMNS = 3;
    private static final String CLASS = ".class";

    /**
     * Gets what is not there yet, and checks everything.
     *
     * @param fetcher gets the files
     * @param files the files of the version
     * @param side the side that is analysed
     * @param folder where they go
     * @return the files
     */
    static GameFiles fetch(final Fetcher fetcher, final List<InputFile> files, final Side side, final Path folder)
            throws IOException, InterruptedException, RefusedException {
        final List<Library> libraries = new ArrayList<>();
        final Set<String> names = new HashSet<>();
        Path client = null;
        Path bundle = null;
        final Path runtime = folder.resolve("runtime");
        for (final InputFile file : files) {
            if (!file.isFor(side)) {
                continue;
            }
            final Path target = switch (file.role()) {
                case CLIENT -> folder.resolve(CLIENT);
                case SERVER -> folder.resolve("bundle.jar");
                case LIBRARY -> folder.resolve("libraries").resolve(file.file());
                case RUNTIME -> inside(runtime, file.name());
                case VERSION -> folder.resolve(VERSION);
            };
            if (!names.add(target.toString())) {
                throw new RefusedException(
                        Fault.Kind.GAME_FILE, "inputs.tsv names two files for one place: " + target.getFileName());
            }
            fetcher.fetch(file.wanted(), target);
            switch (file.role()) {
                case CLIENT -> client = target;
                case SERVER -> bundle = target;
                case LIBRARY -> libraries.add(new Library(file.name(), target));
                case RUNTIME, VERSION -> {
                    // Their places are known.
                }
            }
        }
        if (client == null || !Files.exists(runtime.resolve("lib").resolve("modules"))) {
            throw new RefusedException(Fault.Kind.GAME_FILE, "inputs.tsv names no client or no runtime");
        }
        if (side == Side.CLIENT) {
            return new GameFiles(client, client, List.copyOf(libraries), runtime);
        }
        return unpack(bundle, client, runtime, folder);
    }

    /**
     * Requires that no class stands with different content in two jars: the key of the graph names each jar and not their
     * order, which would decide then.
     *
     * @throws RefusedException naming each such class
     */
    void requireOneMeaning() throws IOException, RefusedException {
        final List<Path> jars = new ArrayList<>(List.of(this.program));
        this.libraries.forEach(library -> jars.add(library.jar()));
        SolverJars.requireOneMeaning(jars);
    }

    /** The server's program and libraries out of the jar that Mojang bundles them in, each checked by the bundle's own lists. */
    private static GameFiles unpack(
            final @Nullable Path bundle, final Path client, final Path runtime, final Path folder)
            throws IOException, RefusedException {
        if (bundle == null) {
            throw new RefusedException(Fault.Kind.GAME_FILE, "inputs.tsv names no server");
        }
        try (ZipFile zip = new ZipFile(bundle.toFile())) {
            final List<List<String>> versions = listed(zip, "versions");
            if (versions.size() != 1) {
                throw new RefusedException(
                        Fault.Kind.GAME_FILE, "the server's bundle has " + versions.size() + " programs");
            }
            final Path program = folder.resolve("server.jar");
            extract(zip, "versions", versions.getFirst(), program);
            final List<Library> libraries = new ArrayList<>();
            final Set<Path> places = new HashSet<>();
            for (final List<String> row : listed(zip, "libraries")) {
                final String path = row.get(2);
                final Path target =
                        inside(folder.resolve("server-libraries"), path.substring(path.lastIndexOf('/') + 1));
                if (!places.add(target)) {
                    throw new RefusedException(
                            Fault.Kind.GAME_FILE, "the server's bundle has two libraries " + target.getFileName());
                }
                extract(zip, "libraries", row, target);
                libraries.add(new Library(row.get(1), target));
            }
            return new GameFiles(program, client, List.copyOf(libraries), runtime);
        }
    }

    /** The rows of a list in the bundle: SHA-256, name, path. */
    private static List<List<String>> listed(final ZipFile zip, final String kind)
            throws IOException, RefusedException {
        final List<List<String>> rows = new ArrayList<>();
        final String text;
        try (InputStream in = zip.getInputStream(entry(zip, "META-INF/" + kind + ".list"))) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (final String line : text.lines().toList()) {
            if (line.isBlank()) {
                continue;
            }
            final List<String> row = List.of(line.split("\t", -1));
            if (row.size() != BUNDLE_COLUMNS) {
                throw new RefusedException(
                        Fault.Kind.GAME_FILE, "a strange line in the bundle's list of " + kind + ": " + line);
            }
            rows.add(row);
        }
        return rows;
    }

    private static void extract(final ZipFile zip, final String kind, final List<String> row, final Path target)
            throws IOException, RefusedException {
        final Path folder = Objects.requireNonNull(target.getParent(), "a target has a folder");
        Files.createDirectories(folder);
        final Path part = Files.createTempFile(folder, "unpack-", ".part");
        try {
            try (InputStream in = zip.getInputStream(entry(zip, "META-INF/" + kind + "/" + row.get(2)))) {
                Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
            }
            final String held = Digests.of(part);
            if (!held.equals(row.getFirst())) {
                throw new RefusedException(
                        Fault.Kind.GAME_FILE,
                        row.get(2) + " has SHA-256 " + held + ", the bundle's list says " + row.getFirst());
            }
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private static ZipEntry entry(final ZipFile zip, final String name) throws RefusedException {
        return Optional.ofNullable(zip.getEntry(name))
                .orElseThrow(() -> new RefusedException(Fault.Kind.GAME_FILE, "the server's bundle has no " + name));
    }

    /** A place below a folder; a name that leads out of it is refused. */
    private static Path inside(final Path folder, final String name) throws RefusedException {
        final Path target = folder.resolve(name).normalize();
        if (!target.startsWith(folder) || target.equals(folder)) {
            throw new RefusedException(Fault.Kind.GAME_FILE, "a name that leads out of its folder: " + name);
        }
        return target;
    }

    /** The names of the classes in a jar, with slashes. */
    static Set<String> classes(final Path jar) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.stream()
                    .map(ZipEntry::getName)
                    .filter(name -> name.endsWith(CLASS))
                    .map(name -> name.substring(0, name.length() - CLASS.length()))
                    .collect(Collectors.toUnmodifiableSet());
        }
    }
}
