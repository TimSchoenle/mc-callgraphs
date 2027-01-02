package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The option {@code context-classes} of {@code cs:1-scopeHybrid}: a JDK helper ({@code Objects.requireNonNull}) and a
 * library helper that return what their caller hands in are analysed once for both callers outside the fingerprint
 * scopes, so each caller runs the other's step too; named as further context classes, each call of them is analysed
 * under its call site, which keeps the callers apart. The graph with the option has only edges of the graph without it.
 */
@SlowTest
class ContextClassesGraphTest {

    /** A library helper that returns what its caller hands in. */
    private static final String LIBRARY_SOURCE = """
            package lib;

            public final class Lib {
                public static Object identity(Object value) { return value; }
            }
            """;

    /** Two static callers, outside the scopes, each pass one step through the JDK helper and one through the library's. */
    private static final String APPLICATION_SOURCE = """
            package fixture;

            import java.util.Objects;
            import lib.Lib;

            public final class Main {
                interface Step { void run(); }

                static final class FirstStep implements Step { @Override public void run() { first(); } }

                static final class SecondStep implements Step { @Override public void run() { second(); } }

                static final class ThirdStep implements Step { @Override public void run() { third(); } }

                static final class FourthStep implements Step { @Override public void run() { fourth(); } }

                static void first() { }

                static void second() { }

                static void third() { }

                static void fourth() { }

                public static void main(String[] args) {
                    left();
                    right();
                }

                static void left() {
                    ((Step) Objects.requireNonNull((Object) new FirstStep())).run();
                    ((Step) Lib.identity(new ThirdStep())).run();
                }

                static void right() {
                    ((Step) Objects.requireNonNull((Object) new SecondStep())).run();
                    ((Step) Lib.identity(new FourthStep())).run();
                }
            }
            """;

    private static final String FULL = "cs:1-scopeHybrid;implicit-entries:false;only-app:false;"
            + "handle-invokedynamic:false;plugins:[" + CallGraphEntries.class.getName() + ","
            + CallGraphDump.class.getName() + "]";
    /** A scope that matches a client class without a method body, so every client method is outside the scopes. */
    private static final List<String> SCOPES = List.of("fixture/Main$Step");

    private static final List<String> KEY = List.of("client fixture", "format x");
    private static final String LEFT = "fixture/Main#left()V";
    private static final String RIGHT = "fixture/Main#right()V";
    private static final String FIRST = "fixture/Main#first()V";
    private static final String SECOND = "fixture/Main#second()V";
    private static final String THIRD = "fixture/Main#third()V";
    private static final String FOURTH = "fixture/Main#fourth()V";
    private static final String REQUIRE_NON_NULL =
            "java/util/Objects#requireNonNull(Ljava/lang/Object;)Ljava/lang/Object;";

    @TempDir
    Path root;

    @Test
    void keepsTheCallersOfANamedJdkAndLibraryHelperApartWithOnlyEdgesOfTheGraphWithoutThem() throws IOException {
        final Path library = this.fixtureJar(LIBRARY_SOURCE, "lib", "Lib", List.of());
        final Path application = this.fixtureJar(APPLICATION_SOURCE, "app", "Main", List.of(library));

        final SolvedCalls merged = SolvedCalls.read(this.analyse(application, library, "merged", FULL), KEY);
        assertThat(merged.reach(LEFT))
                .as("without further context classes both helpers are analysed once for both callers")
                .contains(FIRST, SECOND, THIRD, FOURTH);

        final Path apartGraph =
                this.analyse(application, library, "apart", FULL + ";context-classes:[java/util/Objects,lib/]");
        final SolvedCalls apart = SolvedCalls.read(apartGraph, KEY);
        assertThat(apart.reach(LEFT))
                .as("named, each helper call is analysed under its call site: the left caller runs its own steps")
                .contains(FIRST, THIRD)
                .doesNotContain(SECOND, FOURTH);
        assertThat(apart.reach(RIGHT)).contains(SECOND, FOURTH).doesNotContain(FIRST, THIRD);
        assertThat(SolvedCalls.read(apartGraph, KEY).contexts())
                .as("the JDK helper and the library helper are analysed under their callers' sites")
                .anyMatch(context -> context.startsWith("[site " + LEFT))
                .anyMatch(context -> context.startsWith("[site " + RIGHT));
        assertThat(apart.callees(LEFT))
                .as("the JDK helper is a target of the left caller under its own context")
                .contains(REQUIRE_NON_NULL);

        assertThat(edges(apart))
                .as("contexts only split the named helpers' analysis: every edge of the graph with them is an edge of"
                        + " the graph without them")
                .isSubsetOf(edges(merged))
                .hasSizeLessThan(edges(merged).size());
        assertThat(apart.reached())
                .as("and every method it reaches is reached without them")
                .isSubsetOf(merged.reached());
    }

    @Test
    void givesAHelperCallOneContextWhetherItsScopedCallerRunsUnderTheEmptyContextOrUnderItsOwn() throws IOException {
        final Path library = this.fixtureJar(LIBRARY_SOURCE, "lib", "Lib", List.of());
        final Path application = this.fixtureJar(APPLICATION_SOURCE, "app", "Main", List.of(library));

        // The left caller is scoped and a root: it runs under the empty context as an entry and under the call-site
        // context of main's call. Its helper calls then take the call-site context once out of the empty context and
        // once out of main's site truncated to the limit; the analysis compares contexts by identity, so both must be
        // the one interned context, or the solved export refuses two contexts with one text.
        final Path rooted = this.analyse(
                application,
                library,
                List.of("fixture/"),
                List.of(LEFT),
                "rooted",
                FULL + ";context-classes:[java/util/Objects,lib/]");

        final List<String> contexts = SolvedCalls.read(rooted, KEY).contexts();
        assertThat(contexts).as("each context once, by its text").doesNotHaveDuplicates();
        final SolvedCalls view = SolvedCalls.read(rooted, KEY);
        assertThat(view.reach(LEFT))
                .as("the left caller still runs only its own steps")
                .contains(FIRST, THIRD)
                .doesNotContain(SECOND, FOURTH);
    }

    /** The calls of the client's methods, by the methods' keys, with every context projected away. */
    private static Set<String> edges(final SolvedCalls view) {
        final Set<String> edges = new HashSet<>();
        for (final String caller : view.reachedClient()) {
            view.callees(caller).forEach(callee -> edges.add(caller + " -> " + callee));
        }
        return edges;
    }

    private Path analyse(final Path jar, final Path library, final String name, final String options)
            throws IOException {
        return this.analyse(jar, library, SCOPES, List.of(), name, options);
    }

    private Path analyse(
            final Path jar,
            final Path library,
            final List<String> scopes,
            final List<String> roots,
            final String name,
            final String options)
            throws IOException {
        final Path out = this.root.resolve(name);
        CallGraphRun.analyse(
                out,
                this.root.resolve(name + "-work"),
                jar,
                List.of(library),
                "fixture.Main",
                List.of(),
                roots,
                scopes,
                options,
                KEY);
        return out;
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
