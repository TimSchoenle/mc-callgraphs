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
import pascal.taie.analysis.pta.plugin.reflection.UnresolvedReflection;
import pascal.taie.ir.stmt.Invoke;

/**
 * {@code Unsafe.allocateInstance} gives an object of its class, without a constructor: Tai-e with the module's own
 * plugin list and the client profile's reflection options on a fixture compiled in the test, the JDK analysed. The
 * object of a call of {@code sun.misc.Unsafe}, of {@code jdk.internal.misc.Unsafe} and of a reflective call of the
 * {@code sun.misc} method (whose body calls the internal one) reaches the calls on it.
 */
@SlowTest
class UnsafeAllocateInstanceGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.lang.reflect.Field;
            import java.lang.reflect.Method;

            interface Task { void run(); }
            final class Misc implements Task { public void run() { } }
            final class Internal implements Task { public void run() { } }
            final class Reflected implements Task { public void run() { } }

            public final class Driver {
                public static void main(String[] args) throws Throwable {
                    Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
                    field.setAccessible(true);
                    sun.misc.Unsafe misc = (sun.misc.Unsafe) field.get(null);
                    runMisc((Task) misc.allocateInstance(Misc.class));
                    runInternal((Task) jdk.internal.misc.Unsafe.getUnsafe().allocateInstance(Internal.class));
                    Method allocate = sun.misc.Unsafe.class.getMethod("allocateInstance", Class.class);
                    runReflected((Task) allocate.invoke(misc, Reflected.class));
                    server();
                }

                static void runMisc(Task task) { task.run(); }

                static void runInternal(Task task) { task.run(); }

                static void runReflected(Task task) { task.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    @TempDir
    static Path root;

    private static Map<String, Map<Integer, Set<String>>> graph = Map.of();
    private static Set<Invoke> unresolved = Set.of();

    @BeforeAll
    static void analyse() throws IOException {
        final Path out = root.resolve("graph");
        CallGraphRun.analyse(
                out,
                root.resolve("work"),
                VarHandleGraphTest.compile(
                        root.resolve("fixture"),
                        "fixture",
                        FIXTURE,
                        "--add-exports",
                        "java.base/jdk.internal.misc=ALL-UNNAMED"),
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                EncapsulatedAccessorGraphTest.OPTIONS + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        graph = ObjectMethodsGraphTest.sites(out);
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        unresolved = Set.copyOf(result.<Set<Invoke>>getResult(UnresolvedReflection.KEY));
    }

    @Test
    void theObjectOfEitherUnsafeReachesTheCallsOnIt() {
        assertThat(callees("fixture/Driver#runMisc(Lfixture/Task;)V")).contains("fixture/Misc#run()V");
        assertThat(callees("fixture/Driver#runInternal(Lfixture/Task;)V")).contains("fixture/Internal#run()V");
    }

    @Test
    void aReflectiveCallGetsTheObjectThroughTheBodyAndIsReported() {
        assertThat(callees("fixture/Driver#runReflected(Lfixture/Task;)V")).contains("fixture/Reflected#run()V");
        assertThat(unresolved)
                .as("the reflective call of a modelled method")
                .anyMatch(
                        site -> site.getContainer().toString().equals("<fixture.Driver: void main(java.lang.String[])>")
                                && site.getMethodRef().getName().equals("invoke"));
    }

    /** The targets of every call site of a method. */
    private static Set<String> callees(final String method) {
        final Set<String> callees = new HashSet<>();
        graph.getOrDefault(method, Map.of()).values().forEach(callees::addAll);
        return callees;
    }
}
