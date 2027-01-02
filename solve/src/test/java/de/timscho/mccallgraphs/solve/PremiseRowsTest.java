package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.plugin.util.LeftOut;

/** What the premises of the solve cut out is told by the premise's name: the planted cuts of each program are the rows, and nothing else. */
@SlowTest
class PremiseRowsTest {

    private static final String SOURCE = """
            package fixture;

            public final class Driver {
                public static class Server { public void tick() { } }

                public static final class Integrated extends Server { }

                public static class Level { public Server getServer() { return null; } }

                interface Callback { void called(); }

                static native void register(Callback callback, Object any);

                static native void open(String name);

                public static void main(String[] args) {
                    Server server = new Integrated();
                    server.tick();
                    new Level().getServer();
                    register(() -> { }, new Level());
                    open("x");
                }
            }
            """;

    /** The rows of one rule after the last solve of this program: per method of a place the names. */
    static Map<String, List<String>> told(final String rule) {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final Map<String, List<String>> told = new TreeMap<>();
        result.<LeftOut>getResult(LeftOut.KEY).rows().stream()
                .filter(row -> row.rule().equals(rule))
                .forEach(row -> told.computeIfAbsent(row.method().getSignature(), method -> new ArrayList<>())
                        .addAll(row.names()));
        return told;
    }

    private static final String PLUGINS =
            "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;plugins:["
                    + NoServerPlugin.class.getName() + "," + UpcallPlugin.class.getName() + ","
                    + CallGraphDump.class.getName() + "]";

    @TempDir
    Path root;

    @Test
    void theServerAndTheNativeCallbacksAreTold() throws IOException {
        final Path jar = VarHandleGraphTest.compile(this.root.resolve("source"), "fixture", SOURCE);
        CallGraphRun.analyse(
                this.root.resolve("out"),
                this.root.resolve("work"),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                PLUGINS,
                "fixture/Driver$Level#getServer()Lfixture/Driver$Server;",
                "",
                List.of("client fixture"));

        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final List<LeftOut.Row> rows = result.<LeftOut>getResult(LeftOut.KEY).rows().stream()
                .filter(row -> row.method().getDeclaringClass().getName().equals("fixture.Driver"))
                .toList();
        assertThat(rows)
                .extracting(LeftOut.Row::rule, row -> row.method().getName(), LeftOut.Row::param, LeftOut.Row::names)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                "server-getter", "main", LeftOut.THIS, List.of("fixture.Driver$Integrated")),
                        org.assertj.core.groups.Tuple.tuple(
                                "upcalls.tsv",
                                "register",
                                0,
                                List.of("the methods of fixture.Driver$Callback that are not abstract")),
                        org.assertj.core.groups.Tuple.tuple(
                                "upcalls.tsv", "register", 1, List.of("every method of java.lang.Object")));
    }
}
