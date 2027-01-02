package de.timscho.mccallgraphs.finish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import de.timscho.mccallgraphs.store.GraphName;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** The list of a release, made for the inputs of every version this repository has. */
class ReleaseFilesTest {

    private static final Path VERSIONS = Path.of("..", "solve", "versions");

    @TempDir
    private Path folder;

    private Path addresses;
    private Path ours;
    private Path published;
    private Path target;

    @BeforeEach
    void aPackedRun() throws IOException {
        this.target = Files.createDirectory(this.folder.resolve("target"));
        this.published = Files.createDirectories(this.folder.resolve("pack").resolve("published"));
        Files.writeString(this.published.resolve("contents.tsv"), "format\t1\n");
        Files.writeString(this.published.resolve("merged-arrays.txt.xz"), "numbers");
        this.ours = Files.writeString(this.folder.resolve("solve-0.1.0.jar"), "ours");
        final Path theirs = Files.writeString(this.folder.resolve("asm-9.8.jar"), "theirs");
        this.addresses = Files.writeString(
                this.folder.resolve("solver-addresses.tsv"),
                "asm-9.8.jar\thttps://example.org/asm-9.8.jar\nsolve-0.1.0.jar\t-\n");
        final List<String> words = List.of(
                "-Dtai.run=" + "0f".repeat(32),
                "-Dmccallgraphs.release=1.0",
                "-Dmccallgraphs.jdkImage=runtime",
                "-cp",
                this.ours + File.pathSeparator + theirs,
                "de.timscho.mccallgraphs.solve.CallGraphRun",
                "run",
                "graph",
                "work",
                "client.jar");
        final StringBuilder command = new StringBuilder();
        words.forEach(
                word -> command.append('"').append(word.replace("\\", "\\\\")).append("\"\n"));
        Files.createDirectory(this.folder.resolve("start"));
        Files.writeString(this.folder.resolve("start").resolve("command.txt"), command);
    }

    static List<String> versions() throws IOException {
        try (Stream<Path> all = Files.list(VERSIONS)) {
            return all.filter(one -> Files.exists(one.resolve("inputs.tsv")))
                    .map(one -> String.valueOf(one.getFileName()))
                    .sorted()
                    .toList();
        }
    }

    @ParameterizedTest
    @MethodSource("versions")
    void listsEveryFileOfAVersion(final String version) throws IOException {
        final List<String> inputs = Files.readAllLines(VERSIONS.resolve(version).resolve("inputs.tsv")).stream()
                .filter(row -> !row.startsWith("#") && !row.startsWith("server\t"))
                .toList();
        this.recipe(version, "client");

        this.write(version);

        final Path list = this.target.resolve("files.tsv");
        final List<String> rows = Files.readAllLines(list);
        assertThat(rows)
                .startsWith("form\t1", "graph\tclient-" + version + "-1")
                .contains("published\tmerged-arrays.txt.xz\t-\t7\t"
                        + Sums.of(this.published.resolve("merged-arrays.txt.xz")))
                .contains("solver\tsolve-0.1.0.jar\t-\t4\t" + Sums.of(this.ours));
        for (final String input : inputs) {
            final String[] columns = input.split("\t", -1);
            if (!columns[0].equals("version")) {
                assertThat(rows)
                        .as(input)
                        .anyMatch(row -> row.endsWith(columns[2] + "\t" + columns[3] + "\t" + columns[5]));
            }
        }
        assertThat(rows.stream().filter(row -> row.startsWith("solver\t")).map(row -> row.split("\t", -1)[1]))
                .as("the order of the class path")
                .containsExactly("solve-0.1.0.jar", "asm-9.8.jar");
        assertThat(this.target.resolve("merged-arrays.txt.xz")).hasContent("numbers");
        assertThat(this.target)
                .as("only what lies nowhere else goes into the release")
                .isDirectoryContaining(one -> one.endsWith("solve-0.1.0.jar"))
                .isDirectoryNotContaining(one -> one.endsWith("asm-9.8.jar"));
    }

    @Test
    void refusesANameThatIsNotThatOfTheRun() throws IOException {
        this.recipe("0.1", "client");
        this.refused("1.0", "the recipe names game");
    }

    @Test
    void refusesTheGraphOfAServer() throws IOException {
        this.recipe("0.1", "server");
        assertThatExceptionOfType(IOException.class)
                .isThrownBy(() ->
                        ReleaseFiles.write(this.folder, new GraphName("server", "0.1", 1), this.addresses, this.target))
                .withMessageContaining("only the graph of a client");
    }

    @Test
    void refusesAJarThatIsNotTheOneOfTheRecipe() throws IOException {
        this.recipe("0.1", "client");
        Files.writeString(this.ours, "0urs");
        this.refused("0.1", "not the one of the recipe: solve-0.1.0.jar");
    }

    @Test
    void refusesAJarWithoutAnAddress() throws IOException {
        this.recipe("0.1", "client");
        Files.writeString(this.addresses, "solve-0.1.0.jar\t-\n");
        this.refused("0.1", "no address is known for a jar of the solver: asm-9.8.jar");
    }

    private void refused(final String version, final String why) {
        assertThatExceptionOfType(IOException.class)
                .isThrownBy(() -> this.write(version))
                .withMessageContaining(why);
        assertThat(this.target.resolve("files.tsv")).doesNotExist();
    }

    private void write(final String version) throws IOException {
        ReleaseFiles.write(this.folder, new GraphName("client", version, 1), this.addresses, this.target);
    }

    /** The rows a run of this version writes that matter here. */
    private void recipe(final String version, final String side) throws IOException {
        final List<String> rows = new ArrayList<>(
                List.of("RECIPE\tgame\t" + version + "\t-\t-\t-\t-", "RECIPE\tside\t" + side + "\t-\t-\t-\t-"));
        for (final String input : Files.readAllLines(VERSIONS.resolve(version).resolve("inputs.tsv"))) {
            final String[] columns = input.split("\t", -1);
            if (!input.startsWith("#") && !columns[0].equals("server")) {
                rows.add(String.join(
                        "\t",
                        "INPUT",
                        columns[0].toUpperCase(Locale.ROOT) + " " + columns[1],
                        "-",
                        columns[3],
                        columns[4],
                        columns[5],
                        columns[2]));
            }
        }
        for (final Path jar : List.of(this.ours, this.folder.resolve("asm-9.8.jar"))) {
            rows.add("SOLVER\t" + jar.getFileName() + "\t-\t" + Files.size(jar) + "\t-\t" + Sums.of(jar) + "\t-");
        }
        Files.writeString(this.folder.resolve("recipe.tsv"), String.join("\n", rows) + "\n");
    }
}
