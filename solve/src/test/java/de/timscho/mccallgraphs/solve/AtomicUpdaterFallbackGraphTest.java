package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The calls of {@code AtomicReferenceFieldUpdater}s whose updater the analysis does not name: Tai-e with the module's
 * own plugin list on a fixture compiled in the test, the JDK analysed. Each case reaches its own method of the JDK's
 * updater, whose access inside then stays coarse: its objects reach every field of the object. The updater's own
 * {@code getAndUpdate} (which calls {@code get} and {@code compareAndSet} on itself), an updater passed as a parameter,
 * a static final field stored from two {@code newUpdater} calls of different fields, and an updater parameter that the
 * method assigns a named updater on one path only.
 */
@SlowTest
class AtomicUpdaterFallbackGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
            import java.util.function.UnaryOperator;

            interface Task { void run(); }

            final class Kept implements Task { public void run() { } }
            final class Updated implements Task { public void run() { } }
            final class ViaParam implements Task { public void run() { } }
            final class Branched implements Task { public void run() { } }
            final class Reassigned implements Task { public void run() { } }

            final class Fresh implements UnaryOperator<Task> {
                public Task apply(Task old) { return new Updated(); }
            }

            final class Bin {
                volatile Task x;
                volatile Task y;
            }

            final class Jar {
                volatile Task m;
                volatile Task n;
            }

            final class Tin {
                volatile Task s;
                volatile Task t;
                volatile Task u;
            }

            final class Pot {
                volatile Task a;
                volatile Task b;
            }

            public final class Driver {
                static final AtomicReferenceFieldUpdater<Bin, Task> X =
                        AtomicReferenceFieldUpdater.newUpdater(Bin.class, Task.class, "x");
                static final AtomicReferenceFieldUpdater<Jar, Task> M =
                        AtomicReferenceFieldUpdater.newUpdater(Jar.class, Task.class, "m");
                static final AtomicReferenceFieldUpdater<Tin, Task> TWO;
                static final AtomicReferenceFieldUpdater<Pot, Task> A =
                        AtomicReferenceFieldUpdater.newUpdater(Pot.class, Task.class, "a");

                static {
                    if (Boolean.getBoolean("two")) {
                        TWO = AtomicReferenceFieldUpdater.newUpdater(Tin.class, Task.class, "s");
                    } else {
                        TWO = AtomicReferenceFieldUpdater.newUpdater(Tin.class, Task.class, "t");
                    }
                }

                public static void main(String[] args) {
                    run();
                    server();
                }

                static void run() {
                    Bin bin = new Bin();
                    bin.y = new Kept();
                    X.getAndUpdate(bin, new Fresh());
                    readY(bin);
                    Jar jar = new Jar();
                    jar.n = new Kept();
                    viaParam(M, jar);
                    readN(jar);
                    Tin tin = new Tin();
                    TWO.lazySet(tin, new Branched());
                    readU(tin);
                    Pot pot = new Pot();
                    reassigned(AtomicReferenceFieldUpdater.newUpdater(Pot.class, Task.class, "b"), pot,
                            Boolean.getBoolean("reset"));
                    readB(pot);
                }

                static void reassigned(AtomicReferenceFieldUpdater<Pot, Task> updater, Pot pot, boolean reset) {
                    if (reset) {
                        updater = A;
                    }
                    // getAndSet: no other call of the fixture reaches this method of the JDK's updater.
                    updater.getAndSet(pot, new Reassigned());
                }

                static void readB(Pot pot) { pot.b.run(); }

                static void viaParam(AtomicReferenceFieldUpdater<Jar, Task> updater, Jar jar) {
                    updater.set(jar, new ViaParam());
                }

                static void readY(Bin bin) { bin.y.run(); }

                static void readN(Jar jar) { jar.n.run(); }

                static void readU(Tin tin) { tin.u.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String KEPT = "fixture/Kept#run()V";
    private static final String UPDATED = "fixture/Updated#run()V";
    private static final String VIA_PARAM = "fixture/ViaParam#run()V";
    private static final String BRANCHED = "fixture/Branched#run()V";
    private static final String REASSIGNED = "fixture/Reassigned#run()V";

    /** The number of shard files of format T. */
    private static final int SHARDS = 16;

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
        graph = directSites(out);
    }

    /**
     * Decodes format T into the direct callees of each caller per bytecode index, leaving out the lists of callees
     * reached through a passage ({@code ~}), which the fixture's callback through {@code getAndUpdate} writes.
     */
    private static Map<String, Map<Integer, Set<String>>> directSites(final Path directory) throws IOException {
        final List<String> names = Files.readAllLines(directory.resolve("names.txt"), StandardCharsets.UTF_8);
        final Map<String, Map<Integer, Set<String>>> result = new HashMap<>();
        for (int shard = 0; shard < SHARDS; shard++) {
            for (final String row : Files.readAllLines(
                    directory.resolve(Integer.toHexString(shard) + ".txt"), StandardCharsets.UTF_8)) {
                final String[] columns = row.split("\t", -1);
                final Map<Integer, Set<String>> sites =
                        result.computeIfAbsent(names.get(Integer.parseInt(columns[0])), key -> new HashMap<>());
                for (final String site : columns[1].split(";", -1)) {
                    addDirectSite(site, names, sites);
                }
            }
        }
        return result;
    }

    /** Adds the callees of one direct site ({@code index:id,id}) to a caller's sites; a passage list is left out. */
    private static void addDirectSite(
            final String site, final List<String> names, final Map<Integer, Set<String>> sites) {
        final int colon = site.indexOf(':');
        if (colon < 0) {
            return;
        }
        final Set<String> callees =
                sites.computeIfAbsent(Integer.parseInt(site.substring(0, colon)), key -> new HashSet<>());
        for (final String id : site.substring(colon + 1).split(",", -1)) {
            callees.add(names.get(Integer.parseInt(id)));
        }
    }

    @Test
    void theGetAndUpdateFamilyOfANamedUpdaterStaysCoarse() {
        assertThat(callees("fixture/Driver#readY(Lfixture/Bin;)V")).containsExactlyInAnyOrder(KEPT, UPDATED);
    }

    @Test
    void anUpdaterPassedAsAParameterStaysCoarse() {
        assertThat(callees("fixture/Driver#readN(Lfixture/Jar;)V")).containsExactlyInAnyOrder(KEPT, VIA_PARAM);
    }

    @Test
    void aStaticFinalFieldOfTwoUpdatersOfDifferentFieldsStaysCoarse() {
        assertThat(callees("fixture/Driver#readU(Lfixture/Tin;)V")).containsExactly(BRANCHED);
    }

    @Test
    void anUpdaterParameterReassignedOnOnePathStaysCoarse() {
        assertThat(callees("fixture/Driver#readB(Lfixture/Pot;)V")).containsExactly(REASSIGNED);
    }

    /** The {@code run} methods of the fixture a method calls. */
    private static Set<String> callees(final String method) {
        final Set<String> callees = new HashSet<>();
        graph.getOrDefault(method, Map.of()).values().forEach(callees::addAll);
        callees.removeIf(callee -> !(callee.startsWith("fixture/") && callee.endsWith("#run()V")));
        return callees;
    }
}
