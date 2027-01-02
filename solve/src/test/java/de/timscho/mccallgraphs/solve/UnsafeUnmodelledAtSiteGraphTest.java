package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Option {@code unsafe-unmodelled-at-site} of {@link VarHandlePlugin}: a reflective call edge, or a plain call edge
 * from a site the plugin does not model, into a pass-through method of {@code Unsafe} or of the JDK's updater is
 * modelled as a coarse access at that call site in the edge's caller context, instead of turning the accesses inside
 * the method coarse on every object its parameters hold in every context. The fixture analysed without and with the
 * option (context insensitive), with the option and {@code unsafe-updater-fields}, and without and with the option
 * under receiver contexts for the one fixture class that passes an arguments array on ({@code cs:1-scopeHybrid}); the
 * JDK analysed. Without the option the objects every other caller passes to the method (a direct, modelled call among
 * them) get the reflective call's stored value, and the method's loads flow out to every caller; with it only the
 * objects of the site's own arguments do, and its loads flow to that site's result only.
 */
@SlowTest
class UnsafeUnmodelledAtSiteGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.lang.reflect.Method;
            import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Direct implements Task { public void run() { } }
            final class Reflected implements Task { public void run() { } }
            final class Held implements Task { public void run() { } }
            final class Kept implements Task { public void run() { } }
            final class Late implements Task { public void run() { } }
            final class Entered implements Task { public void run() { } }
            final class One implements Task { public void run() { } }
            final class Two implements Task { public void run() { } }
            final class Stored implements Task { public void run() { } }
            final class Other implements Task { public void run() { } }
            final class Loose implements Task { public void run() { } }
            final class Plain implements Task { public void run() { } }
            final class Volatile implements Task { public void run() { } }

            final class Alpha {
                static final long F;

                static {
                    try {
                        F = Driver.UNSAFE.objectFieldOffset(Alpha.class.getDeclaredField("f"));
                    } catch (NoSuchFieldException e) {
                        throw new IllegalStateException(e);
                    }
                }

                Task f;
            }

            final class Beta {
                Task g;
            }

            final class Gamma {
                Task h = new Held();
            }

            final class Delta {
                static final long K;

                static {
                    try {
                        K = Driver.UNSAFE.objectFieldOffset(Delta.class.getDeclaredField("k"));
                    } catch (NoSuchFieldException e) {
                        throw new IllegalStateException(e);
                    }
                }

                Task k = new Kept();
            }

            final class Epsilon {
                Object late;
            }

            final class Crate {
                Task c;
            }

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

            final class Slot {
                Task t;
            }

            final class Pail {
                volatile Task p;
                volatile Task q = new Other();
            }

            final class Bin {
                volatile Task v = new Volatile();
                Task plain = new Plain();
            }

            final class Putter {
                void putVia(Object[] arguments) throws Exception {
                    Driver.PUT.invoke(Driver.UNSAFE, arguments);
                }
            }

            public final class Driver {
                static final Unsafe UNSAFE = Unsafe.getUnsafe();
                static final AtomicReferenceFieldUpdater<Pail, Task> P =
                        AtomicReferenceFieldUpdater.newUpdater(Pail.class, Task.class, "p");
                static AtomicReferenceFieldUpdater<Bin, Task> loose =
                        AtomicReferenceFieldUpdater.newUpdater(Bin.class, Task.class, "v");
                static final Method PUT;
                static final Method GET;

                static {
                    try {
                        PUT = Unsafe.class.getMethod("putObject", Object.class, long.class, Object.class);
                        GET = Unsafe.class.getMethod("getObject", Object.class, long.class);
                    } catch (NoSuchMethodException e) {
                        throw new IllegalStateException(e);
                    }
                }

                public static void main(String[] args) throws Exception {
                    run(args.length);
                    server();
                }

                static void run(long offset) throws Exception {
                    Alpha alpha = new Alpha();
                    UNSAFE.putObject(alpha, Alpha.F, new Direct());
                    readF(alpha);
                    Beta beta = new Beta();
                    PUT.invoke(UNSAFE, beta, offset, new Reflected());
                    readG(beta);

                    gotReflected(GET.invoke(UNSAFE, new Gamma(), offset));
                    gotDirect(UNSAFE.getObject(new Delta(), Delta.K));

                    Crate crate = new Crate();
                    Epsilon epsilon = new Epsilon();
                    epsilon.late = new Object[] {crate, offset, new Late()};
                    Object late = GET.invoke(UNSAFE, epsilon, offset);
                    PUT.invoke(UNSAFE, (Object[]) late);
                    readC(crate);

                    Box entered = new Box();
                    UNSAFE.putOrderedObject(entered, Box.A, new Entered());
                    readEnteredB(entered);

                    Slot one = new Slot();
                    new Putter().putVia(new Object[] {one, offset, new One()});
                    readOne(one);
                    Slot two = new Slot();
                    new Putter().putVia(new Object[] {two, offset, new Two()});
                    readTwo(two);

                    Pail pail = new Pail();
                    P.compareAndSet(pail, null, new Stored());
                    readQ(pail);
                    Bin bin = new Bin();
                    loose.compareAndSet(bin, null, new Loose());
                    readV(bin);
                    readPlain(bin);
                }

                static void readF(Alpha alpha) { alpha.f.run(); }

                static void readG(Beta beta) { beta.g.run(); }

                static void gotReflected(Object value) { ((Task) value).run(); }

                static void gotDirect(Object value) { ((Task) value).run(); }

                static void readC(Crate crate) { crate.c.run(); }

                static void readEnteredB(Box box) { box.b.run(); }

                static void readOne(Slot slot) { slot.t.run(); }

                static void readTwo(Slot slot) { slot.t.run(); }

                static void readQ(Pail pail) { pail.q.run(); }

                static void readV(Bin bin) { bin.v.run(); }

                static void readPlain(Bin bin) { bin.plain.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String CI = "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;";

    private static final String OBJ =
            "cs:1-scopeHybrid;implicit-entries:false;only-app:false;handle-invokedynamic:false;";

    /** The fingerprint scope of the context runs: the fixture class whose instance method makes the reflective call. */
    private static final List<String> PUTTER_SCOPE = List.of("fixture/Putter");

    private static final String RULE = "unsafe-unmodelled-at-site:true;";

    private static final String UPDATER_RULE = "unsafe-updater-fields:true;";

    /** A wrapper method of {@code sun.misc.Unsafe} that is an entry of the analysis, so that no caller models it. */
    private static final String ENTRY = "sun/misc/Unsafe#putOrderedObject(Ljava/lang/Object;JLjava/lang/Object;)V";

    private static final String DIRECT = "fixture/Direct#run()V";
    private static final String REFLECTED = "fixture/Reflected#run()V";
    private static final String HELD = "fixture/Held#run()V";
    private static final String KEPT = "fixture/Kept#run()V";
    private static final String LATE = "fixture/Late#run()V";
    private static final String ENTERED = "fixture/Entered#run()V";
    private static final String ONE = "fixture/One#run()V";
    private static final String TWO = "fixture/Two#run()V";
    private static final String OTHER = "fixture/Other#run()V";
    private static final String LOOSE = "fixture/Loose#run()V";
    private static final String PLAIN = "fixture/Plain#run()V";
    private static final String VOLATILE = "fixture/Volatile#run()V";

    private static final String PUT_OBJECT =
            "<sun.misc.Unsafe: void putObject(java.lang.Object,long,java.lang.Object)>";

    @TempDir
    static Path root;

    private static Map<String, Map<Integer, Set<String>>> offCi = Map.of();
    private static Map<String, Map<Integer, Set<String>>> onCi = Map.of();
    private static Map<String, Map<Integer, Set<String>>> onUpdaterCi = Map.of();
    private static Map<String, Map<Integer, Set<String>>> offObj = Map.of();
    private static Map<String, Map<Integer, Set<String>>> onObj = Map.of();
    private static final List<String> diagnosticsOff = new CopyOnWriteArrayList<>();
    private static final List<String> diagnosticsOn = new CopyOnWriteArrayList<>();

    @BeforeAll
    static void analyse() throws IOException {
        final Path jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        final Consumer<String> previous = VarHandlePlugin.divertDiagnostics(diagnosticsOff::add);
        try {
            offCi = ObjectMethodsGraphTest.sites(run(jar, "off-ci", CI, List.of()));
            VarHandlePlugin.divertDiagnostics(diagnosticsOn::add);
            onCi = ObjectMethodsGraphTest.sites(run(jar, "on-ci", CI + RULE, List.of()));
            VarHandlePlugin.divertDiagnostics(line -> {});
            onUpdaterCi = ObjectMethodsGraphTest.sites(run(jar, "on-updater-ci", CI + RULE + UPDATER_RULE, List.of()));
            offObj = projected(run(jar, "off-obj", OBJ, PUTTER_SCOPE));
            onObj = projected(run(jar, "on-obj", OBJ + RULE, PUTTER_SCOPE));
        } finally {
            VarHandlePlugin.divertDiagnostics(previous);
        }
    }

    private static Path run(final Path jar, final String name, final String options, final List<String> scopes)
            throws IOException {
        final Path out = root.resolve(name);
        CallGraphRun.analyse(
                out,
                root.resolve("work-" + name),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(ENTRY),
                List.of(),
                scopes,
                options + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        return out;
    }

    /** Without the option the reflective store reaches the object of the direct, modelled call too (the replay). */
    @Test
    void withoutTheOptionAReflectiveStoreReachesTheObjectsOfOtherCallers() {
        assertThat(callees(offCi, "readF(Lfixture/Alpha;)V")).contains(DIRECT, REFLECTED);
        assertThat(callees(offCi, "readG(Lfixture/Beta;)V")).contains(REFLECTED);
    }

    /** {@code putObject} through {@code Method#invoke} reaches the fields of its own argument B, not those of A. */
    @Test
    void aReflectiveStoreReachesTheFieldsOfItsOwnArgumentOnly() {
        assertThat(callees(onCi, "readF(Lfixture/Alpha;)V")).containsExactly(DIRECT);
        assertThat(callees(onCi, "readG(Lfixture/Beta;)V")).containsExactly(REFLECTED);
    }

    /** Without the option the method's loads flow out to every caller's result, the direct call's included. */
    @Test
    void withoutTheOptionALoadFlowsToEveryCaller() {
        assertThat(callees(offCi, "gotReflected(Ljava/lang/Object;)V")).contains(HELD, KEPT);
        assertThat(callees(offCi, "gotDirect(Ljava/lang/Object;)V")).contains(KEPT, HELD);
    }

    /** {@code getObject} through {@code Method#invoke} returns the fields of its own argument only, to its own site. */
    @Test
    void aReflectiveLoadHoldsTheFieldsOfItsOwnArgumentOnly() {
        assertThat(callees(onCi, "gotReflected(Ljava/lang/Object;)V")).containsExactly(HELD);
        assertThat(callees(onCi, "gotDirect(Ljava/lang/Object;)V")).containsExactly(KEPT);
    }

    /** An arguments array that reaches the site only after its edge (loaded by another reflective load) is applied. */
    @Test
    void anArgumentsArrayArrivingAfterTheEdgeIsApplied() {
        assertThat(callees(onCi, "readC(Lfixture/Crate;)V")).contains(LATE);
        assertThat(callees(offCi, "readC(Lfixture/Crate;)V")).contains(LATE);
    }

    /** A pass-through method that is an entry is still turned coarse on every object its parameter holds. */
    @Test
    void anEntryStillActivates() {
        assertThat(callees(onCi, "readEnteredB(Lfixture/Box;)V")).contains(ENTERED);
    }

    /** With the option the reflective edges are modelled at their sites and activate nothing; without it they do. */
    @Test
    void theOptionModelsTheEdgeAtItsSiteInsteadOfActivating() {
        assertThat(diagnosticsOff)
                .anyMatch(line -> line.startsWith("pass-through method " + PUT_OBJECT + " activated by "));
        assertThat(diagnosticsOn)
                .noneMatch(line -> line.startsWith("pass-through method " + PUT_OBJECT + " activated"));
        assertThat(diagnosticsOn)
                .anyMatch(line -> line.startsWith("pass-through method " + PUT_OBJECT + " modelled at its call site by"
                        + " pascal.taie.analysis.pta.plugin.reflection.ReflectiveCallEdge from <fixture.Driver: void"
                        + " run(long)> line "));
    }

    /** Under receiver contexts the site model of one caller context gets the elements of that context's array only. */
    @Test
    void theSiteModelStaysInTheCallersContext() {
        assertThat(callees(offObj, "readOne(Lfixture/Slot;)V")).contains(ONE, TWO);
        assertThat(callees(onObj, "readOne(Lfixture/Slot;)V")).containsExactly(ONE);
        assertThat(callees(onObj, "readTwo(Lfixture/Slot;)V")).containsExactly(TWO);
    }

    /**
     * A call of an updater the analysis does not name is an unmodelled plain edge: without the option the access inside
     * the JDK's updater reaches the object of the named call too; with it only its own argument.
     */
    @Test
    void anUnnamedUpdaterCallIsModelledAtItsSite() {
        assertThat(callees(offCi, "readQ(Lfixture/Pail;)V")).contains(OTHER, LOOSE);
        assertThat(callees(onCi, "readQ(Lfixture/Pail;)V")).containsExactly(OTHER);
        assertThat(callees(onCi, "readV(Lfixture/Bin;)V")).containsExactlyInAnyOrder(VOLATILE, LOOSE);
        assertThat(callees(onCi, "readPlain(Lfixture/Bin;)V")).containsExactlyInAnyOrder(PLAIN, LOOSE);
    }

    /** With {@code unsafe-updater-fields} an updater access modelled at its site keeps the volatile-field narrowing. */
    @Test
    void anUpdaterSiteModelKeepsTheVolatileFieldNarrowing() {
        assertThat(callees(onUpdaterCi, "readV(Lfixture/Bin;)V")).containsExactlyInAnyOrder(VOLATILE, LOOSE);
        assertThat(callees(onUpdaterCi, "readPlain(Lfixture/Bin;)V")).containsExactly(PLAIN);
        assertThat(callees(onUpdaterCi, "readQ(Lfixture/Pail;)V")).containsExactly(OTHER);
    }

    @Test
    void theOptionIsTakenOutOfTheAnalysisOptions() {
        assertThat(CallGraphRun.taieOptions("cs:ci;unsafe-unmodelled-at-site:true"))
                .isEqualTo("cs:ci");
        assertThat(CallGraphRun.unsafeRulesOption("cs:ci;unsafe-unmodelled-at-site:true"))
                .containsExactly(CallGraphRun.UNSAFE_UNMODELLED_AT_SITE_OPTION);
    }

    /**
     * The callees of each caller of a graph with contexts, every context projected away, all under site 0 (the
     * fixture's checks read a caller's callees over all its sites).
     */
    private static Map<String, Map<Integer, Set<String>>> projected(final Path out) throws IOException {
        final SolvedCalls calls = SolvedCalls.read(out, List.of("client fixture", "format 1"));
        final Map<String, Map<Integer, Set<String>>> graph = new HashMap<>();
        calls.reachedClient().forEach(caller -> graph.put(caller, Map.of(0, calls.callees(caller))));
        return graph;
    }

    /** The {@code run} methods of the fixture a method of the driver calls. */
    private static Set<String> callees(final Map<String, Map<Integer, Set<String>>> graph, final String method) {
        final Set<String> callees = new HashSet<>();
        graph.getOrDefault("fixture/Driver#" + method, Map.of()).values().forEach(callees::addAll);
        callees.removeIf(callee -> !(callee.startsWith("fixture/") && callee.endsWith("#run()V")));
        return callees;
    }
}
