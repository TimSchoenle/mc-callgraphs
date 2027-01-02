package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.SolvedFormat.Family;
import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pascal.taie.analysis.pta.core.solver.CycleGroupsProbe;

/**
 * The Tai-e fork's option {@code pfg-cycle-collapse} gives the same solved result as without it under the module's
 * plugins : a fixture whose plugin-watched variables lie on cycles of plain copies through static
 * fields, analysed with the collapse off and on under three option sets, the fork options of an early full run
 * ({@code run12}), those without {@code call-hubs} ({@code nohubs}), and the collapse's own needs with the dump only
 * ({@code minimal}).
 *
 * <p>The watched variables: the array and the value of a {@link SerializationHooksPlugin} store watch
 * ({@code store()}), the base of a {@link StackWalkModel} walker ({@code walk()}), and the container and the value of a
 * {@code sun.misc.Unsafe} access of {@link VarHandlePlugin} under {@code unsafe-sun-misc-offsets},
 * {@code unsafe-compare-loads} and {@code unsafe-array-elements} ({@code unsafeStore()}, {@code unsafeArray()}). The
 * store watch's array and value lie in two different groups: a store is watched only if its value is typed
 * {@code Object} or an interface and its array is an array of those, and a group is a cycle of edges that are
 * {@code Identity} or the filter of {@code Object}, which in javac's output only lead from a type to itself or a wider
 * one, so all members of a group share one declared type; the way from an {@code Object} back to an {@code Object[]}
 * is a cast, whose filter cuts the cycle.
 *
 * <p>Compared: every file of the call graph directory but {@code key.txt}, and every family of the solved export byte
 * for byte except three whose byte order follows the solve order ({@code edges.bin}: the order of the synthetic call
 * ids among calls of one container, line and text; {@code synthetic.bin}: that order and the synthetic variable ids;
 * {@code header.bin}: their digests). Those are compared decoded, as multisets of order-free lines: each call site of
 * each context method with its receiver set and its sorted callees, a synthetic call named by its full entry with its
 * synthetic variables by type; and each synthetic call alone.
 */
@SlowTest
class CycleCollapseExportTest {

