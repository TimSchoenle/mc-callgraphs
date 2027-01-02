package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Option {@code unsafe-updater-fields} of {@link VarHandlePlugin}: the fixture analysed without it and with it, the JDK
 * analysed. Every updater call goes through a parameter, so the analysis names no updater and the accesses inside the
 * JDK's {@code AtomicReferenceFieldUpdaterImpl#set} and {@code #get} turn coarse. Without the option the stored value
 * reaches every reference field and array element of every object the accesses see, and every one of them flows out of
 * {@code get}; with it only the volatile reference fields, the inherited one included, and no array element nor plain
 * or final field.
 */
@SlowTest
class UnsafeUpdaterFieldsGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

            interface Task { void run(); }

            final class Plain implements Task { public void run() { } }
            final class Fin implements Task { public void run() { } }
            final class Elem implements Task { public void run() { } }
            final class Inherited implements Task { public void run() { } }
            final class Stored implements Task { public void run() { } }

            final class Jar {
                volatile Task m;
                Task plain = new Plain();
                final Task fin = new Fin();
            }

            class Base {
                volatile Task inherited = new Inherited();
            }

            final class Sub extends Base {
                volatile Task own;
            }

            public final class Driver {
                static final AtomicReferenceFieldUpdater<Jar, Task> M =
                        AtomicReferenceFieldUpdater.newUpdater(Jar.class, Task.class, "m");
                static final AtomicReferenceFieldUpdater<Sub, Task> OWN =
                        AtomicReferenceFieldUpdater.newUpdater(Sub.class, Task.class, "own");

                public static void main(String[] args) {
                    Jar jar = new Jar();
                    Sub sub = new Sub();
                    Object[] array = {new Elem()};
                    set(M, jar, new Stored());
                    set(OWN, sub, new Stored());
                    set(M, array, new Stored());
                    readPlain(jar);
                    readFin(jar);
                    readM(jar);
                    readOwn(sub);
                    readInherited(sub);
                    readElem(array);
                    got(get(M, jar));
                    got(get(OWN, sub));
                    got(get(M, array));
                    server();
                }

                @SuppressWarnings({"rawtypes", "unchecked"})
                static void set(AtomicReferenceFieldUpdater updater, Object target, Object value) {
                    updater.set(target, value);
                }

                @SuppressWarnings({"rawtypes", "unchecked"})
                static Object get(AtomicReferenceFieldUpdater updater, Object target) {
                    return updater.get(target);
                }

                static void readPlain(Jar jar) { jar.plain.run(); }

                static void readFin(Jar jar) { jar.fin.run(); }

                static void readM(Jar jar) { jar.m.run(); }

                static void readOwn(Sub sub) { sub.own.run(); }

                static void readInherited(Sub sub) { sub.inherited.run(); }

                static void readElem(Object[] array) { ((Task) array[0]).run(); }

                static void got(Object value) { ((Task) value).run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;";

    private static final String RULE = "unsafe-updater-fields:true;";

    private static final String PLAIN = "fixture/Plain#run()V";
    private static final String FIN = "fixture/Fin#run()V";
    private static final String ELEM = "fixture/Elem#run()V";
    private static final String INHERITED = "fixture/Inherited#run()V";
    private static final String STORED = "fixture/Stored#run()V";

    @TempDir
    static Path root;

    private static Map<String, Map<Integer, Set<String>>> graphOff = Map.of();
    private static Map<String, Map<Integer, Set<String>>> graphOn = Map.of();
    private static final List<String> diagnosticsOn = new ArrayList<>();

    @BeforeAll
    static void analyse() throws IOException {
        final Path jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        graphOff = ObjectMethodsGraphTest.sites(run(jar, "off", ""));
        final Consumer<String> previous = VarHandlePlugin.divertDiagnostics(diagnosticsOn::add);
        try {
            graphOn = ObjectMethodsGraphTest.sites(run(jar, "on", RULE));
        } finally {
            VarHandlePlugin.divertDiagnostics(previous);
        }
    }

    private static Path run(final Path jar, final String name, final String rules) throws IOException {
        final Path out = root.resolve(name);
        CallGraphRun.analyse(
                out,
                root.resolve("work-" + name),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                OPTIONS + rules + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        return out;
    }

    @Test
    void withoutTheOptionTheStoredValueReachesEveryFieldAndElement() {
        assertThat(callees(graphOff, "readPlain(Lfixture/Jar;)V")).containsExactlyInAnyOrder(PLAIN, STORED);
        assertThat(callees(graphOff, "readElem([Ljava/lang/Object;)V")).containsExactlyInAnyOrder(ELEM, STORED);
        assertThat(callees(graphOff, "got(Ljava/lang/Object;)V")).contains(PLAIN, FIN, ELEM, INHERITED, STORED);
    }

    @Test
    void theStoredValueReachesTheVolatileFieldsInheritedOnesIncluded() {
        assertThat(callees(graphOn, "readM(Lfixture/Jar;)V")).containsExactly(STORED);
        assertThat(callees(graphOn, "readOwn(Lfixture/Sub;)V")).containsExactly(STORED);
        assertThat(callees(graphOn, "readInherited(Lfixture/Sub;)V")).containsExactlyInAnyOrder(INHERITED, STORED);
    }

    @Test
    void theStoredValueReachesNoPlainOrFinalFieldNorArrayElement() {
        assertThat(callees(graphOn, "readPlain(Lfixture/Jar;)V")).containsExactly(PLAIN);
        assertThat(callees(graphOn, "readFin(Lfixture/Jar;)V")).containsExactly(FIN);
        assertThat(callees(graphOn, "readElem([Ljava/lang/Object;)V")).containsExactly(ELEM);
    }

    @Test
    void onlyTheVolatileFieldsFlowOutOfTheLoad() {
        assertThat(callees(graphOn, "got(Ljava/lang/Object;)V")).containsExactlyInAnyOrder(INHERITED, STORED);
    }

    @Test
    void theOptionReadsTheJdkUpdaterAndDoesNotStandDown() {
        assertThat(diagnosticsOn).noneMatch(line -> line.contains("stands down"));
        assertThat(diagnosticsOn)
                .anyMatch(line -> line.startsWith("Unsafe updater fields: ")
                        && line.endsWith("(unsafe-updater-fields)")
                        && !line.startsWith("Unsafe updater fields: 0 "));
    }

    @Test
    void theOptionIsTakenOutOfTheAnalysisOptions() {
        assertThat(CallGraphRun.taieOptions("cs:ci;unsafe-updater-fields:true")).isEqualTo("cs:ci");
        assertThat(CallGraphRun.unsafeRulesOption("cs:ci;unsafe-updater-fields:true"))
                .containsExactly(CallGraphRun.UNSAFE_UPDATER_FIELDS_OPTION);
    }

    /** The {@code run} methods of the fixture a method of the driver calls. */
    private static Set<String> callees(final Map<String, Map<Integer, Set<String>>> graph, final String method) {
        final Set<String> callees = new HashSet<>();
        graph.getOrDefault("fixture/Driver#" + method, Map.of()).values().forEach(callees::addAll);
        callees.removeIf(callee -> !(callee.startsWith("fixture/") && callee.endsWith("#run()V")));
        return callees;
    }
}
