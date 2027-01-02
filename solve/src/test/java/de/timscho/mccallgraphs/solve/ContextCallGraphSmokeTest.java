package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.config.LoggerConfigs;

/**
 * Tai-e under one-object contexts on a fixture whose one dispatch site has a different target per receiver object:
 * {@code Holder#measure} calls {@code area()} on its field, which holds a {@code Square} in the holder that {@code
 * squares()} allocates and a {@code Circle} in the one of {@code circles()}. Without contexts both holders flow into
 * {@code measure}'s receiver, so the site calls both. The graph is written twice and read back through the view.
 */
@SlowTest
class ContextCallGraphSmokeTest {

    private static final String SOURCE = """
            package fixture;

            public final class Main {
                interface Shape { int area(); }

                static final class Square implements Shape {
                    @Override public int area() { return 2; }
                }

                static final class Circle implements Shape {
                    @Override public int area() { return 3; }
                }

                static final class Holder {
                    private final Shape shape;

                    Holder(Shape shape) { this.shape = shape; }

                    int measure() { return this.shape.area(); }
                }

                public static void main(String[] args) {
                    squares();
                    circles();
                }

                static int squares() { return new Holder(new Square()).measure(); }

                static int circles() { return new Holder(new Circle()).measure(); }
            }
            """;

    /**
     * Two static callers hand a different method reference to one static helper; each caller is reached from the
     * object-less context of the entry, so plain object sensitivity analyses the helper once for both.
     */
    private static final String STATIC_SOURCE = """
            package fixture;

            import java.util.function.Consumer;

            public final class Main {
                static final class Box { int value; }

                static Box make(Box box, Consumer<Box> setup) {
                    setup.accept(box);
                    return box;
                }

                static void first(Box box) { box.value = 1; }

                static void second(Box box) { box.value = 2; }

                public static void main(String[] args) {
                    left();
                    right();
                }

                static Box left() { return make(new Box(), Main::first); }

                static Box right() { return make(new Box(), Main::second); }
            }
            """;

    /** A library helper that returns what its caller hands in; analysed only when the run covers libraries. */
    private static final String LIBRARY_SOURCE = """
            package lib;

            public final class Lib {
                public static Object identity(Object value) { return value; }
            }
            """;

    /**
     * Two static callers each pass one step through an application helper and another through the library helper and
     * run what comes back; a helper analysed once for both callers hands each the other's step too.
     */
    private static final String APPLICATION_SOURCE = """
            package fixture;

            import lib.Lib;

            public final class Main {
                interface Step { void run(); }

                static final class FirstStep implements Step { @Override public void run() { first(); } }

                static final class SecondStep implements Step { @Override public void run() { second(); } }

                static final class ThirdStep implements Step { @Override public void run() { third(); } }

                static final class FourthStep implements Step { @Override public void run() { fourth(); } }

                static Object same(Object value) { return value; }

                static void first() { }

                static void second() { }

                static void third() { }

                static void fourth() { }

                public static void main(String[] args) {
                    left();
                    right();
                }

                static void left() {
                    ((Step) same(new FirstStep())).run();
                    ((Step) Lib.identity(new ThirdStep())).run();
                }

                static void right() {
                    ((Step) same(new SecondStep())).run();
                    ((Step) Lib.identity(new FourthStep())).run();
                }
            }
            """;

    private static final String FULL_PLUGINS = "implicit-entries:false;only-app:false;handle-invokedynamic:false;"
            + "plugins:[" + CallGraphEntries.class.getName() + "," + CallGraphDump.class.getName() + "]";
    private static final String APP_LEFT = "fixture/Main#left()V";
    private static final String APP_FIRST = "fixture/Main#first()V";
    private static final String APP_SECOND = "fixture/Main#second()V";
    private static final String APP_THIRD = "fixture/Main#third()V";
    private static final String APP_FOURTH = "fixture/Main#fourth()V";

