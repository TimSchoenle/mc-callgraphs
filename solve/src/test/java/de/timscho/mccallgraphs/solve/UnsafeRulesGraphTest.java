package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The {@code Unsafe} rule options of {@link VarHandlePlugin} ({@link CallGraphRun#UNSAFE_RULE_OPTIONS}): the fixture
 * analysed without them and with both. Every access takes its offset from a non-final field, so without the rules each
 * is coarse and listed. {@code unsafe-compare-loads} leaves out a load whose result is only compared; an access that
 * also stores, or whose result flows on, stays. {@code unsafe-array-elements} makes an access on a variable the bytecode
 * types as a reference array (a parameter, a cast) an unlisted element access; one on a variable typed {@code Object}
 * stays coarse even when it holds an array. A call on what the accesses moved shows they still reach it.
 */
@SlowTest
class UnsafeRulesGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Kept implements Task { public void run() { } }
            final class Elem implements Task { public void run() { } }
            final class CastElem implements Task { public void run() { } }
            final class Any implements Task { public void run() { } }

            final class Box {
                Task held = new Kept();
            }

            public final class Driver {
                static Unsafe unsafe;
                static long offset;

                public static void main(String[] args) {
                    Box box = new Box();
                    Object[] array = new Object[1];
                    Object[] cast = new Object[1];
                    Object[] any = new Object[1];
                    probe(box, new Kept());
                    swapProbe(box, new Kept());
                    load(box).run();
                    storeElement(array, new Elem());
                    storeCast(cast, new CastElem());
                    storeAny(any, new Any());
                    element(array);
                    element(cast);
                    element(any);
                    server();
                }

                static boolean probe(Object container, Object value) {
                    return unsafe.getObject(container, offset) == value;
                }

                static boolean swapProbe(Object container, Object value) {
                    return unsafe.getAndSetObject(container, offset, value) == value;
                }

                static Task load(Object container) {
                    return (Task) unsafe.getObject(container, offset);
                }

                static void storeElement(Object[] array, Object value) {
                    unsafe.putObject(array, offset, value);
                }

                static void storeCast(Object target, Object value) {
                    unsafe.putObject((Object[]) target, offset, value);
                }

                static void storeAny(Object target, Object value) {
                    unsafe.putObject(target, offset, value);
                }

                static void element(Object[] array) { ((Task) array[0]).run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;";

    private static final String RULES = "unsafe-compare-loads:true;unsafe-array-elements:true;";

    @TempDir
    static Path root;

    private static List<String> listedOff = List.of();
    private static List<String> listedOn = List.of();
    private static Map<String, Map<Integer, Set<String>>> graphOn = Map.of();

    @BeforeAll
    static void analyse() throws IOException {
        final Path jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        listedOff = listed(run(jar, "off", ""));
        final Path on = run(jar, "on", RULES);
        listedOn = listed(on);
        graphOn = ObjectMethodsGraphTest.sites(on);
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

    /** The methods of the fixture's listed (coarse, recorded) {@code Unsafe} accesses. */
    private static List<String> listed(final Path out) throws IOException {
        return Files.readAllLines(out.resolve("unresolved.txt"), StandardCharsets.UTF_8).stream()
                .filter(row -> row.split("\t", -1)[2].equals("varhandle"))
                .filter(row -> row.startsWith("fixture/Driver#"))
                .map(row -> row.substring("fixture/Driver#".length(), row.indexOf('(')))
                .sorted()
                .toList();
    }

    @Test
    void withoutTheRulesEveryAccessIsListed() {
        assertThat(listedOff).containsExactly("load", "probe", "storeAny", "storeCast", "storeElement", "swapProbe");
    }

    @Test
    void aLoadOnlyComparedIsLeftOut() {
        assertThat(listedOn).doesNotContain("probe");
    }

    @Test
    void aLoadThatAlsoStoresOrFlowsOnStays() {
        assertThat(listedOn).contains("swapProbe", "load");
        assertThat(callees("fixture/Driver#main([Ljava/lang/String;)V")).contains("fixture/Kept#run()V");
    }

    @Test
    void anAccessOnAVariableTypedAsAReferenceArrayReachesItsElementsUnlisted() {
        assertThat(listedOn).doesNotContain("storeElement", "storeCast");
        assertThat(callees("fixture/Driver#element([Ljava/lang/Object;)V"))
                .contains("fixture/Elem#run()V", "fixture/CastElem#run()V");
    }

    @Test
    void anAccessOnAVariableTypedObjectStaysCoarseEvenOnAnArray() {
        assertThat(listedOn).contains("storeAny");
        assertThat(callees("fixture/Driver#element([Ljava/lang/Object;)V")).contains("fixture/Any#run()V");
    }

    @Test
    void anotherValueOfARuleOptionIsRefused() {
        assertThatThrownBy(() -> CallGraphRun.unsafeRulesOption("unsafe-compare-loads:yes"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(CallGraphRun.taieOptions("cs:ci;unsafe-array-elements:true;unsafe-compare-loads:true"))
                .isEqualTo("cs:ci");
    }

    private static Set<String> callees(final String method) {
        final Set<String> callees = new HashSet<>();
        graphOn.getOrDefault(method, Map.of()).values().forEach(callees::addAll);
        return callees;
    }
}
