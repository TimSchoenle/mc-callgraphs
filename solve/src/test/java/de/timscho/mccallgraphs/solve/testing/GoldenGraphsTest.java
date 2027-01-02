package de.timscho.mccallgraphs.solve.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.lang.model.SourceVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The golden compare, run directly on graphs written to a temporary directory. */
final class GoldenGraphsTest {

    private static final String FIXTURE = "SomeTest/someMethod";

    @Test
    void aClassPathWithoutTheGoldenRootFails(@TempDir final Path root) throws IOException {
        try (URLClassLoader loader = loader(root)) {
            assertThatThrownBy(() -> GoldenGraphs.recorded(loader, FIXTURE))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("no golden root resource " + GoldenGraphs.GOLDEN)
                    .hasMessageContaining(FIXTURE);
        }
    }

    @Test
    void aFixtureIsFoundUnderTheGoldenRootAndOneWithoutARecordingIsNotCompared(@TempDir final Path root)
            throws IOException {
        final Path fixture =
                Files.createDirectories(root.resolve(GoldenGraphs.GOLDEN).resolve(FIXTURE));
        try (URLClassLoader loader = loader(root)) {
            assertThat(GoldenGraphs.recorded(loader, FIXTURE)).isEqualTo(fixture);
            assertThat(GoldenGraphs.recorded(loader, "SomeTest/otherMethod")).isNull();
        }
    }

    @Test
    void graphsEqualToTheirRecordingPass(@TempDir final Path root) throws IOException {
        final Path produced = root.resolve("produced");
        final Path golden = root.resolve("golden");
        produced(produced, "graph/a", "edges.txt", "e1");
        recorded(golden, "graph/a", "edges.txt", "e1");

        assertThatCode(() -> GoldenGraphs.compare(FIXTURE, List.of(produced), golden))
                .doesNotThrowAnyException();
    }

    @Test
    void aProducedGraphWithoutARecordingFails(@TempDir final Path root) throws IOException {
        final Path produced = root.resolve("produced");
        final Path golden = root.resolve("golden");
        produced(produced, "graph/a", "edges.txt", "e1");
        produced(produced, "graph/b", "edges.txt", "e1");
        recorded(golden, "graph/a", "edges.txt", "e1");

        assertDifference(produced, golden, "graph graph/b produced but not recorded");
    }

    @Test
    void aRecordedGraphNotProducedFails(@TempDir final Path root) throws IOException {
        final Path produced = root.resolve("produced");
        final Path golden = root.resolve("golden");
        produced(produced, "graph/a", "edges.txt", "e1");
        recorded(golden, "graph/a", "edges.txt", "e1");
        recorded(golden, "graph/b", "edges.txt", "e1");

        assertDifference(produced, golden, "graph graph/b recorded but not produced");
    }

    @Test
    void aProducedFileWithoutARecordingFails(@TempDir final Path root) throws IOException {
        final Path produced = root.resolve("produced");
        final Path golden = root.resolve("golden");
        produced(produced, "graph/a", "edges.txt", "e1");
        Files.writeString(produced.resolve("graph/a/extra.txt"), "x", StandardCharsets.UTF_8);
        recorded(golden, "graph/a", "edges.txt", "e1");

        assertDifference(produced, golden, "graph/a/extra.txt produced but not recorded");
    }

    @Test
    void aRecordedFileNotProducedFails(@TempDir final Path root) throws IOException {
        final Path produced = root.resolve("produced");
        final Path golden = root.resolve("golden");
        produced(produced, "graph/a", "edges.txt", "e1");
        recorded(golden, "graph/a", "edges.txt", "e1");
        Files.writeString(golden.resolve("graph/a/extra.txt"), "x", StandardCharsets.UTF_8);

        assertDifference(produced, golden, "graph/a/extra.txt recorded but not produced");
    }

    @Test
    void aFileDifferingInOneByteFails(@TempDir final Path root) throws IOException {
        final Path produced = root.resolve("produced");
        final Path golden = root.resolve("golden");
        produced(produced, "graph/a", "edges.txt", "e1");
        recorded(golden, "graph/a", "edges.txt", "e2");

        assertDifference(produced, golden, "graph/a/edges.txt differs from its recording");
    }