    private static final String PLUGINS = "implicit-entries:false;only-app:true;handle-invokedynamic:false;"
            + "plugins:[" + CallGraphEntries.class.getName() + "," + CallGraphDump.class.getName() + "]";
    private static final String LAMBDA_PLUGINS = "implicit-entries:false;only-app:true;handle-invokedynamic:false;"
            + "plugins:[" + CallGraphEntries.class.getName()
            + ",pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis," + CallGraphDump.class.getName() + "]";
    private static final String MAIN = "fixture/Main#main([Ljava/lang/String;)V";
    private static final String LEFT = "fixture/Main#left()Lfixture/Main$Box;";
    private static final String RIGHT = "fixture/Main#right()Lfixture/Main$Box;";
    private static final String FIRST = "fixture/Main#first(Lfixture/Main$Box;)V";
    private static final String SECOND = "fixture/Main#second(Lfixture/Main$Box;)V";
    private static final List<String> KEY = List.of("client fixture", "format x");
    private static final String SQUARES = "fixture/Main#squares()I";
    private static final String CIRCLES = "fixture/Main#circles()I";
    private static final String MEASURE = "fixture/Main$Holder#measure()I";
    private static final String SQUARE_AREA = "fixture/Main$Square#area()I";
    private static final String CIRCLE_AREA = "fixture/Main$Circle#area()I";

    /** The listed registering class of {@link UpcallPlugin}, declared with a Java body so a full run resolves it. */
    private static final String JNI_SOURCE = """
            package org.lwjgl.system.jni;

            public final class JNINativeInterface {
                public static long NewGlobalRef(Object object) { return 0L; }
            }
            """;

    private static final String CALLBACK_SOURCE = """
            package org.lwjgl.system;

            public interface CallbackI { void callback(long result, long arguments); }
            """;
    /** A library method that registers what its caller hands in; every call in it has a callee. */
    private static final String REGISTERING_LIBRARY_SOURCE = """
            package lib;

            import org.lwjgl.system.jni.JNINativeInterface;

            public final class Lib {
                public static void register(Object callback) { JNINativeInterface.NewGlobalRef(callback); }
            }
            """;

    private static final String REGISTERING_CLIENT_SOURCE = """
            package fixture;

            import lib.Lib;
            import org.lwjgl.system.CallbackI;

            public final class Main {
                static final class Sink implements CallbackI {
                    @Override public void callback(long result, long arguments) { }
                }

                public static void main(String[] args) { Lib.register(new Sink()); }
            }
            """;
    private static final String UPCALL_PLUGINS = "cs:ci;implicit-entries:false;only-app:false;"
            + "handle-invokedynamic:false;plugins:[" + CallGraphEntries.class.getName() + ","
            + UpcallPlugin.class.getName() + "," + CallGraphDump.class.getName() + "]";
    private static final String LIB_REGISTER = "lib/Lib#register(Ljava/lang/Object;)V";
    private static final String SINK_CALLBACK = "fixture/Main$Sink#callback(JJ)V";

    @TempDir
    Path root;

