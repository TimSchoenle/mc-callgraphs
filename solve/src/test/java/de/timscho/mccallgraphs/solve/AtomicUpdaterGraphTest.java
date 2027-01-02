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

/**
 * The accesses of {@code AtomicReferenceFieldUpdater}s: Tai-e with the module's own plugin list on a fixture compiled in
 * the test, the JDK analysed. A call on an updater held by a static final field of {@code newUpdater} with constants
 * moves objects into and out of the named field only, and the {@code Unsafe} access inside the JDK's updater adds
 * nothing; a call on an updater in a non-final field, and a reflective call of an updater method, leave the access
 * inside the JDK's updater method coarse (its objects reach every field of the object).
 */
@SlowTest
class AtomicUpdaterGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.lang.reflect.Method;
            import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }
            final class Other implements Task { public void run() { } }
            final class Swapped implements Task { public void run() { } }
            final class Loose implements Task { public void run() { } }
            final class Kept implements Task { public void run() { } }
            final class Reflected implements Task { public void run() { } }

            final class Box {
                volatile Task a;
                volatile Task b;
            }

            final class Crate {
                volatile Task c;
                volatile Task d;
            }

            final class Pail {
                volatile Task p;
                volatile Task q;
            }

            public final class Driver {
                static final AtomicReferenceFieldUpdater<Box, Task> A =
                        AtomicReferenceFieldUpdater.newUpdater(Box.class, Task.class, "a");
                static AtomicReferenceFieldUpdater<Crate, Task> loose =
                        AtomicReferenceFieldUpdater.newUpdater(Crate.class, Task.class, "c");
                static final AtomicReferenceFieldUpdater<Pail, Task> P =
                        AtomicReferenceFieldUpdater.newUpdater(Pail.class, Task.class, "p");

                public static void main(String[] args) throws Exception {
                    run();
                    server();
                }

                static void run() throws Exception {
                    Box box = new Box();
                    box.b = new Other();
                    A.set(box, new Stored());
                    readA(box);
                    readB(box);
                    loadA(box);
                    swapA(box);
                    Crate crate = new Crate();
                    crate.d = new Kept();
                    loose.compareAndSet(crate, null, new Loose());
                    readD(crate);
                    Pail pail = new Pail();
                    Method lazySet = AtomicReferenceFieldUpdater.class.getMethod("lazySet", Object.class, Object.class);
                    lazySet.invoke(P, pail, new Reflected());
                    readP(pail);
                    readQ(pail);
                }

                static void readA(Box box) { box.a.run(); }

                static void readB(Box box) { box.b.run(); }

                static void loadA(Box box) { A.get(box).run(); }

                static void swapA(Box box) { A.getAndSet(box, new Swapped()).run(); }

                static void readD(Crate crate) { crate.d.run(); }

                static void readP(Pail pail) { pail.p.run(); }

                static void readQ(Pail pail) { pail.q.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String STORED = "fixture/Stored#run()V";
    private static final String OTHER = "fixture/Other#run()V";
    private static final String SWAPPED = "fixture/Swapped#run()V";
    private static final String LOOSE = "fixture/Loose#run()V";
    private static final String KEPT = "fixture/Kept#run()V";
    private static final String REFLECTED = "fixture/Reflected#run()V";

    @TempDir
    static Path root;

    private static Map<String, Map<Integer, Set<String>>> graph = Map.of();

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
                "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;"
                        + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        graph = ObjectMethodsGraphTest.sites(out);
    }

    @Test
    void aNamedUpdaterStoresIntoItsFieldOnly() {
        assertThat(callees("fixture/Driver#readA(Lfixture/Box;)V")).containsExactlyInAnyOrder(STORED, SWAPPED);
        assertThat(callees("fixture/Driver#readB(Lfixture/Box;)V")).containsExactly(OTHER);
    }

    @Test
    void aNamedUpdaterLoadsItsFieldOnly() {
        assertThat(callees("fixture/Driver#loadA(Lfixture/Box;)V")).containsExactlyInAnyOrder(STORED, SWAPPED);
        assertThat(callees("fixture/Driver#swapA(Lfixture/Box;)V")).containsExactlyInAnyOrder(STORED, SWAPPED);
    }

    @Test
    void anUpdaterInANonFinalFieldStaysCoarse() {
        assertThat(callees("fixture/Driver#readD(Lfixture/Crate;)V")).containsExactlyInAnyOrder(KEPT, LOOSE);
    }

    @Test
    void anUpdaterMethodReachedByReflectionModelsTheAccessInsideCoarsely() {
        assertThat(callees("fixture/Driver#readP(Lfixture/Pail;)V")).containsExactly(REFLECTED);
        assertThat(callees("fixture/Driver#readQ(Lfixture/Pail;)V")).containsExactly(REFLECTED);
    }

    /** The {@code run} methods of the fixture a method calls. */
    private static Set<String> callees(final String method) {
        final Set<String> callees = new HashSet<>();
        graph.getOrDefault(method, Map.of()).values().forEach(callees::addAll);
        callees.removeIf(callee -> !(callee.startsWith("fixture/") && callee.endsWith("#run()V")));
        return callees;
    }
}
