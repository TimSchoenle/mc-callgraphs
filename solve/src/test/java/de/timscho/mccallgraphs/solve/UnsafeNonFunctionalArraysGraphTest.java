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
 * Option {@code unsafe-skip-nonfunctional-arrays} of {@link VarHandlePlugin}
 * ({@link CallGraphRun#UNSAFE_SKIP_NONFUNCTIONAL_ARRAYS_OPTION}): a coarse {@code Unsafe} access reaches no element of
 * an array the analysis models as non-functional (Tai-e's merged zero-length array of each type), as the solver's own
 * array store and load rules and its reflective {@code Array.set} and {@code Array.get} reach none. The fixture stores
 * one value by a coarse access into a variable that holds a zero-length and a one-element array; a coarse load of each
 * array shows what its elements hold. Without the option the zero-length array's elements hold the value; with it they
 * hold nothing, and the one-element array keeps it either way.
 */
@SlowTest
class UnsafeNonFunctionalArraysGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            public final class Driver {
                static Unsafe unsafe;
                static long offset;

                public static void main(String[] args) {
                    Object[] empty = new Object[0];
                    Object[] full = new Object[1];
                    store(empty, new Stored());
                    store(full, new Stored());
                    runEmpty(empty);
                    runFull(full);
                    element(full);
                    server();
                }

                static void store(Object target, Object value) {
                    unsafe.putObject(target, offset, value);
                }

                static void runEmpty(Object target) {
                    ((Task) unsafe.getObject(target, offset)).run();
                }

                static void runFull(Object target) {
                    ((Task) unsafe.getObject(target, offset)).run();
                }

                static void element(Object[] array) { ((Task) array[0]).run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;";

    private static final String STORED_RUN = "fixture/Stored#run()V";

    private static final String RUN_EMPTY = "fixture/Driver#runEmpty(Ljava/lang/Object;)V";

    private static final String RUN_FULL = "fixture/Driver#runFull(Ljava/lang/Object;)V";

    private static final String ELEMENT = "fixture/Driver#element([Ljava/lang/Object;)V";

    @TempDir
    static Path root;

    private static Map<String, Map<Integer, Set<String>>> graphOff = Map.of();
    private static Map<String, Map<Integer, Set<String>>> graphOn = Map.of();

    @BeforeAll
    static void analyse() throws IOException {
        final Path jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        graphOff = ObjectMethodsGraphTest.sites(run(jar, "off", ""));
        graphOn = ObjectMethodsGraphTest.sites(run(jar, "on", "unsafe-skip-nonfunctional-arrays:true;"));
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
    void withoutTheOptionACoarseStoreFillsTheZeroLengthArray() {
        assertThat(callees(graphOff, RUN_EMPTY)).contains(STORED_RUN);
    }

    @Test
    void withTheOptionTheZeroLengthArrayHoldsNothing() {
        assertThat(callees(graphOn, RUN_EMPTY)).doesNotContain(STORED_RUN);
    }

    @Test
    void theOneElementArrayKeepsTheStoredValueEitherWay() {
        assertThat(callees(graphOff, RUN_FULL)).contains(STORED_RUN);
        assertThat(callees(graphOn, RUN_FULL)).contains(STORED_RUN);
        assertThat(callees(graphOff, ELEMENT)).contains(STORED_RUN);
        assertThat(callees(graphOn, ELEMENT)).contains(STORED_RUN);
    }

    @Test
    void theOptionIsAnUnsafeRuleOption() {
        assertThat(CallGraphRun.unsafeRulesOption("cs:ci;unsafe-skip-nonfunctional-arrays:true"))
                .containsExactly(CallGraphRun.UNSAFE_SKIP_NONFUNCTIONAL_ARRAYS_OPTION);
        assertThat(CallGraphRun.taieOptions("cs:ci;unsafe-skip-nonfunctional-arrays:true"))
                .isEqualTo("cs:ci");
    }

    private static Set<String> callees(final Map<String, Map<Integer, Set<String>>> graph, final String method) {
        final Set<String> callees = new HashSet<>();
        graph.getOrDefault(method, Map.of()).values().forEach(callees::addAll);
        return callees;
    }
}