    @Test
    void keepsTheTargetOfEachReceiverContextApartAndWritesTwiceAlike() throws IOException {
        final Path jar = this.fixtureJar();

        final Path first = this.analyse(jar, "first", "cs:1-obj;");
        final Path second = this.analyse(jar, "second", "cs:1-obj;");
        final Path insensitive = this.analyse(jar, "insensitive", "cs:ci;");

        final SolvedCalls view = SolvedCalls.read(first, KEY);
        assertThat(view.contexts()).hasSizeGreaterThan(1);
        assertThat(view.callees(MEASURE))
                .as("the site under either receiver context")
                .contains(SQUARE_AREA, CIRCLE_AREA);
        assertThat(view.reach(SQUARES))
                .as("the square holder's walk")
                .contains(MEASURE, SQUARE_AREA)
                .doesNotContain(CIRCLE_AREA);
        assertThat(view.reach(CIRCLES)).contains(MEASURE, CIRCLE_AREA).doesNotContain(SQUARE_AREA);

        final SolvedCalls flat = SolvedCalls.read(insensitive, KEY);
        assertThat(flat.contexts()).hasSize(1);
        assertThat(flat.reach(SQUARES))
                .as("without contexts the square holder's walk reaches the circle")
                .contains(SQUARE_AREA, CIRCLE_AREA);

        try (Stream<Path> files = Files.list(first)) {
            for (final Path file : (Iterable<Path>) files::iterator) {
                assertThat(Files.readAllBytes(second.resolve(file.getFileName())))
                        .as(file.getFileName().toString())
                        .isEqualTo(Files.readAllBytes(file));
            }
        }
        assertThat(SolvedCalls.read(first, KEY).contexts())
                .as("each context written by what it is, never by identity")
                .allMatch(context -> !context.matches(".*@[0-9a-f]{4,}.*"))
                .anyMatch(context -> context.contains("new fixture.Main$Holder at " + SQUARES));

        final SolvedGraph solved = SolvedExports.assertAlike(first, second, KEY);
        assertThat(solved.header().contextSensitive()).isTrue();
        assertThat(solved.graph().contexts())
                .as("context 0 is the empty one, the others by their texts")
                .hasSizeGreaterThan(1)
                .anyMatch(context -> context.contains("new fixture.Main$Holder at " + SQUARES));
        assertThat(SolvedExports.callees(solved, MEASURE)).contains(SQUARE_AREA, CIRCLE_AREA);
        final SolvedGraph flatSolved = SolvedExports.assertReadsBack(insensitive, KEY);
        assertThat(flatSolved.header().contextSensitive()).isFalse();
        assertThat(flatSolved.graph().contexts()).hasSize(1);

        final Path hybrid = this.analyse(jar, "hybrid", "cs:1-hybrid;");
        assertThat(SolvedCalls.read(hybrid, KEY).contexts())
                .as("hybrid contexts analyse an instance call under its receiver object")
                .anyMatch(context -> context.startsWith("[new fixture.Main$Holder at " + SQUARES + "["));
    }

    @Test
    void keepsTheValuesEachStaticCallerPassesToAStaticHelperApartUnderHybridContexts() throws IOException {
        final Path jar = this.fixtureJar(STATIC_SOURCE, "static");

        final SolvedCalls plain =
                SolvedCalls.read(this.analyseWith(jar, "static-obj", "cs:1-obj;" + LAMBDA_PLUGINS), KEY);
        assertThat(plain.reach(LEFT))
                .as("under plain object contexts both callers share the helper's empty context")
                .contains(FIRST, SECOND);

        final Path hybridGraph = this.analyseWith(jar, "static-hybrid", "cs:1-hybrid;" + LAMBDA_PLUGINS);
        final SolvedCalls hybrid = SolvedCalls.read(hybridGraph, KEY);
        assertThat(hybrid.reach(LEFT))
                .as("the left caller's walk reaches only its own reference")
                .contains(FIRST)
                .doesNotContain(SECOND);
        assertThat(hybrid.reach(RIGHT)).contains(SECOND).doesNotContain(FIRST);
        assertThat(SolvedCalls.read(hybridGraph, KEY).contexts())
                .as("a static call out of an object-less context is analysed under its call site")
                .contains("[site " + MAIN + "[0]]", "[site " + MAIN + "[1]]")
                .as("a static call out of a context keeps that context")
                .noneMatch(context -> context.startsWith("[site " + LEFT) || context.startsWith("[site " + RIGHT));
    }

    @Test
    void givesContextsOnlyToTheClientJarsMethodsUnderClientHybridContexts() throws IOException {
        final Path library = this.fixtureJar(LIBRARY_SOURCE, "lib", "Lib", List.of());
        final Path application = this.fixtureJar(APPLICATION_SOURCE, "app", "Main", List.of(library));

        final SolvedCalls everywhere = SolvedCalls.read(
                this.analyseWith(application, List.of(library), "app-hybrid", "cs:1-hybrid;" + FULL_PLUGINS), KEY);
        assertThat(everywhere.reach(APP_LEFT))
                .as("hybrid contexts everywhere keep the library helper's callers apart")
                .contains(APP_FIRST, APP_THIRD)
                .doesNotContain(APP_SECOND, APP_FOURTH);

        final SolvedCalls selective = SolvedCalls.read(
                this.analyseWith(application, List.of(library), "client-only", "cs:1-clientHybrid;" + FULL_PLUGINS),
                KEY);
        assertThat(selective.reach(APP_LEFT))
                .as("the client's helper keeps its contexts, the library helper is analysed once for both callers")
                .contains(APP_FIRST, APP_THIRD, APP_FOURTH)
                .doesNotContain(APP_SECOND);
    }

