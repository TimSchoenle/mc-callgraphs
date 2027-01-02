package de.timscho.mccallgraphs.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.stream.Collectors;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A real build without a network, with a store that holds one graph already. */
class CallGraphsPluginTest {

    private static final String SUM = "0f".repeat(32);
    private static final String BUILD = """
            import de.timscho.mccallgraphs.plugin.CallGraph

            plugins {
                id("de.timscho.mccallgraphs")
            }

            callGraphs {
                store = layout.projectDirectory.dir("store")
            }

            val client = callGraphs.client("26.3", "client-26.3-1")

            abstract class Reads : DefaultTask() {
                @get:Nested
                abstract val graph: Property<CallGraph>

                @get:OutputFile
                abstract val rows: RegularFileProperty

                @TaskAction
                fun read() = rows.get().asFile.writeText(graph.get().folder().resolve("calls.txt").readText())
            }

            tasks.register<Reads>("reads") {
                graph = client
                rows = layout.buildDirectory.file("rows.txt")
            }

            tasks.register("other")
            """;

    @TempDir
    private Path folder;

    private Path graph;
    private Path lock;

    @BeforeEach
    void aBuildWithAStore() throws IOException {
        // the class path that TestKit can hand over is not seen by the types of a script
        final String classPath = GradleRunner.create().withPluginClasspath().getPluginClasspath().stream()
                .map(file -> "\"" + file.toString().replace('\\', '/') + "\"")
                .collect(Collectors.joining(", "));
        Files.writeString(
                this.folder.resolve("settings.gradle.kts"),
                "buildscript { dependencies { classpath(files(" + classPath + ")) } }\nrootProject.name = \"reads\"\n");
        Files.writeString(this.folder.resolve("build.gradle.kts"), BUILD);
        final Path store = Files.createDirectory(this.folder.resolve("store"));

        final String contents = "format\t1\n";
        final String list = "form\t1\ngraph\tclient-26.3-1\n"
                + "published\tcontents.tsv\t-\t" + contents.length() + "\t" + sha256(contents) + "\n"
                + "program\tclient.jar\t-\t9\t" + SUM + "\n"
                + "runtime\trelease\t-\t9\t" + SUM + "\n"
                + "runtime\tlib/modules\t-\t9\t" + SUM + "\n"
                + "solver\tsolve.jar\t-\t9\t" + SUM + "\n";
        final Path release = store.resolve("releases").resolve(sha256(list));
        Files.createDirectories(release.resolve("published"));
        Files.writeString(release.resolve("files.tsv"), list);
        Files.writeString(release.resolve("published").resolve("contents.tsv"), contents);
        this.graph = Files.createDirectories(store.resolve("graphs").resolve("2-" + sha256(contents)));
        Files.writeString(this.graph.resolve("calls.txt"), "a call\n");
        Files.writeString(
                this.graph.resolve("facts.txt"),
                "# raw 3 facts 00\ncalls.txt\t7\t" + sha256("a call\n") + "\n# end 1\n");
        this.lock = Files.writeString(
                this.folder.resolve("call-graphs.lock.tsv"),
                "client-26.3-1\t" + list.length() + "\t" + sha256(list) + "\n");
    }

    @Test
    void aTaskReadsTheGraphAndIsUpToDateAfterThat() throws IOException {
        assertThat(outcome(this.gradle("reads").build(), "reads")).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(this.folder.resolve("build").resolve("rows.txt")).hasContent("a call");

        final BuildResult again = this.gradle("reads").build();
        assertThat(outcome(again, "reads")).isEqualTo(TaskOutcome.UP_TO_DATE);
        assertThat(again.getOutput()).contains("Reusing configuration cache");

        assertThat(this.gradle("fetchCallGraphs").build().getOutput())
                .contains("client-26.3-1: ")
                .contains(String.valueOf(this.graph.getFileName()));
    }

    @Test
    void aGraphThatIsNotHereStopsOnlyTheTaskThatOpensIt() throws IOException {
        Files.delete(this.graph.resolve("calls.txt"));

        assertThat(outcome(this.gradle("other").build(), "other")).isEqualTo(TaskOutcome.UP_TO_DATE);
        assertThat(this.gradle("reads").buildAndFail().getOutput())
                .contains("the graph client-26.3-1 cannot be had")
                .contains("the build is offline");
    }

    @Test
    void anotherChecksumTakesNotTheGraphThatIsHere() throws IOException {
        Files.writeString(this.lock, "client-26.3-1\t500\t" + SUM + "\n");

        assertThat(this.gradle("reads").buildAndFail().getOutput()).contains("cannot be had");
    }

    @Test
    void aGraphWithoutARowInTheLockFileIsRefused() throws IOException {
        Files.writeString(this.lock, "# nothing\n");
        assertThat(this.gradle("reads").buildAndFail().getOutput()).contains("no row for client-26.3-1");

        Files.delete(this.lock);
        assertThat(this.gradle("reads").buildAndFail().getOutput()).contains("there is no lock file");
    }

    @Test
    void theReleaseHasToBeOneOfTheVersion() throws IOException {
        Files.writeString(this.folder.resolve("build.gradle.kts"), BUILD.replace("client(\"26.3\"", "client(\"26.2\""));
        assertThat(this.gradle("reads").buildAndFail().getOutput())
                .contains("client-26.3-1 is no graph of the client 26.2");
    }

    private GradleRunner gradle(final String task) {
        return GradleRunner.create()
                .withProjectDir(this.folder.toFile())
                .withArguments(task, "--offline", "--configuration-cache", "--stacktrace");
    }

    private static TaskOutcome outcome(final BuildResult result, final String task) {
        final var ran = result.task(":" + task);
        assertThat(ran).isNotNull();
        return ran.getOutcome();
    }

    private static String sha256(final String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (final NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
