package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.SolvedFormat.Family;
import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The objects of the solved export do not depend on the solve order: a merged object (here the exceptions of one type)
 * answers for its container with that of the object it got first, so the export gives it none, only the sorted methods
 * of all its parts. The fixture allocates one exception type in three methods that the work list orders reach in
 * different orders, as their receivers arrive through chains of static fields of different lengths.
 */
@SlowTest
class MergedObjectExportTest {

    private static final String FIXTURE = """
            package fixture;

            public final class Driver {
                static final class Failure extends RuntimeException { }

                interface Task { Object make(); }
                static final class Near implements Task { public Object make() { return new Failure(); } }
                static final class Middle implements Task { public Object make() { return new Failure(); } }
                static final class Far implements Task { public Object make() { return new Failure(); } }

                static Task f0, f1, f2, f3, f4, f5;
                static Task m0, m1, m2;
                static Object kept;

                public static void main(String[] args) {
                    f0 = new Far();
                    f1 = f0;
                    f2 = f1;
                    f3 = f2;
                    f4 = f3;
                    f5 = f4;
                    m0 = new Middle();
                    m1 = m0;
                    m2 = m1;
                    kept = f5.make();
                    kept = m2.make();
                    kept = new Near().make();
                    server();
                }

                static Server server() { return null; }
                static final class Server { }
            }
            """;

    private static final List<String> ORDERS = List.of("fifo", "topo", "lrf");

    private static final List<String> KEY = List.of("client fixture", "format 1");

    private static final Map<String, SolvedGraph> GRAPHS = new HashMap<>();

    /** The bytes of each order's objects family. */
    private static final Map<String, byte[]> OBJECTS = new HashMap<>();

    /** A parameter, not a field: the assertions of the test are the check, so no golden graph is recorded for it. */
    @BeforeAll
    static void analyse(@TempDir final Path root) throws IOException {
        final Path jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        for (final String order : ORDERS) {
            CallGraphRun.analyse(
                    root.resolve(order),
                    root.resolve(order + "-work"),
                    jar,
                    List.of(),
                    "fixture.Driver",
                    List.of(),
                    List.of(),
                    List.of(),
                    "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;worklist-order:" + order
                            + ";plugins:[" + CallGraphDump.class.getName() + "]",
                    "fixture/Driver#server()Lfixture/Driver$Server;",
                    KEY);
            final Path export = SolvedExports.of(root.resolve(order));
            GRAPHS.put(order, SolvedGraphFile.read(export, KEY));
            OBJECTS.put(order, Files.readAllBytes(export.resolve(Family.OBJECTS.file())));
        }
    }

    @Test
    void aMergedObjectHasItsPartsMethodsAndNoContainer() {
        for (final String order : ORDERS) {
            final SolvedGraph.Objects objects =
                    Objects.requireNonNull(GRAPHS.get(order), order).objects();
            final int failure = List.of(objects.types()).indexOf("fixture.Driver$Failure");
            assertThat(failure).as("the exported exception object").isNotNegative();
            assertThat(objects.kinds()[failure]).isEqualTo(SolvedGraph.ObjectKind.MERGED.number());
            assertThat(objects.parts().end(failure) - objects.parts().start(failure))
                    .as("the methods that allocate it")
                    .isEqualTo(3);
            assertThat(objects.containers()[failure]).as(order).isEqualTo(SolvedGraph.NONE);
        }
    }

    @Test
    void theObjectsAreTheSameInEveryOrder() {
        for (final String order : ORDERS) {
            assertThat(OBJECTS.get(order)).as(order).isEqualTo(OBJECTS.get(ORDERS.getFirst()));
        }
    }
}