    static final String FIXTURE = """
            package fixture;

            import java.util.stream.Stream;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            interface Tagged { }

            final class Plain implements Task { public void run() { Marks.plain(); } }

            final class Other implements Task { public void run() { Marks.other(); } }

            final class Box {
                Task held = new Other();
            }

            final class Marks {
                static void tagged() { }
                static void plain() { }
                static void other() { }
                static void walked() { }
                static void same() { }
            }

            public final class Driver {
                static Object[] a0, a1, a2;
                static Object v0, v1, v2;
                static StackWalker w0, w1, w2;
                static Object c0, c1, c2;
                static Object u0, u1, u2;
                static Object[] e0, e1, e2;
                static Unsafe unsafe;
                static long offset;

                public static void main(String[] args) {
                    a0 = new Tagged[1];
                    v0 = (Runnable & Tagged) () -> Marks.tagged();
                    w0 = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
                    c0 = new Box();
                    u0 = new Plain();
                    e0 = new Task[1];
                    for (int i = 0; i < args.length; i++) {
                        rotate();
                    }
                    store();
                    walk();
                    unsafeStore();
                    unsafeArray();
                    server();
                }

                static void rotate() {
                    a0 = a1; a1 = a2; a2 = a0;
                    v0 = v1; v1 = v2; v2 = v0;
                    w0 = w1; w1 = w2; w2 = w0;
                    c0 = c1; c1 = c2; c2 = c0;
                    u0 = u1; u1 = u2; u2 = u0;
                    e0 = e1; e1 = e2; e2 = e0;
                }

                static void store() {
                    Object[] array = a0;
                    Object value = v0;
                    array[0] = value;
                    a1 = array;
                    v1 = value;
                    Object[] seen = a2;
                    ((Runnable) seen[0]).run();
                }

                static void walk() {
                    StackWalker walker = w0;
                    walker.walk(Driver::function);
                    w1 = walker;
                }

                static Object function(Stream<StackWalker.StackFrame> frames) {
                    Marks.walked();
                    return frames.findFirst().orElse(null);
                }

                static void unsafeStore() {
                    Object container = c0;
                    Object value = u0;
                    unsafe.putObject(container, offset, value);
                    if (unsafe.getObject(container, offset) == value) {
                        Marks.same();
                    }
                    ((Task) unsafe.getObject(container, offset)).run();
                    c1 = container;
                    u1 = value;
                }

                static void unsafeArray() {
                    Object[] elements = e0;
                    Object value = u0;
                    unsafe.putObject(elements, offset, value);
                    ((Task) unsafe.getObject(elements, offset)).run();
                    e1 = elements;
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * The fork options of an early full run (it has no
     * {@code reflection-encapsulated-fields}), with the probe before the dump.
     */
    static final String RUN12 = "cs:1-scopeHybrid;implicit-entries:true;only-app:false;handle-invokedynamic:false;"
            + "call-edge-chunks:true;lambda-shared-slot-ranges:true;word-merges:true;pending-merge-memo:true;"
            + "tag-code-bits:true;cast-operand-filter:true;call-site-pages:true;reflection-logging-access:true;"
            + "reflection-relay-targets:true;reflection-trampoline-bounce:true;lambda-new-heap-context:selector;"
            + "unsafe-compare-loads:true;unsafe-array-elements:true;unsafe-sun-misc-offsets:true;"
            + "lambda-site-sources:true;pfg-transfer-union:true;initialize-default-superinterfaces:true;"
            + "lambda-shared-captured-passes:true;lambda-own-args-direct:true;reflection-inference:string-constant;"
            + "reflection-box-arguments:true;reflection-exact-params:true;reflection-tested-constructors:true;"
            + "reflection-empty-arrays:true;reflection-members:true;reflection-members-unify:true;"
            + "collect-throw-results:false;log-statistics:false;release-solver-state:true;share-points-to-sets:true;"
            + "call-hubs:true;lambda-shared-edges:true;lambda-skip-repeated-call:true;"
            + "lambda-shared-receiver-groups:true;lambda-deterministic-order:true;pack-cold-deltas:65536;"
            + "release-pointer-flow-graph:true;progress-interval:60;"
            + "plugins:[de.timscho.mccallgraphs.solve.CallGraphEntries,"
            + "de.timscho.mccallgraphs.solve.ObjectMethodsPlugin,"
            + "de.timscho.mccallgraphs.solve.VarHandlePlugin,"
            + "de.timscho.mccallgraphs.solve.NoServerPlugin,"
            + "de.timscho.mccallgraphs.solve.UpcallPlugin,"
            + "de.timscho.mccallgraphs.solve.SerializationHooksPlugin,"
            + "pascal.taie.analysis.pta.core.solver.CycleGroupsProbe,"
            + "de.timscho.mccallgraphs.solve.CallGraphDump]";

    /** The collapse's own needs, the probe and the dump. */
    private static final String MINIMAL = "cs:1-scopeHybrid;implicit-entries:true;only-app:false;"
            + "handle-invokedynamic:false;reflection-inference:string-constant;pfg-transfer-union:true;"
            + "share-points-to-sets:true;"
            + "plugins:[pascal.taie.analysis.pta.core.solver.CycleGroupsProbe,"
            + "de.timscho.mccallgraphs.solve.CallGraphDump]";

    private static final Map<String, String> VARIANTS = Map.of(
            "run12", RUN12,
            "nohubs", RUN12.replace("call-hubs:true;", "call-hubs:false;"),
            "minimal", MINIMAL);

    /** The families compared decoded, as their byte order follows the solve order. */
    private static final Set<Family> DECODED = EnumSet.of(Family.EDGES, Family.SYNTHETIC, Family.HEADER);

    /** The watched variables, each as the end of its pointer's text, by fixture method. */
    private static final List<String> WATCHED = List.of(
            ":<fixture.Driver: void store()>/array",
            ":<fixture.Driver: void store()>/value",
            ":<fixture.Driver: void walk()>/walker",
            ":<fixture.Driver: void unsafeStore()>/container",
            ":<fixture.Driver: void unsafeStore()>/value",
            ":<fixture.Driver: void unsafeArray()>/elements");

    static final List<String> KEY = List.of("client fixture", "format 1");

    @TempDir
    static Path root;

    /** The groups of each variant's run with the collapse on. */
    private static final Map<String, List<List<String>>> GROUPS = new HashMap<>();

    /** The groups of each variant's run with the collapse off. */
    private static final Map<String, List<List<String>>> GROUPS_OFF = new HashMap<>();

    @BeforeAll
    static void analyse() throws IOException {
        final Path jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        for (final String variant : List.of("run12", "nohubs", "minimal")) {
            final String options = Objects.requireNonNull(VARIANTS.get(variant), variant);
            GROUPS_OFF.put(variant, run(root, jar, variant + "-off", options, false));
            GROUPS.put(variant, run(root, jar, variant + "-on", options, true));
        }
    }

    /** Runs the fixture jar under the options with the collapse on or off; returns the probe's groups. */
    static List<List<String>> run(
            final Path directory, final Path jar, final String name, final String options, final boolean collapse)
            throws IOException {
        CycleGroupsProbe.clear();
        CallGraphRun.analyse(
                directory.resolve(name),
                directory.resolve(name + "-work"),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of("fixture/"),
                options.replace("plugins:[", "pfg-cycle-collapse:" + collapse + ";plugins:["),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                KEY);
        return CycleGroupsProbe.lastGroups();
    }

    /** Groups form with the collapse on and none without it. */
    @ParameterizedTest
    @ValueSource(strings = {"run12", "nohubs", "minimal"})
    void groupsFormOnlyWithTheCollapse(final String variant) {
        assertThat(GROUPS.get(variant)).as("groups with the collapse").isNotEmpty();
        assertThat(GROUPS_OFF.get(variant)).as("groups without the collapse").isEmpty();
    }

    /** Each watched variable is a member of a group; the store watch's array and value of different ones. */
    @ParameterizedTest
    @ValueSource(strings = {"run12", "nohubs", "minimal"})
    void theWatchedVariablesAreGroupMembers(final String variant) {
        final List<List<String>> groups = Objects.requireNonNull(GROUPS.get(variant), variant);
        final List<Integer> holders = new ArrayList<>();
        for (final String watched : WATCHED) {
            int holder = -1;
            for (int group = 0; group < groups.size(); group++) {
                if (groups.get(group).stream().anyMatch(member -> member.endsWith(watched))) {
                    assertThat(holder).as("one group holds " + watched).isEqualTo(-1);
                    holder = group;
                }
            }
            assertThat(holder).as("the group of " + watched).isNotNegative();
            holders.add(holder);
        }
        assertThat(holders.get(0)).as("the store watch's array and value").isNotEqualTo(holders.get(1));
    }

    /** The call graph directories are byte-identical but for their key. */
    @ParameterizedTest
    @ValueSource(strings = {"run12", "nohubs", "minimal"})
    void theCallGraphsAreByteIdentical(final String variant) throws IOException {
        final Path off = root.resolve(variant + "-off");
        final Path on = root.resolve(variant + "-on");
        assertThat(files(on)).isEqualTo(files(off));
        for (final String file : files(off)) {
            if (!file.equals("key.txt")) {
                assertThat(Files.readAllBytes(on.resolve(file)))
                        .as(variant + " " + file)
                        .isEqualTo(Files.readAllBytes(off.resolve(file)));
            }
        }
    }

    /** Every export family whose byte order is the solve's own is byte-identical; the others read back alike. */
    @ParameterizedTest
    @ValueSource(strings = {"run12", "nohubs", "minimal"})
    void theOrderFreeFamiliesAreByteIdentical(final String variant) throws IOException {
        final Path off = SolvedExports.of(root.resolve(variant + "-off"));
        final Path on = SolvedExports.of(root.resolve(variant + "-on"));
        assertThat(files(on)).isEqualTo(files(off));
        for (final Family family : Family.values()) {
            if (!DECODED.contains(family)) {
                assertThat(Files.readAllBytes(on.resolve(family.file())))
                        .as(variant + " " + family.file())
                        .isEqualTo(Files.readAllBytes(off.resolve(family.file())));
            }
        }
        SolvedExports.assertReadsBack(root.resolve(variant + "-off"), KEY);
        SolvedExports.assertReadsBack(root.resolve(variant + "-on"), KEY);
    }

    /** The call sites with their receivers and callees, and the synthetic calls, are equal as multisets. */
    @ParameterizedTest
    @ValueSource(strings = {"run12", "nohubs", "minimal"})
    void theCallSitesAndSyntheticCallsAreEqual(final String variant) throws IOException {
        final SolvedGraph off = SolvedGraphFile.read(SolvedExports.of(root.resolve(variant + "-off")), KEY);
        final SolvedGraph on = SolvedGraphFile.read(SolvedExports.of(root.resolve(variant + "-on")), KEY);
        final List<String> offSites = sites(off);
        assertThat(offSites).as("call sites").isNotEmpty();
        assertThat(sites(on)).as(variant + " call sites").containsExactlyInAnyOrderElementsOf(offSites);
        assertThat(syntheticCalls(on))
                .as(variant + " synthetic calls")
                .containsExactlyInAnyOrderElementsOf(syntheticCalls(off));
        assertThat(on.header()).as(variant + " header").isEqualTo(off.header());
    }

    private static List<String> files(final Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    /** Each call site of each context method: caller, site, receiver set and sorted callees with their flags. */
    private static List<String> sites(final SolvedGraph graph) {
        final String[] keys = graph.program().methodKeys();
        final List<String> calls = syntheticCalls(graph);
        final SolvedGraph.Graph nodes = graph.graph();
        final SolvedGraph.Edges edges = nodes.edges();
        final SolvedGraph.Rows sets = nodes.receivers().sets();
        final List<String> lines = new ArrayList<>();
        for (int node = 0; node < nodes.nodeMethods().length; node++) {
            final String caller = node(nodes, keys, node);
            for (int site = edges.sites().start(node); site < edges.sites().end(node); site++) {
                final int ref = edges.sites().value(site);
                final String name = SolvedGraph.isSynthetic(ref)
                        ? "synthetic " + calls.get(SolvedGraph.siteIndex(ref))
                        : "statement " + SolvedGraph.siteIndex(ref);
                final int set = edges.siteReceivers()[site];
                final List<Integer> receivers = new ArrayList<>();
                if (set >= 0) {
                    for (int index = sets.start(set); index < sets.end(set); index++) {
                        receivers.add(sets.value(index));
                    }
                }
                final List<String> callees = new ArrayList<>();
                for (int edge = edges.callees().start(site);
                        edge < edges.callees().end(site);
                        edge++) {
                    callees.add(node(nodes, keys, edges.callees().value(edge)) + " flags " + edges.edgeFlags()[edge]);
                }
                lines.add(caller + " | " + name + " | receivers "
                        + (set < 0 ? "none" : receivers.stream().sorted().toList())
                        + " | callees " + callees.stream().sorted().toList());
            }
        }
        return lines;
    }

    private static String node(final SolvedGraph.Graph nodes, final String[] keys, final int node) {
        return keys[nodes.nodeMethods()[node]] + " in " + nodes.contexts()[nodes.nodeContexts()[node]];
    }

    /** Each synthetic call by its full entry, its synthetic variables by type (their ids follow the solve order). */
    private static List<String> syntheticCalls(final SolvedGraph graph) {
        final String[] keys = graph.program().methodKeys();
        final SolvedGraph.Synthetic calls = graph.synthetic();
        final List<String> lines = new ArrayList<>();
        for (int call = 0; call < calls.containers().length; call++) {
            final List<String> vars = new ArrayList<>();
            for (int index = calls.vars().start(call); index < calls.vars().end(call); index++) {
                final int ref = calls.vars().value(index);
                vars.add(
                        ref == SolvedGraph.NONE
                                ? "none"
                                : (ref & 1) != 0 ? "synthetic " + calls.varTypes()[ref >>> 1] : "ir " + (ref >>> 1));
            }
            final int origin = calls.origins().method(call);
            lines.add(keys[calls.containers()[call]] + " | kind " + calls.kinds()[call] + " | "
                    + calls.methodRefs()[call] + " | line " + calls.lines()[call] + " | vars " + vars + " | origin "
                    + (origin == SolvedGraph.NONE
                            ? "none"
                            : keys[origin] + "@" + calls.origins().ref(call)));
        }
        return lines;
    }
}
