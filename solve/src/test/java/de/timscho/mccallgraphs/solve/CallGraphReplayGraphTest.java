package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.WindowsLibrary;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.config.LoggerConfigs;

/**
 * The replay of a solved export ({@link CallGraphRun#replay}) builds the solve's world afresh, without the pointer
 * analysis, and writes the graph directory the solve wrote, byte for byte.
 */
final class CallGraphReplayGraphTest {

    private static final String SOURCE = """
            package fixture;

            import java.util.function.Supplier;

            public class Main {
                interface Shape {
                    int area();

                    default String name() { return "shape" + area(); }
                }

                static final class Square implements Shape { public int area() { return 4; } }

                static final class Circle implements Shape { public int area() { return 3; } }

                static final class Registry { static final Shape DEFAULT = new Circle(); }

                public static void main(String[] args) {
                    Shape shape = args.length > 0 ? new Square() : Registry.DEFAULT;
                    String name = shape.name();
                    String twice = name + name + args.length;
                    Supplier<Shape> make = Square::new;
                    keep(make.get().area());
                    keep(twice);
                    Runnable task = () -> keep(args.length);
                    task.run();
                }

                static void keep(int value) { }

                static void keep(String value) { keep(value.length()); }
            }
            """;

    /** A class whose class file the jar leaves out, named so that its key sorts before its caller's. */
    private static final String PHANTOM_SOURCE = """
            package fixture;

            class Gone {
                static int value() { return 1; }
            }

            public class Main {
                public static void main(String[] args) {
                    keep(Gone.value());
                }

                static void keep(int value) { }
            }
            """;

    private static final String GONE_VALUE = "fixture/Gone#value()I";

    /**
     * Serializable lambdas, which the lambda model types by classes of its own ({@code pascal.taie.lambda.Lambda$...}):
     * the call of the default method {@code twice} dispatches on such a class, so the main reach holds it only when
     * the world has the class.
     */
    private static final String LAMBDA_CLASS_SOURCE = """
            package fixture;

            import java.io.Serializable;

            public class Main {
                interface Shape {
                    int area();

                    default int twice() { return area() * 2; }
                }

                public static void main(String[] args) {
                    Shape shape = (Shape & Serializable) () -> args.length;
                    keep(shape.twice());
                    Runnable task = (Runnable & Serializable) () -> keep(args.length);
                    task.run();
                }

                static void keep(int value) { }
            }
            """;

    private static final String SHAPE_TWICE = "fixture/Main$Shape#twice()I";

    /** The prefix of the names of the classes the lambda model makes. */
    private static final String LAMBDA_MODEL_PREFIX = "pascal.taie.lambda.Lambda$";

    private static final String MAIN = "fixture.Main";

    private static final String PLUGINS = "plugins:[" + CallGraphEntries.class.getName()
            + ",pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis," + CallGraphDump.class.getName() + "]";

    private static final String CONTEXT_INSENSITIVE =
            "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;" + PLUGINS;

    private static final String CONTEXT_SENSITIVE =
            "cs:1-obj;implicit-entries:false;only-app:true;handle-invokedynamic:false;" + PLUGINS;

    private static final List<String> KEY = List.of("client fixture", "format x", "solve-plugin s");

    @TempDir
    Path root;

    /** Closes the analysis's log file, so the temporary directory can be deleted. */
    @AfterEach
    void closeLog() {
        LoggerConfigs.reconfigure();
    }

    @Test
    @WindowsLibrary
    void aContextInsensitiveReplayWritesTheSolvesGraphByteForByte() throws IOException {
        this.assertReplayEqualsSolve(CONTEXT_INSENSITIVE);
    }

    @Test
    @WindowsLibrary
    void aContextSensitiveReplayWritesTheSolvesGraphByteForByte() throws IOException {
        this.assertReplayEqualsSolve(CONTEXT_SENSITIVE);
    }

