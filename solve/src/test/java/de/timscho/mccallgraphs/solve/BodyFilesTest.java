package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import de.timscho.mccallgraphs.solve.testing.WindowsLibrary;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link BodyFiles} makes the files with the bodies of a small solved program again, from its jar and the rest alone. One
 * class of the program has no file, so its methods are the solver's own and stand in the rest.
 */
@WindowsLibrary
class BodyFilesTest {

    private static final String FIXTURE = """
            package fixture;

            import java.util.function.Supplier;

            class Gone {
                static Object kept;

                static Object value() { return null; }
            }

            public final class Driver {
                static String name = "a b \\u00e4 \\\\ \\r\\n";

                public static void main(String[] args) {
                    Supplier<Object> make = Driver::new;
                    Gone.kept = make.get();
                    use(Gone.value());
                    try {
                        use((Driver) Gone.kept);
                    } catch (ClassCastException e) {
                        use(name + args.length);
                    }
                    server();
                }

                static void use(Object value) { }

                static int unused(int[][] table) { return table[1][0] + name.length(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String SERVER_GETTER = "fixture/Driver#server()Lfixture/Driver$Server;";

    @TempDir
    static Path root;

    private static Path client = Path.of("");
    private static Path solved = Path.of("");

    @BeforeAll
    static void solve(@TempDir final Path base) throws IOException {
        solved = root.resolve("solved");
        final Path classes = base.resolve("fixture/classes");
        VarHandleGraphTest.compile(base.resolve("fixture"), "fixture", FIXTURE);
        Files.delete(classes.resolve("fixture/Gone.class"));
        client = ObjectMethodsGraphTest.jar(classes, root.resolve("client.jar"));
        final String options =
                "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;pfg-plugin-flows:true;release-pointer-flow-graph:false;"
                        + ObjectMethodsGraphTest.modulePlugins()
                                .replace(
                                        CallGraphDump.class.getName(),
                                        RawFacts2.class.getName() + "," + CallGraphDump.class.getName());
        System.setProperty(RawFacts2.RUN, "0".repeat(64));
        System.setProperty(RawFacts2.DIRECTORY, solved.toString());
        CallGraphRun.analyse(
                base.resolve("graph"),
                base.resolve("work"),
                client,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                options,
                SERVER_GETTER,
                List.of("client fixture", "format 1"));
        Files.write(
                solved.resolve("key.txt"),
                List.of(
                        "client " + CallGraphKey.sha256(client),
                        "client-java " + Runtime.version().feature(),
                        "options " + options,
                        "server-getter " + SERVER_GETTER));
    }

    @AfterAll
    static void clear() {
        List.of(RawFacts2.RUN, RawFacts2.DIRECTORY, AnalysedJdk.HOME, CallGraphRun.LIBRARY_DATA)
                .forEach(System::clearProperty);
    }

    @Test
    void makesTheFilesFromTheJarAndTheRest(@TempDir final Path folder) throws IOException {
        final Path rest = folder.resolve("rest.txt");
        run("rest", solved, rest, client, folder);
        final List<String> rows = Files.readAllLines(rest, StandardCharsets.ISO_8859_1);
        assertThat(rows.get(0)).startsWith("part code ");
        assertThat(rows.get(1)).startsWith("part unreached ");
        assertThat(rows.stream().filter(row -> row.startsWith("M ")))
                .isNotEmpty()
                .allMatch(row -> row.startsWith("M fixture/Gone#"));

        final Path again = withoutBodies(folder);
        run("bodies", again, rest, client, folder);
        for (final String name : List.of("code", "unreached")) {
            assertThat(content(again, name)).as(name).isEqualTo(content(solved, name));
        }
        assertThat(content(again, "unreached")).contains("M fixture/Driver#unused([[I)I ");
    }

    @Test
    void refusesARestWithoutABodyThatTheJarDoesNotGive(@TempDir final Path folder) throws IOException {
        final Path rest = folder.resolve("rest.txt");
        run("rest", solved, rest, client, folder);
        final List<String> parts = Files.readAllLines(rest, StandardCharsets.ISO_8859_1).stream()
                .filter(row -> row.startsWith("part "))
                .toList();
        Files.writeString(rest, String.join("\n", parts) + "\n");
        final Path again = withoutBodies(folder);
        assertThatExceptionOfType(IOException.class)
                .isThrownBy(() -> run("bodies", again, rest, client, folder))
                .withMessageContaining("methods for code, left are");
    }

    @Test
    void refusesAnotherJarThanTheOneOfTheKey(@TempDir final Path folder) throws IOException {
        final Path other = Files.write(folder.resolve("other.jar"), new byte[] {1});
        assertThatExceptionOfType(IllegalArgumentException.class)
                .isThrownBy(() -> run("rest", solved, folder.resolve("rest.txt"), other, folder))
                .withMessageContaining("not the one of the key");
        assertThatExceptionOfType(IllegalArgumentException.class)
                .isThrownBy(() -> run("rest", solved, folder.resolve("rest.txt"), client, folder, other))
                .withMessageContaining("not in the key: other.jar");
    }

    @Test
    void refusesAnotherTimeZone() {
        final TimeZone before = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
            assertThatExceptionOfType(IllegalStateException.class)
                    .isThrownBy(() -> BodyFiles.main(new String[] {"none"}))
                    .withMessageContaining(UtcZone.ARGUMENT);
        } finally {
            TimeZone.setDefault(before);
        }
    }

    private static void run(
            final String step,
            final Path graph,
            final Path rest,
            final Path jar,
            final Path work,
            final Path... libraries)
            throws IOException {
        final List<String> rows = new ArrayList<>(
                List.of(step, graph.toString(), rest.toString(), jar.toString(), System.getProperty("java.home")));
        for (final Path library : libraries) {
            rows.add(library.toString());
        }
        final Path arguments = Files.write(work.resolve("arguments"), rows);
        BodyFiles.main(new String[] {arguments.toString()});
    }

    private static Path withoutBodies(final Path folder) throws IOException {
        final Path again = Files.createDirectory(folder.resolve("again"));
        for (final String name : List.of("key.txt", "methods.txt.gz", "fields.txt.gz")) {
            Files.copy(solved.resolve(name), again.resolve(name));
        }
        return again;
    }

    private static String content(final Path folder, final String name) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(folder.resolve(name + ".txt.gz")))) {
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }
}
