package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link RawFlows} writes the same file with any number of threads: one program, whose world is the JDK's, solved once for each number. The world has many more edges than one block of pointers
 * takes, so the blocks are really shared out; relays, lists and sets, whose numbers follow the order of the rows, are all there.
 */
@SlowTest
class RawFlowsThreadsGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.util.ArrayList;
            import java.util.HashMap;
            import java.util.List;
            import java.util.Map;
            import java.util.function.Function;

            public final class Driver {

                static final Object[] KEPT = new Object[8];

                public static void main(String[] args) throws Exception {
                    Map<String, List<Object>> all = new HashMap<>();
                    Function<String, List<Object>> make = key -> new ArrayList<>(List.of(key));
                    for (String one : args) {
                        all.computeIfAbsent(one, make).add(new Driver());
                    }
                    Object[][] table = new Object[2][3];
                    table[1] = KEPT.clone();
                    System.arraycopy(table[1], 0, KEPT, 0, 3);
                    table[0][0] = Class.forName("fixture.Driver").getDeclaredConstructor().newInstance();
                    all.forEach((key, value) -> KEPT[1] = value.toArray());
                    System.out.println(table[0][0] + String.valueOf(all));
                    server();
                }

                public Driver() { }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String OPTIONS =
            "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;reflection-inference:string-constant;"
                    + "reflection-members:true;reflection-members-unify:true;call-hubs:true;copies-per-call-site:true;pfg-plugin-flows:true;release-pointer-flow-graph:false;";

    @TempDir
    static Path root;

    private static final Map<Integer, Path> WRITTEN = new HashMap<>();

    @BeforeAll
    static void solve() throws IOException {
        System.setProperty(RawFacts2.RUN, "0".repeat(64));
        for (final int threads : new int[] {1, 2, 8}) {
            final Path base = root.resolve(Integer.toString(threads));
            System.setProperty(RawFacts2.DIRECTORY, base.resolve("raw").toString());
            System.setProperty(WriterThreads.FLOW_THREADS, Integer.toString(threads));
            CallGraphRun.analyse(
                    base.resolve("graph"),
                    base.resolve("work"),
                    VarHandleGraphTest.compile(base.resolve("fixture"), "fixture", FIXTURE),
                    List.of(),
                    "fixture.Driver",
                    List.of(),
                    List.of(),
                    List.of(),
                    OPTIONS
                            + ObjectMethodsGraphTest.modulePlugins()
                                    .replace(
                                            CallGraphDump.class.getName(),
                                            RawFacts2.class.getName() + "," + CallGraphDump.class.getName()),
                    "fixture/Driver#server()Lfixture/Driver$Server;",
                    List.of("client fixture", "format 1"));
            WRITTEN.put(threads, base.resolve("raw/flows.txt.gz"));
        }
    }

    @AfterAll
    static void clear() {
        List.of(RawFacts2.RUN, RawFacts2.DIRECTORY, WriterThreads.FLOW_THREADS).forEach(System::clearProperty);
    }

    @Test
    void theFileIsTheSameWithAnyNumberOfThreads() throws IOException {
        final byte[] one = Files.readAllBytes(WRITTEN.get(1));
        assertThat(Files.readAllBytes(WRITTEN.get(2))).isEqualTo(one);
        assertThat(Files.readAllBytes(WRITTEN.get(8))).isEqualTo(one);
    }

    /** What the threads could mix up is there: many rows, and relays, sets and lists, each numbered in the order of their rows and written before the first row that names them. */
    @Test
    void theNumbersFollowTheRows() throws IOException {
        final List<String> rows = rows(Objects.requireNonNull(WRITTEN.get(8)));
        assertThat(rows).hasSizeGreaterThan(100_000);
        for (final String kind : List.of("relay ", "set ", "list ")) {
            final List<String> numbers = rows.stream()
                    .filter(row -> row.startsWith(kind))
                    .map(row -> row.split(" ", 3)[1])
                    .toList();
            assertThat(numbers)
                    .as(kind)
                    .hasSizeGreaterThan(50)
                    .isEqualTo(java.util.stream.IntStream.range(0, numbers.size())
                            .mapToObj(Integer::toString)
                            .toList());
        }
        int lists = 0;
        int used = 0;
        for (final String row : rows) {
            if (row.startsWith("list ")) {
                lists++;
            } else if (row.startsWith("uses ")) {
                used++;
                assertThat(Integer.parseInt(row.substring(row.lastIndexOf(' ') + 1)))
                        .as(row)
                        .isLessThan(lists);
            }
        }
        assertThat(used).isGreaterThan(lists);
        assertThat(rows.stream().collect(Collectors.groupingBy(row -> row.split(" ", 2)[0], Collectors.counting())))
                .containsKeys("flow", "put", "sum", "fields");
    }

    private static List<String> rows(final Path file) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(file));
                BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return new ArrayList<>(reader.lines().toList());
        }
    }
}
