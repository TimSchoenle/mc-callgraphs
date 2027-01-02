package de.timscho.mccallgraphs.solve.start;

import de.timscho.mccallgraphs.fetch.Fetcher;
import de.timscho.mccallgraphs.fetch.WantedFile;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Makes {@code inputs.tsv} of a version from Mojang's lists. Each file is fetched and checked by the SHA-1 those lists
 * give; its SHA-256 is then noted, and from there on that one counts.
 *
 * <p>A version that has the file already keeps it. Its rows are compared: the same files are good, in any order and
 * under any name, and anything else is a fault.
 */
final class VersionInputs {

    private static final URI VERSIONS = URI.create("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
    private static final URI RUNTIMES = URI.create("https://piston-meta.mojang.com/v1/products/java-runtime/"
            + "2ec0cc96c44e5a76b9c8b7c39df7210883d12871/all.json");
    private static final int LIMIT = 1 << 24;
    private static final String FILE = "inputs.tsv";
    private static final String HEAD = "# role\tname\taddress\tsize\tSHA-1\tSHA-256";

    private final Fetcher fetcher;
    private final Path cache;

    /**
     * A maker of inputs.
     *
     * @param fetcher gets the files
     * @param cache where the files go; those that are there and right are not fetched again
     */
    VersionInputs(final Fetcher fetcher, final Path cache) {
        this.fetcher = fetcher;
        this.cache = cache;
    }

    /**
     * Makes the file, or compares the one that is there.
     *
     * @param folder the folder of the version in the repository
     * @param version the version
     * @return what was done, without a name of the game
     * @throws RefusedException if a list is not as known, or the file that is there names other files
     */
    String make(final Path folder, final String version) throws IOException, InterruptedException, RefusedException {
        final List<List<String>> rows = new ArrayList<>();
        for (final VersionFile.Listed listed : this.listed(version)) {
            final WantedFile wanted = listed.wanted();
            final String sha1 = wanted.checksums().getFirst().value();
            final Path file = this.cache.resolve(sha1);
            this.fetcher.fetch(wanted, file);
            rows.add(List.of(
                    listed.role().word(),
                    listed.name(),
                    wanted.address().toString(),
                    Long.toString(wanted.size()),
                    sha1,
                    Digests.of(file)));
        }
        final Path target = folder.resolve(FILE);
        if (Files.exists(target)) {
            final List<List<String>> held = Table.read(target, InputFile.COLUMNS);
            requireSame(held, rows);
            return "the version has its " + held.size() + " files already, and they are those of Mojang's lists";
        }
        Files.createDirectories(folder);
        final List<String> lines = new ArrayList<>(List.of(HEAD));
        rows.forEach(row -> lines.add(String.join("\t", row)));
        Table.write(target, lines);
        return rows.size() + " files written down with their SHA-256";
    }

    /** All files of a version in the order of the inputs. */
    private List<VersionFile.Listed> listed(final String version)
            throws IOException, InterruptedException, RefusedException {
        final VersionFile.Pointer pointer =
                VersionFile.pointer(Json.read(this.fetcher.list(VERSIONS, LIMIT), "the list of versions"), version);
        final byte[] content = this.fetcher.list(pointer.address(), LIMIT);
        final WantedFile own = new WantedFile(pointer.address(), content.length, List.of(pointer.checksum()));
        final Path place = this.cache.resolve(pointer.checksum().value());
        this.fetcher.fetch(own, place);
        final Json file = Json.read(Files.readAllBytes(place), "the version's file");
        final List<VersionFile.Listed> files = new ArrayList<>();
        files.add(new VersionFile.Listed(InputFile.Role.VERSION, version, own));
        files.addAll(VersionFile.files(file, version));
        final WantedFile runtime =
                VersionFile.runtime(Json.read(this.fetcher.list(RUNTIMES, LIMIT), "the list of runtimes"), file);
        final Path runtimeFiles = this.cache.resolve(nameOf(runtime));
        this.fetcher.fetch(runtime, runtimeFiles);
        files.addAll(VersionFile.ofRuntime(Json.read(Files.readAllBytes(runtimeFiles), "the runtime's list")));
        return List.copyOf(files);
    }

    private static String nameOf(final WantedFile wanted) {
        return wanted.checksums().getFirst().value();
    }

    /** Requires the same files with the same use; a name and the order are this repository's own. */
    static void requireSame(final List<List<String>> held, final List<List<String>> made) throws RefusedException {
        final Set<String> missing = files(made);
        missing.removeAll(files(held));
        final Set<String> further = files(held);
        further.removeAll(files(made));
        final List<String> faults = new ArrayList<>();
        missing.forEach(one -> faults.add(FILE + " does not name " + one));
        further.forEach(one -> faults.add(FILE + " names a file that Mojang's lists do not name: " + one));
        if (held.size() != made.size()) {
            faults.add(FILE + " has " + held.size() + " rows, the lists give " + made.size());
        }
        if (!faults.isEmpty()) {
            throw new RefusedException(Fault.Kind.GAME_FILE, faults);
        }
    }

    private static Set<String> files(final List<List<String>> rows) {
        return rows.stream()
                .map(row -> row.getFirst() + " " + String.join(" ", row.subList(2, row.size())))
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
