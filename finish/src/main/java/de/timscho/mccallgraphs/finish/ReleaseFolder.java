package de.timscho.mccallgraphs.finish;

import de.timscho.mccallgraphs.checks.LeakCheck;
import de.timscho.mccallgraphs.packer.FileFact;
import de.timscho.mccallgraphs.store.GraphName;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Makes the folder with the files of a release, and nothing else. Each file has a reason why everybody may have it:
 *
 * <ul>
 *   <li>the published files: the report of the leak check is green for exactly these bytes;
 *   <li>the recipe and the files it names: every word of them stands in this repository already;
 *   <li>our own jars: they are built from this repository, and are those of the
 *       recipe, and hold no code of others;
 *   <li>the licences: they are files of this repository.
 * </ul>
 */
final class ReleaseFolder {
    /** The licences of the code, the data and the solver's jars. */
    private static final List<String> LICENCES =
            List.of("COPYING", "COPYING.LESSER", "LICENSE-DATA", "THIRD-PARTY-NOTICES.md");

    private static final String RECIPE = "recipe.tsv";
    private static final String RECIPE_FILES = "recipe-files.zip";
    private static final String SUMS = "SHA256SUMS";

    private final Path folder;
    private final Path repository;
    private final Path target;

    /**
     * Names the places.
     *
     * @param folder the folder of a packed run
     * @param repository the folder of this repository
     * @param target a new, empty folder
     */
    ReleaseFolder(final Path folder, final Path repository, final Path target) {
        this.folder = folder;
        this.repository = repository;
        this.target = target;
    }

    /**
     * Fills the folder.
     *
     * @param graph the name of the release
     * @param solverAddresses for each jar of the solver its address, or that it has none
     * @return the files, the list of checksums last
     */
    List<FileFact> fill(final GraphName graph, final Path solverAddresses) throws IOException {
        final Path pack = this.folder.resolve(FinishCommand.PACK);
        if (!LeakCheck.covers(pack.resolve(FinishCommand.LEAK_CHECK), pack.resolve(FinishCommand.PUBLISHED))) {
            throw new IOException("the leak check was not green for exactly these files");
        }
        ReleaseFiles.write(this.folder, graph, solverAddresses, this.target);
        this.requireOwnJars();

        final PublicWords words = PublicWords.of(this.repository);
        final byte[] recipe = Files.readAllBytes(this.folder.resolve(RECIPE));
        words.require(RECIPE, recipe);
        Files.write(this.target.resolve(RECIPE), recipe);
        final byte[] files = Files.readAllBytes(this.folder.resolve(RECIPE_FILES));
        words.requireInside(RECIPE_FILES, files);
        Files.write(this.target.resolve(RECIPE_FILES), files);
        for (final String licence : LICENCES) {
            Files.copy(this.repository.resolve(licence), this.target.resolve(licence));
        }
        return this.withSums();
    }

    private void requireOwnJars() throws IOException {
        try (DirectoryStream<Path> jars = Files.newDirectoryStream(this.target, "*.jar")) {
            for (final Path jar : jars) {
                OwnJar.require(jar);
            }
        }
    }

    private List<FileFact> withSums() throws IOException {
        final List<Path> files;
        try (Stream<Path> all = Files.list(this.target)) {
            files = all.sorted().toList();
        }
        final List<FileFact> facts = new ArrayList<>();
        final StringBuilder rows = new StringBuilder();
        for (final Path file : files) {
            final FileFact fact = Sums.fact(file, String.valueOf(file.getFileName()));
            facts.add(fact);
            rows.append(fact.sha256()).append("  ").append(fact.file()).append('\n');
        }
        facts.add(Sums.fact(Files.writeString(this.target.resolve(SUMS), rows), SUMS));
        return facts;
    }
}