    @Test
    @WindowsLibrary
    void refusesAnExportSolvedFromOtherInputsBeforeWritingAnything() throws IOException {
        final Path jar = this.fixtureJar(SOURCE, null);
        final Path solved = this.solve(jar, CONTEXT_INSENSITIVE);
        final Path replayed = this.root.resolve("replayed/graph");
        assertThatThrownBy(() -> CallGraphRun.replay(
                        replayed,
                        SolvedExports.of(solved),
                        this.root.resolve("replay-work"),
                        jar,
                        List.of(),
                        MAIN,
                        List.of(),
                        List.of(),
                        CONTEXT_INSENSITIVE,
                        List.of("client other", "format x", "solve-plugin s")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("solved from other inputs");
        assertThat(replayed).as("a refused export writes no graph").doesNotExist();
    }

    @Test
    void theReplayKeyTakesTheTextSideFromNow() {
        assertThat(CallGraphRun.replayKey(
                        List.of("client c", "dump-plugin d1", "format 4", "solve-plugin s1", "text-plugin t1"),
                        List.of("client c", "dump-plugin d2", "format 5", "solve-plugin s1", "text-plugin t2")))
                .containsExactly("client c", "dump-plugin d2", "format 5", "solve-plugin s1", "text-plugin t2");
    }

    @Test
    void refusesAnExportSolvedUnderOtherSolveSideSources() {
        assertThatThrownBy(() -> CallGraphRun.replayKey(
                        List.of("client c", "format 5", "solve-plugin s1", "text-plugin t1"),
                        List.of("client c", "format 5", "solve-plugin s2", "text-plugin t1")))
                .as("the text reads solve side classes, so a replay under other ones could write another text under "
                        + "the solve's key")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("solved from other inputs");
    }

    @Test
    void aReplayUnderOtherTextSideSourcesCarriesTheirDigestNotTheSolves() {
        assertThat(CallGraphRun.replayKey(
                        List.of("client c", "format 5", "solve-plugin s1", "text-plugin t1"),
                        List.of("client c", "format 5", "solve-plugin s1", "text-plugin t2")))
                .as("the text side's digest is the replaying tree's, so a check at the solve's tree calls it stale")
                .containsExactly("client c", "format 5", "solve-plugin s1", "text-plugin t2");
    }

    /**
     * A phantom class whose key sorts before the methods that call into it: the world built afresh already holds the
     * class when the replay resolves its method, which the replay makes by resolving a reference to it
     * ({@code CallGraphReplay#phantomMethod}), so the order of the keys does not matter.
     */
    @Test
    @WindowsLibrary
    void aReplayResolvesAPhantomClassThatSortsBeforeItsCallers() throws IOException {
        final Path jar = this.fixtureJar(PHANTOM_SOURCE, "fixture/Gone.class");
        final Path solved = this.solve(jar, CONTEXT_INSENSITIVE);
        assertThat(Files.readString(solved.resolve("names.txt"), StandardCharsets.UTF_8))
                .as("the graph names the phantom method, whose key sorts before the caller's")
                .contains(GONE_VALUE);
        this.assertReplayEqualsSolve(jar, solved, CONTEXT_INSENSITIVE);
    }

    /**
     * An object the lambda model typed by a class of its own: the solving world made that class, a world built afresh
     * has it only once the replay types the lambda calls as the model did, so the call on the object dispatches (to the
     * default method {@code twice}) as in the solve.
     */
    @Test
    @WindowsLibrary
    void aContextInsensitiveReplayDispatchesOnTheLambdaModelsOwnClassesAsTheSolveDid() throws IOException {
        this.assertLambdaClassReplayEqualsSolve(CONTEXT_INSENSITIVE);
    }

    @Test
    @WindowsLibrary
    void aContextSensitiveReplayDispatchesOnTheLambdaModelsOwnClassesAsTheSolveDid() throws IOException {
        this.assertLambdaClassReplayEqualsSolve(CONTEXT_SENSITIVE);
    }

    private void assertLambdaClassReplayEqualsSolve(final String options) throws IOException {
        final Path jar = this.fixtureJar(LAMBDA_CLASS_SOURCE, null);
        final Path solved = this.solve(jar, options);
        assertThat(SolvedGraphFile.verify(SolvedExports.of(solved)).objects().types())
                .as("the export holds an object of a lambda model class")
                .anyMatch(name -> name.startsWith(LAMBDA_MODEL_PREFIX));
        assertThat(String.join("", files(solved).values()))
                .as("the solve dispatched the default method on the lambda model's class")
                .contains(SHAPE_TWICE);
        this.assertReplayEqualsSolve(jar, solved, options);
    }

    private void assertReplayEqualsSolve(final String options) throws IOException {
        final Path jar = this.fixtureJar(SOURCE, null);
        final Path solved = this.solve(jar, options);
        assertThat(String.join("", files(solved).values()))
                .as("the fixture's graph names its dispatch and lambda targets")
                .contains("fixture/Main$Square#area()I", "fixture/Main#lambda$main$0([Ljava/lang/String;)V");
        this.assertReplayEqualsSolve(jar, solved, options);
    }

    private void assertReplayEqualsSolve(final Path jar, final Path solved, final String options) throws IOException {
        final World solveWorld = World.get();
        final Path replayed = this.root.resolve("replayed/graph");
        Files.createDirectories(replayed.getParent());
        CallGraphRun.replay(
                replayed,
                SolvedExports.of(solved),
                this.root.resolve("replay-work"),
                jar,
                List.of(),
                MAIN,
                List.of(),
                List.of(),
                options,
                KEY);
        assertThat(World.get()).as("the replay builds a world of its own").isNotSameAs(solveWorld);
        final NavigableMap<String, String> expected = files(solved);
        assertThat(expected.get(CallGraphWriter.KEY))
                .as("the solve's graph is current under its key")
                .contains("client fixture", "solve-plugin s");
        assertThat(files(replayed)).as("the replayed graph directory").isEqualTo(expected);
    }

    private Path solve(final Path jar, final String options) throws IOException {
        final Path solved = this.root.resolve("solved/graph");
        Files.createDirectories(solved.getParent());
        CallGraphRun.analyse(
                solved,
                this.root.resolve("solve-work"),
                jar,
                List.of(),
                MAIN,
                List.of(),
                List.of(),
                List.of(),
                options,
                KEY);
        return solved;
    }

    /** Every file of a directory by name, its bytes as ISO-8859-1 text, so equal maps mean equal bytes. */
    private static NavigableMap<String, String> files(final Path directory) throws IOException {
        final NavigableMap<String, String> files = new TreeMap<>();
        try (Stream<Path> list = Files.list(directory)) {
            for (final Path file : list.toList()) {
                files.put(
                        file.getFileName().toString(),
                        new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1));
            }
        }
        return files;
    }

    /** Compiles a source into a jar, leaving out one class file when one is named, so its class is phantom. */
    private Path fixtureJar(final String source, final @Nullable String omitted) throws IOException {
        final Path sources = this.root.resolve("src/fixture");
        Files.createDirectories(sources);
        final Path main = Files.writeString(sources.resolve("Main.java"), source, StandardCharsets.UTF_8);
        final Path classes = this.root.resolve("classes");
        Files.createDirectories(classes);
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", classes.toString(), main.toString()))
                .isZero();
        if (omitted != null) {
            Files.delete(classes.resolve(omitted));
        }
        return ObjectMethodsGraphTest.jar(classes, this.root.resolve("fixture.jar"));
    }
}