    @Test
    void aFixtureWithoutARecordingFailsForEveryGraphItProduced(@TempDir final Path root) throws IOException {
        final Path produced = root.resolve("produced");
        produced(produced, "graph/a", "edges.txt", "e1");

        assertThatThrownBy(() -> GoldenGraphs.compare(FIXTURE, List.of(produced), null))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE)
                .hasMessageContaining("missing recording under " + GoldenGraphs.GOLDEN)
                .hasMessageContaining("graph graph/a produced but not recorded");
    }

    @Test
    void aFixtureWithoutARecordingThatProducedNoGraphPasses(@TempDir final Path root) throws IOException {
        final Path produced = Files.createDirectories(root.resolve("produced"));

        assertThatCode(() -> GoldenGraphs.compare(FIXTURE, List.of(produced), null))
                .doesNotThrowAnyException();
    }

    @Test
    void aFixtureWithoutTemporaryDirectoriesFailsForItsStaleRecording(@TempDir final Path root) throws IOException {
        recorded(root.resolve(GoldenGraphs.GOLDEN).resolve(FIXTURE), "graph/a", "edges.txt", "e1");

        try (URLClassLoader loader = loader(root)) {
            assertThatThrownBy(() -> GoldenGraphs.check(FIXTURE, List.of(), null, loader))
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining(FIXTURE)
                    .hasMessageContaining("graph graph/a recorded but not produced");
        }
    }

    @Test
    void aFixtureWithoutTemporaryDirectoriesOrRecordingPasses(@TempDir final Path root) throws IOException {
        Files.createDirectories(root.resolve(GoldenGraphs.GOLDEN));

        try (URLClassLoader loader = loader(root)) {
            assertThatCode(() -> GoldenGraphs.check(FIXTURE, List.of(), null, loader))
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void theStaticFixtureOfAClassIsNoTestMethodsFixture() {
        assertThat(SourceVersion.isName(GoldenGraphs.STATIC)).isFalse();
        assertThat(GoldenGraphs.fixture("SomeTest", GoldenGraphs.STATIC)).isEqualTo("SomeTest/" + GoldenGraphs.STATIC);
    }

    @Test
    void theStaticGraphsOfAClassAndAnInstanceFixtureNamedLikeOneOfThemAreComparedApart(@TempDir final Path root)
            throws IOException {
        final Path classStatics = root.resolve("statics");
        final Path methodGraphs = root.resolve("instance");
        produced(classStatics, "graph", "edges.txt", "static");
        produced(methodGraphs, "graph", "edges.txt", "instance");
        final Path golden = root.resolve(GoldenGraphs.GOLDEN);
        final String staticFixture = GoldenGraphs.fixture("SomeTest", GoldenGraphs.STATIC);
        final String methodFixture = GoldenGraphs.fixture("SomeTest", "graph");
        recorded(golden.resolve(staticFixture), "graph", "edges.txt", "static");
        recorded(golden.resolve(methodFixture), "graph", "edges.txt", "instance");

        try (URLClassLoader loader = loader(root)) {
            assertThatCode(() -> GoldenGraphs.compare(
                            staticFixture, List.of(classStatics), GoldenGraphs.recorded(loader, staticFixture)))
                    .doesNotThrowAnyException();
            assertThatCode(() -> GoldenGraphs.compare(
                            methodFixture, List.of(methodGraphs), GoldenGraphs.recorded(loader, methodFixture)))
                    .doesNotThrowAnyException();
        }
    }

    private static void assertDifference(final Path produced, final Path golden, final String difference) {
        assertThatThrownBy(() -> GoldenGraphs.compare(FIXTURE, List.of(produced), golden))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(FIXTURE)
                .hasMessageContaining(difference);
    }

    /** A graph as a test writes it: its key, its summary and one further file. */
    private static void produced(final Path root, final String graph, final String file, final String content)
            throws IOException {
        final Path directory = recorded(root, graph, file, content);
        Files.writeString(directory.resolve("key.txt"), "a temporary path", StandardCharsets.UTF_8);
    }

    /** A graph as it is recorded: its summary and one further file, without the key. */
    private static Path recorded(final Path root, final String graph, final String file, final String content)
            throws IOException {
        final Path directory = Files.createDirectories(root.resolve(graph));
        Files.writeString(directory.resolve("summary.txt"), "summary", StandardCharsets.UTF_8);
        Files.writeString(directory.resolve(file), content, StandardCharsets.UTF_8);
        return directory;
    }

    private static URLClassLoader loader(final Path root) throws IOException {
        return new URLClassLoader(new URL[] {root.toUri().toURL()}, null);
    }
}