    @Test
    void givesContextsOnlyToTheClientJarsMethodsInsideTheScopesUnderScopeHybridContexts() throws IOException {
        final Path library = this.fixtureJar(LIBRARY_SOURCE, "lib", "Lib", List.of());
        final Path application = this.fixtureJar(APPLICATION_SOURCE, "app", "Main", List.of(library));

        final SolvedCalls scoped = SolvedCalls.read(
                this.analyseWith(
                        application,
                        List.of(library),
                        List.of("fixture/"),
                        "scoped",
                        "cs:1-scopeHybrid;" + FULL_PLUGINS),
                KEY);
        assertThat(scoped.reach(APP_LEFT))
                .as("the client's helper inside the scope's package keeps its contexts; the library helper, outside"
                        + " every scope, is analysed once for both callers")
                .contains(APP_FIRST, APP_THIRD, APP_FOURTH)
                .doesNotContain(APP_SECOND);

        final SolvedCalls outside = SolvedCalls.read(
                this.analyseWith(
                        application,
                        List.of(library),
                        List.of("fixture/Main$Step"),
                        "outside",
                        "cs:1-scopeHybrid;" + FULL_PLUGINS),
                KEY);
        assertThat(outside.reach(APP_LEFT))
                .as("a client helper outside the scopes is analysed once for both callers")
                .contains(APP_FIRST, APP_SECOND, APP_THIRD, APP_FOURTH);
    }

    @Test
    void refusesAScopeThatMatchesNoClassOfTheClientJarUnderScopeHybridContexts() throws IOException {
        final Path library = this.fixtureJar(LIBRARY_SOURCE, "lib", "Lib", List.of());
        final Path application = this.fixtureJar(APPLICATION_SOURCE, "app", "Main", List.of(library));

        assertThatThrownBy(() -> this.analyseWith(
                        application,
                        List.of(library),
                        List.of("fixture/Main", "lib/", "fixture/Absent"),
                        "unmatched",
                        "cs:1-scopeHybrid;" + FULL_PLUGINS))
                .as("a scope naming only a library's classes, or no class at all, gives no client method a context,"
                        + " so the run is refused instead of losing those contexts silently")
                .hasStackTraceContaining("[lib/, fixture/Absent]");
        // The failed analysis leaves its log file in the work directory open; reset its logging so the file closes.
        LoggerConfigs.reconfigure();
    }

    @Test
    void refusesARunWithoutScopesUnderScopeHybridContexts() throws IOException {
        final Path library = this.fixtureJar(LIBRARY_SOURCE, "lib", "Lib", List.of());
        final Path application = this.fixtureJar(APPLICATION_SOURCE, "app", "Main", List.of(library));

        assertThatThrownBy(() -> this.analyseWith(
                        application, List.of(library), List.of(), "noscopes", "cs:1-scopeHybrid;" + FULL_PLUGINS))
                .as("without scopes the selector would give no method a context under its name, so the run is refused")
                .hasStackTraceContaining("no fingerprint scopes");
        // The failed analysis leaves its log file in the work directory open; reset its logging so the file closes.
        LoggerConfigs.reconfigure();
    }

