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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The solver's option {@code call-batching} under {@code cs:1-scopeHybrid}: the batched solve selects the context of an
 * instance call once per call site and callee wherever {@code KScopeHybridSelector} reports it independent of the
 * receiver object, and must write the same call graph, reach, contexts and receiver sets, byte for byte, as the solve
 * that selects it per receiver object. The {@code verify} solve checks each such report against every further receiver
 * object and fails on the first that selects another context.
 *
 * <p>The fixture pools two receiver objects into one static field before each call, so one points-to delta of the call
 * site carries both: a scoped method (hybrid context, the receiver object), a scoped effect-free leaf (the empty
 * context), a library method (empty, or with the library named as a further context class the call-site context) and a
 * JDK method (empty).
 */
@SlowTest
class ReceiverFreeCallBatchingGraphTest {

    /** A library method that returns what its caller hands in. */
    private static final String LIBRARY_SOURCE = """
            package lib;

            public final class Lib {
                public Object pass(Object value) { return value; }
            }
            """;

    private static final String APPLICATION_SOURCE = """
            package fixture;

            import java.util.ArrayList;
            import java.util.List;
            import lib.Lib;

            final class Box {
                private final Object value;
                private final int size;

                Box(Object value, int size) { this.value = value; this.size = size; }

                Object get() { return value; }

                int size() { return size; }
            }

            public final class Main {
                interface Step { void run(); }

                static final class FirstStep implements Step { @Override public void run() { first(); } }

                static final class SecondStep implements Step { @Override public void run() { second(); } }

                static final class ThirdStep implements Step { @Override public void run() { third(); } }

                static final class FourthStep implements Step { @Override public void run() { fourth(); } }

                static Object boxes;
                static Object libs;
                static Object lists;

                static void first() { }

                static void second() { }

                static void third() { }

                static void fourth() { }

                @SuppressWarnings("unchecked")
                public static void main(String[] args) {
                    boxes = new Box(new FirstStep(), args.length);
                    boxes = new Box(new SecondStep(), args.length);
                    libs = new Lib();
                    libs = new Lib();
                    lists = new ArrayList<Object>();
                    lists = new ArrayList<Object>();
                    Box box = (Box) boxes;
                    ((Step) box.get()).run();
                    if (box.size() > args.length) {
                        ((Step) ((Lib) libs).pass(new ThirdStep())).run();
                    }
                    ((List<Object>) lists).add(new FourthStep());
                }
            }
            """;

    private static final String FULL = "cs:1-scopeHybrid;implicit-entries:false;only-app:false;"
            + "handle-invokedynamic:false;plugins:[" + CallGraphEntries.class.getName() + ","
            + CallGraphDump.class.getName() + "]";

    private static final List<String> SCOPES = List.of("fixture/Box");

    private static final List<String> KEY = List.of("client fixture", "format x");

    @TempDir
    Path root;

    @Test
    void batchedSolveWritesTheSameFilesAsThePerObjectSolve() throws IOException {
        this.assertBatchedEqualsPerObject(FULL);
    }

    @Test
    void batchedSolveWritesTheSameFilesAsThePerObjectSolveWithTheLibraryAsFurtherContextClasses() throws IOException {
        this.assertBatchedEqualsPerObject(FULL + ";context-classes:[lib/]");
    }

    /** Solves the fixture per object, batched and verified under the options, and compares the written files. */
    private void assertBatchedEqualsPerObject(final String options) throws IOException {
        final Path library = this.fixtureJar(LIBRARY_SOURCE, "lib", "Lib", List.of());
        final Path application = this.fixtureJar(APPLICATION_SOURCE, "app", "Main", List.of(library));

        final Path perObject = this.analyse(application, library, "per-object", options + ";call-batching:per-object");
        assertThat(Files.readAllLines(perObject.resolve(CallGraphWriter.CONTEXTS), StandardCharsets.UTF_8))
                .as("the scoped getter is analysed under each of its two receiver objects")
                .filteredOn(context -> context.contains("Box"))
                .hasSizeGreaterThanOrEqualTo(2);

        final Path batched = this.analyse(application, library, "batched", options + ";call-batching:batched");
        assertThat(files(batched)).as("batched against per-object").isEqualTo(files(perObject));

        final Path verified = this.analyse(application, library, "verify", options + ";call-batching:verify");
        assertThat(files(verified)).as("verify against per-object").isEqualTo(files(perObject));
    }

    /** Every regular file under the directory, by its relative path, as text of its bytes. */
    private static Map<String, String> files(final Path directory) throws IOException {
        final Map<String, String> files = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(directory)) {
            for (final Path file : walk.filter(Files::isRegularFile).toList()) {
                files.put(
                        directory.relativize(file).toString().replace('\\', '/'),
                        new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1));
            }
        }
        return files;
    }

    private Path analyse(final Path jar, final Path library, final String name, final String options)
            throws IOException {
        final Path out = this.root.resolve(name);
        CallGraphRun.analyse(
                out,
                this.root.resolve(name + "-work"),
                jar,
                List.of(library),
                "fixture.Main",
                List.of(),
                List.of(),
                SCOPES,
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
