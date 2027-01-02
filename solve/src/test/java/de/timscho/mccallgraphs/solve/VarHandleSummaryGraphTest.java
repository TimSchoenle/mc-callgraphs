package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;

/**
 * Coarse {@code VarHandle} accesses on one object of many reference fields: Tai-e with the module's own plugin list on
 * a fixture compiled in the test. Every unresolved access still moves its objects into every field the stored type
 * fits and out of every field to its result, while the number of flow edges the coarse model adds grows with the
 * fields plus the accesses, not with their product.
 */
@SlowTest
class VarHandleSummaryGraphTest {

    /** The reference fields of the fixture's {@code Box}. */
    private static final int FIELDS = 8;

    /** The unresolved accesses of the fixture on a {@code Box}: four stores and four loads. */
    private static final int ACCESSES = 8;

    /** Also analysed by {@link VarHandleUnifiedSummariesGraphTest}. */
    static final String FIXTURE = """
            package fixture;

            import java.lang.invoke.VarHandle;

            interface Task { void run(); }

            final class Queued implements Task { public void run() { } }
            final class Referenced implements Task { public void run() { } }

            final class Box {
                Task a;
                Task b;
                Task c;
                Task d;
                Task e;
                Task f;
                Queued onlyQueued;
                Referenced onlyReferenced;
            }

            public final class Driver {
                public static void main(String[] args) {
                    Box box = new Box();
                    put1(null, box, new Queued());
                    put2(null, box, new Referenced());
                    put3(null, box, new Queued());
                    put4(null, box, new Referenced());
                    loaded(get1(null, box), get2(null, box), get3(null, box), get4(null, box));
                    onlyQueued(box);
                    onlyReferenced(box);
                    server();
                }

                static void put1(VarHandle handle, Object box, Task value) { handle.set(box, value); }
                static void put2(VarHandle handle, Object box, Task value) { handle.setRelease(box, value); }
                static void put3(VarHandle handle, Object box, Task value) { handle.setVolatile(box, value); }
                static void put4(VarHandle handle, Object box, Task value) { handle.setOpaque(box, value); }

                static Object get1(VarHandle handle, Object box) { return handle.get(box); }
                static Object get2(VarHandle handle, Object box) { return handle.getAcquire(box); }
                static Object get3(VarHandle handle, Object box) { return handle.getVolatile(box); }
                static Object get4(VarHandle handle, Object box) { return handle.getOpaque(box); }

                static void loaded(Object first, Object second, Object third, Object fourth) {
                    ((Task) first).run();
                    ((Task) second).run();
                    ((Task) third).run();
                    ((Task) fourth).run();
                }

                static void onlyQueued(Box box) { box.onlyQueued.run(); }
                static void onlyReferenced(Box box) { box.onlyReferenced.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String QUEUED = "fixture/Queued#run()V";
    private static final String REFERENCED = "fixture/Referenced#run()V";

    @TempDir
    static Path root;

    private static Map<String, Map<Integer, Set<String>>> graph = Map.of();
    private static long coarseEdges;

    @BeforeAll
    static void analyse() throws IOException {
        final Path out = root.resolve("graph");
        CallGraphRun.analyse(
                out,
                root.resolve("work"),
                VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE),
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;"
                        + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        graph = ObjectMethodsGraphTest.sites(out);
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final VarHandleSites sites = result.getResult(VarHandleSites.KEY);
        coarseEdges = sites.coarseEdges();
    }

    @Test
    void everyStoredObjectReachesTheLoadsOfEveryUnresolvedAccess() {
        assertThat(callees("fixture/Driver#loaded(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;"
                        + "Ljava/lang/Object;)V"))
                .containsExactlyInAnyOrder(QUEUED, REFERENCED);
    }

    @Test
    void aStoredObjectReachesOnlyTheFieldsItsTypeFits() {
        assertThat(callees("fixture/Driver#onlyQueued(Lfixture/Box;)V")).containsExactly(QUEUED);
        assertThat(callees("fixture/Driver#onlyReferenced(Lfixture/Box;)V")).containsExactly(REFERENCED);
    }

    @Test
    void theCoarseEdgesGrowWithTheFieldsPlusTheAccessesNotWithTheirProduct() {
        assertThat(coarseEdges)
                .as(
                        "one flow into and one out of each field of the object, and one per access, instead of one per"
                                + " access and field (%d)",
                        FIELDS * ACCESSES)
                .isPositive()
                .isLessThanOrEqualTo(2L * FIELDS + ACCESSES);
    }

    private static Set<String> callees(final String method) {
        final Set<String> callees = new HashSet<>();
        graph.getOrDefault(method, Map.of()).values().forEach(callees::addAll);
        return callees;
    }
}
