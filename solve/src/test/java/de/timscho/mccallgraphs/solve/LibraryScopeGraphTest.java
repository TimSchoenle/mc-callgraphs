package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.WindowsLibrary;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tai-e with {@code analysed-libraries} ({@link LibraryScopePlugin}) on a client that hands a callback to a JDK method
 * inside the analysed prefixes and one to a JDK method outside them. Tai-e's frontend treats every class outside the
 * JRE as application code, which the scope always analyses, so the library side of the fixture is the JDK itself.
 *
 * <p>The body inside is processed, so the callback it calls is reached. The body outside is not: the client methods
 * behind it stay unreached in the graph, and the client site calling it is an unresolved passage, the mark the reader
 * falls back on for what an unprocessed body may reach. With the outside package among the prefixes, in the same JVM,
 * the client methods behind it are reached.
 */
class LibraryScopeGraphTest {

    /**
     * Main hands a supplier to {@code Objects#requireNonNullElseGet} (in {@code java/util/}), which calls it, and a
     * consumer to the default method {@code Iterable#forEach} (in {@code java/lang/}) of its own iterable, which calls
     * the iterable's {@code iterator()} and the consumer. Each of these client methods is reached only through its JDK
     * method.
     */
    private static final String CLIENT_SOURCE = """
            package fixture;

            import java.util.Collections;
            import java.util.Iterator;
            import java.util.function.Consumer;
            import java.util.function.Supplier;

            public final class Main {
                static final class InsideTask implements Supplier<Object> {
                    @Override public Object get() { return this; }
                }

                static final class Tasks implements Iterable<Object> {
                    @Override public Iterator<Object> iterator() { return Collections.emptyIterator(); }
                }

                static final class OutsideTask implements Consumer<Object> {
                    @Override public void accept(Object value) { }
                }

                public static void main(String[] args) {
                    java.util.Objects.requireNonNullElseGet(null, new InsideTask());
                    new Tasks().forEach(new OutsideTask());
                }
            }
            """;

    private static final String MAIN = "fixture/Main#main([Ljava/lang/String;)V";
    private static final String INSIDE_CALL =
            "java/util/Objects#requireNonNullElseGet(Ljava/lang/Object;Ljava/util/function/Supplier;)Ljava/lang/Object;";
    private static final String OUTSIDE_CALL = "java/lang/Iterable#forEach(Ljava/util/function/Consumer;)V";
    private static final String INSIDE_TASK = "fixture/Main$InsideTask#get()Ljava/lang/Object;";
    private static final String ITERATOR = "fixture/Main$Tasks#iterator()Ljava/util/Iterator;";
    private static final String OUTSIDE_TASK = "fixture/Main$OutsideTask#accept(Ljava/lang/Object;)V";
    private static final String BASE = "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;";
    private static final String PLUGINS = ";plugins:[" + CallGraphDump.class.getName() + "]";
    private static final List<String> KEY = List.of("client fixture", "format x");

    @TempDir
    Path root;

    @Test
    @WindowsLibrary
    void processesTheBodiesOfLibraryMethodsInsideThePrefixesOnly() throws IOException {
        final Path client = this.jar(this.compile(), "client");

        final Path out = this.analyse(client, "inside", "java/util/");
        final SolvedCalls graph = SolvedCalls.read(out, KEY);
        assertThat(graph.callees(MAIN))
                .as("both JDK calls are edges, processed or not")
                .contains(INSIDE_CALL, OUTSIDE_CALL);
        final Set<String> names = graph.reached();
        assertThat(names)
                .as("the processed body inside the prefixes calls its callback")
                .contains(INSIDE_TASK)
                .as("the body outside the prefixes is not processed: nothing behind it is reached")
                .doesNotContain(ITERATOR, OUTSIDE_TASK);
        assertThat(Files.readString(out.resolve(CallGraphWriter.UNRESOLVED), StandardCharsets.UTF_8))
                .as("the call of the unprocessed body is a passage the reader falls back on")
                .containsPattern(passage(OUTSIDE_CALL));

        final Path wide = this.analyse(client, "wide", "java/lang/,java/util/");
        assertThat(SolvedCalls.read(wide, KEY).reached())
                .as("with the outside package among the prefixes, in the same JVM, what is behind its body is reached")
                .contains(INSIDE_TASK, ITERATOR, OUTSIDE_TASK);
    }

    /** The unresolved row of a call of a library method from main: a passage. */
    private static Pattern passage(final String callee) {
        return Pattern.compile("(?m)^" + Pattern.quote(MAIN) + "\t\\d+\tpassage\t" + Pattern.quote(callee) + "$");
    }

    private Path analyse(final Path client, final String name, final String prefixes) throws IOException {
        final Path out = this.root.resolve(name);
        CallGraphRun.analyse(
                out,
                this.root.resolve(name + "-work"),
                client,
                List.of(),
                "fixture.Main",
                List.of(),
                List.of(),
                List.of(),
                BASE + "analysed-libraries:[" + prefixes + "]" + PLUGINS,
                KEY);
        return out;
    }

    private Path compile() throws IOException {
        final Path source =
                Files.createDirectories(this.root.resolve("client-src")).resolve("Main.java");
        Files.writeString(source, CLIENT_SOURCE, StandardCharsets.UTF_8);
        final Path classes = Files.createDirectories(this.root.resolve("client-classes"));
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", classes.toString(), source.toString()))
                .isZero();
        return classes;
    }

    private Path jar(final Path classes, final String name) throws IOException {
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
