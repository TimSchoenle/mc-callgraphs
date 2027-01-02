package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code Unsafe} accesses inside the JDK's own {@code Unsafe} methods that only pass their object and offset on: Tai-e
 * with the module's own plugin list on a fixture compiled in the test, the JDK analysed. The access inside
 * {@code sun.misc.Unsafe#putObject} is modelled at the fixture's call, so a field offset store there reaches its field
 * only; a reflective call of {@code sun.misc.Unsafe#putObjectVolatile} is no modelled call, so the access inside that
 * method gets the coarse model; and objects still pass through a {@code ConcurrentHashMap}, whose table accesses use
 * element offsets.
 */
@SlowTest
class UnsafePassThroughGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.lang.reflect.Method;
            import java.util.concurrent.ConcurrentHashMap;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }
            final class Other implements Task { public void run() { } }
            final class Reflected implements Task { public void run() { } }
            final class Mapped implements Task { public void run() { } }
            final class Entered implements Task { public void run() { } }

            final class Box {
                static final long A;

                static {
                    try {
                        A = Driver.UNSAFE.objectFieldOffset(Box.class.getDeclaredField("a"));
                    } catch (NoSuchFieldException e) {
                        throw new IllegalStateException(e);
                    }
                }

                Task a;
                Task b;
            }

            final class Crate {
                Task c;
            }

            public final class Driver {
                static final Unsafe UNSAFE = Unsafe.getUnsafe();

                public static void main(String[] args) throws Exception {
                    run(args.length);
                    server();
                }

                static void run(long offset) throws Exception {
                    Box box = new Box();
                    box.b = new Other();
                    UNSAFE.putObject(box, Box.A, new Stored());
                    readA(box);
                    readB(box);
                    Crate crate = new Crate();
                    Method put = Unsafe.class.getMethod("putObjectVolatile", Object.class, long.class, Object.class);
                    put.invoke(UNSAFE, crate, offset, new Reflected());
                    readC(crate);
                    ConcurrentHashMap<String, Task> map = new ConcurrentHashMap<>();
                    map.put("key", new Mapped());
                    readMap(map);
                    Box entered = new Box();
                    UNSAFE.putOrderedObject(entered, Box.A, new Entered());
                    readEnteredB(entered);
                }

                static void readEnteredB(Box box) { box.b.run(); }

                static void readA(Box box) { box.a.run(); }

                static void readB(Box box) { box.b.run(); }

                static void readC(Crate crate) { crate.c.run(); }

                static void readMap(ConcurrentHashMap<String, Task> map) { map.get("key").run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String STORED = "fixture/Stored#run()V";
    private static final String OTHER = "fixture/Other#run()V";
    private static final String REFLECTED = "fixture/Reflected#run()V";
    private static final String MAPPED = "fixture/Mapped#run()V";

    /** A wrapper method of {@code sun.misc.Unsafe} that is an entry of the analysis, so that no caller models it. */
    private static final String ENTRY = "sun/misc/Unsafe#putOrderedObject(Ljava/lang/Object;JLjava/lang/Object;)V";

    @TempDir
    static Path root;

    private static Map<String, Map<Integer, Set<String>>> graph = Map.of();

    /** The plugin's pass-through diagnostics during the analysis, formatted. */
    private static final List<String> MESSAGES = new CopyOnWriteArrayList<>();

    @BeforeAll
    static void analyse() throws IOException {
        final Path out = root.resolve("graph");
        final Consumer<String> previous = VarHandlePlugin.divertDiagnostics(MESSAGES::add);
        // Every watched parameter's in-edges are logged at its first object.
        System.setProperty(VarHandlePlugin.WATCHED_LOG_SIZE_PROPERTY, "0");
        try {
            CallGraphRun.analyse(
                    out,
                    root.resolve("work"),
                    VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE),
                    List.of(),
                    "fixture.Driver",
                    List.of(ENTRY),
                    List.of(),
                    List.of(),
                    "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;"
                            + ObjectMethodsGraphTest.modulePlugins(),
                    "fixture/Driver#server()Lfixture/Driver$Server;",
                    List.of("client fixture", "format 1"));
        } finally {
            System.clearProperty(VarHandlePlugin.WATCHED_LOG_SIZE_PROPERTY);
            VarHandlePlugin.divertDiagnostics(previous);
        }
        graph = ObjectMethodsGraphTest.sites(out);
    }

    /** The reflective call of {@code putObjectVolatile} is logged once, with its caller, line and arguments relay. */
    @Test
    void anActivationLogsItsEdgeCallerLineAndArgumentsRelay() {
        assertThat(MESSAGES)
                .filteredOn(message -> message.startsWith("pass-through method <sun.misc.Unsafe: void"
                        + " putObjectVolatile(java.lang.Object,long,java.lang.Object)> activated"))
                .singleElement(InstanceOfAssertFactories.STRING)
                .matches("pass-through method \\S+ void putObjectVolatile\\S+ activated by"
                        + " pascal\\.taie\\.analysis\\.pta\\.plugin\\.reflection\\.ReflectiveCallEdge from"
                        + " <fixture\\.Driver: void run\\(long\\)> line \\d+, args relay 1 arrays of [1-9]\\d*"
                        + " element objects, \\d+ objects replayed");
    }

    /** The watched object parameter of {@code weakCompareAndSetReference} names its in-edges once. */
    @Test
    void aWatchedParameterLogsItsInEdgesOnce() {
        final String method =
                "<jdk.internal.misc.Unsafe: boolean weakCompareAndSetReference(java.lang.Object,long,java.lang.Object,"
                        + "java.lang.Object)>";
        assertThat(MESSAGES)
                .filteredOn(message -> message.startsWith("watched Unsafe parameter ") && message.contains(method))
                .singleElement(InstanceOfAssertFactories.STRING)
                .matches("watched Unsafe parameter \\S+ of \\S+ \\S+ \\S+ exceeded 0 objects \\(\\d+\\) after \\d+ s:"
                        + " [1-9]\\d* pointer flow in-edges");
        assertThat(MESSAGES)
                .filteredOn(message ->
                        message.startsWith("in-edge of watched Unsafe parameter ") && message.contains(method))
                .isNotEmpty()
                .anyMatch(message -> message.contains(": PARAMETER_PASSING from "));
    }

    /** The watched compared value (parameter 2) of the native {@code compareAndExchangeReference} is logged once. */
    @Test
    void theNativeComparedValueIsWatchedAtItsThirdParameter() {
        assertThat(MESSAGES)
                .filteredOn(message -> message.startsWith("watched Unsafe parameter ")
                        && message.contains("Object compareAndExchangeReference(java.lang.Object,long,"))
                .singleElement(InstanceOfAssertFactories.STRING)
                .startsWith("watched Unsafe parameter %param2 of ");
    }

    /** The finish line counts the activations by reflective and by other edges. */
    @Test
    void theFinishLineCountsActivationsByEdgeKind() {
        assertThat(MESSAGES)
                .filteredOn(message -> message.startsWith("Unsafe reference accesses: "))
                .singleElement(InstanceOfAssertFactories.STRING)
                .endsWith("pass-through activated: reflective 1 / other 0");
    }

    @Test
    void theAccessInsideAnUnsafeWrapperAddsNoFlowBeyondItsCallersFieldOffset() {
        assertThat(callees("fixture/Driver#readA(Lfixture/Box;)V")).containsExactly(STORED);
        assertThat(callees("fixture/Driver#readB(Lfixture/Box;)V")).containsExactly(OTHER);
    }

    @Test
    void aWrapperReachedByReflectionModelsTheAccessInsideCoarsely() {
        assertThat(callees("fixture/Driver#readC(Lfixture/Crate;)V")).contains(REFLECTED);
    }

    /**
     * {@code putOrderedObject} is an entry, so the access inside it is coarse on every object its parameter holds: the
     * object the fixture's field offset store passes reaches the box's other field too.
     */
    @Test
    void aWrapperThatIsAnEntryModelsTheAccessInsideCoarsely() {
        assertThat(callees("fixture/Driver#readEnteredB(Lfixture/Box;)V")).contains("fixture/Entered#run()V");
    }

    @Test
    void objectsStillPassThroughAConcurrentHashMap() {
        assertThat(callees("fixture/Driver#readMap(Ljava/util/concurrent/ConcurrentHashMap;)V"))
                .contains(MAPPED);
    }

    private static Set<String> callees(final String method) {
        final Set<String> callees = new HashSet<>();
        graph.getOrDefault(method, Map.of()).values().forEach(callees::addAll);
        return callees;
    }
}