    @Test
    void marksAClientSiteWhoseLibraryCalleeRegistersAnUpcall() throws IOException {
        final Path jni = this.fixtureJar(JNI_SOURCE, "jni", "JNINativeInterface", List.of());
        final Path callback = this.fixtureJar(CALLBACK_SOURCE, "callback", "CallbackI", List.of());
        final Path library = this.fixtureJar(REGISTERING_LIBRARY_SOURCE, "reglib", "Lib", List.of(jni));
        final List<Path> libraries = List.of(jni, callback, library);
        final Path application =
                this.fixtureJar(REGISTERING_CLIENT_SOURCE, "regapp", "Main", List.of(library, callback));

        final Path out = this.analyseWith(application, libraries, "upcall-library", UPCALL_PLUGINS);

        final SolvedCalls graph = SolvedCalls.read(out, KEY);
        assertThat(graph.callees(MAIN))
                .as("the callback the library registers is a passage of the client site calling the library")
                .contains(SINK_CALLBACK);
        assertThat(Files.readString(out.resolve(CallGraphWriter.UNRESOLVED), StandardCharsets.UTF_8))
                .as("its reference parameters receive nothing, so the site is marked although every library call"
                        + " has a callee")
                .containsPattern(
                        "(?m)^" + Pattern.quote(MAIN) + "\t\\d+\tpassage\t" + Pattern.quote(LIB_REGISTER) + "$");
        final SolvedGraph solved = SolvedExports.assertReadsBack(out, KEY);
        final SolvedGraph.Plugins plugins = solved.plugins();
        assertThat(plugins.registering().size())
                .as("the registering call and its callback are in the plugins family")
                .isPositive();
        assertThat(plugins.callbacks().values())
                .as("the registered callback methods")
                .isNotEmpty();
        assertThat(Arrays.stream(solved.graph().edges().edgeFlags()))
                .as("the upcall plugin's edge is marked")
                .anyMatch(flags -> (flags & SolvedGraph.UPCALL_EDGE) != 0);
    }

    private Path analyse(final Path jar, final String name, final String contexts) throws IOException {
        return this.analyseWith(jar, name, contexts + PLUGINS);
    }

    private Path analyseWith(final Path jar, final String name, final String options) throws IOException {
        return this.analyseWith(jar, List.of(), name, options);
    }

    private Path analyseWith(final Path jar, final List<Path> libraries, final String name, final String options)
            throws IOException {
        return this.analyseWith(jar, libraries, List.of(), name, options);
    }

    private Path analyseWith(
            final Path jar,
            final List<Path> libraries,
            final List<String> scopes,
            final String name,
            final String options)
            throws IOException {
        final Path out = this.root.resolve(name);
        CallGraphRun.analyse(
                out,
                this.root.resolve(name + "-work"),
                jar,
                libraries,
                "fixture.Main",
                List.of(),
                List.of(),
                scopes,
                options,
                KEY);
        return out;
    }

    private Path fixtureJar() throws IOException {
        return this.fixtureJar(SOURCE, "shapes");
    }

    private Path fixtureJar(final String source, final String name) throws IOException {
        return this.fixtureJar(source, name, "Main", List.of());
    }

    private Path fixtureJar(final String source, final String name, final String type, final List<Path> classPath)
            throws IOException {
        final Path sources = this.root.resolve(name + "-src");
        Files.createDirectories(sources);
        final Path main = Files.writeString(sources.resolve(type + ".java"), source, StandardCharsets.UTF_8);
        final Path classes = this.root.resolve(name + "-classes");
        Files.createDirectories(classes);
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        final List<String> arguments = new ArrayList<>(List.of("-g", "-d", classes.toString()));
        if (!classPath.isEmpty()) {
            arguments.add("-cp");
            arguments.add(String.join(
                    File.pathSeparator, classPath.stream().map(Path::toString).toList()));
        }
        arguments.add(main.toString());
        assertThat(compiler.run(null, null, null, arguments.toArray(new String[0])))
                .isZero();
        final Path jar = this.root.resolve(name + ".jar");
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classes)) {
            walk.filter(Files::isRegularFile).sorted().forEach(files::add);
        }
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream archive = new JarOutputStream(out)) {
            for (final Path file : files) {
                archive.putNextEntry(
                        new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                archive.write(Files.readAllBytes(file));
                archive.closeEntry();
            }
        }
        return jar;
    }
}
