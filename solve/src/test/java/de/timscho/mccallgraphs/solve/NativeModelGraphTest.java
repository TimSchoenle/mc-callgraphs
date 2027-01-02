package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The calls of the IR that Tai-e's native model builds for a native method, in a full-scope graph: {@code Thread#start}
 * enters the native {@code Thread#start0}, whose modelled IR calls {@code run}. That call is a statement of the native
 * method's IR, so the client method it reaches is a passage of the client site and is reached from {@code main}, as
 * the graph written straight from the solver had it. The golden graph of this fixture was recorded from that writer,
 * before the graph was written from the solved export, and re-recorded in format 5 (passage sets in
 * {@code passages.txt}) when the two changes met.
 */
@SlowTest
class NativeModelGraphTest {

    private static final String FIXTURE = """
            package fixture;

            final class Work implements Runnable {
                public void run() { }
            }

            public final class Driver {

                public static void main(String[] args) {
                    new Thread(new Work()).start();
                    server();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String MAIN = "fixture/Driver#main([Ljava/lang/String;)V";

    private static final String WORK = "fixture/Work#run()V";

    @TempDir
    static Path root;

    private static Path out;

    @BeforeAll
    static void analyse() throws IOException {
        out = root.resolve("graph");
        CallGraphRun.analyse(
                out,
                root.resolve("work"),
                VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE),
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;"
                        + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
    }

    /** The method a started thread runs, entered through the native model's IR of {@code start0}, is a passage. */
    @Test
    void theRunMethodOfAStartedThreadIsAPassageOfTheStartSite() throws IOException {
        assertThat(passages(MAIN)).contains(WORK);
    }

    /** The main reach follows the calls of a native method's modelled IR. */
    @Test
    void theMainReachFollowsTheCallsOfANativeMethodsModelledIr() throws IOException {
        final List<String> names = Files.readAllLines(out.resolve("names.txt"), StandardCharsets.UTF_8);
        final Set<String> reached = new HashSet<>();
        for (final String range : Files.readString(out.resolve("mainreach.txt"), StandardCharsets.UTF_8)
                .strip()
                .split("[,\n]", -1)) {
            final int dash = range.indexOf('-');
            final int first = Integer.parseInt(dash < 0 ? range : range.substring(0, dash));
            final int last = dash < 0 ? first : Integer.parseInt(range.substring(dash + 1));
            for (int id = first; id <= last; id++) {
                reached.add(names.get(id));
            }
        }
        assertThat(reached).as("the main reach, by name").contains(WORK);
    }

    /** The passage targets of every site of a caller under any context, by name. */
    private static Set<String> passages(final String caller) throws IOException {
        final GraphSites graph = GraphSites.read(out);
        final List<String> names = Files.readAllLines(out.resolve("names.txt"), StandardCharsets.UTF_8);
        final String id = Integer.toString(names.indexOf(caller));
        final Set<String> passages = new HashSet<>();
        for (int shard = 0; shard < 16; shard++) {
            for (final String row : Files.readAllLines(out.resolve(Integer.toHexString(shard) + ".txt"))) {
                final String[] columns = row.split("\t", -1);
                if (columns[0].equals(id) || columns[0].startsWith(id + "@")) {
                    addPassages(columns[1], graph, passages);
                }
            }
        }
        return passages;
    }

    /** Adds the methods the passages ({@code bci~set}, a line of {@code passages.txt}) of a row's site column reach. */
    private static void addPassages(final String sites, final GraphSites graph, final Set<String> passages) {
        for (final String site : sites.split(";", -1)) {
            final int passage = site.indexOf('~');
            if (passage < 0) {
                continue;
            }
            for (final String node : graph.passageNodes(site.substring(passage + 1))) {
                passages.add(graph.name(node));
            }
        }
    }
}
