package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
 * Option {@code unsafe-sun-misc-offsets} of {@link VarHandlePlugin} (premise field-offsets-have-a-field: every field offset that
 * code outside the JDK obtains, from {@code sun.misc} or {@code jdk.internal.misc} {@code Unsafe}, is of a field that
 * has a {@code Field} object): a coarse access through {@code sun.misc.Unsafe} reaches no field that core reflection
 * never returns ({@code Reflection.fieldFilterMap}: here the fields {@link ClassLoader} declares, inherited by a loader
 * of the fixture that declares none) and no field of a record class (whose offsets {@code sun.misc.Unsafe}'s
 * {@code objectFieldOffset} refuses; {@code jdk.internal.misc.Unsafe}'s does not, so this part rests on the pin
 * {@link UnsafeOffsetUses}, which refuses a run with the option on a site whose field neither a row nor the bytecode
 * tells). Every access takes its offset
 * from a non-final field, so it is coarse. Without the option a store through such an access reaches those fields and a
 * load reads them; with it neither does, and an access on a plain object still reaches that object's own field.
 */
@SlowTest
class UnsafeSunMiscOffsetsGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Plain implements Task { public void run() { } }
            final class InLoader implements Task { public void run() { } }
            final class InRecord implements Task { public void run() { } }
            final class FromRecord implements Task { public void run() { } }

            final class Box {
                Task held = new Plain();
            }

            final class Loader extends ClassLoader {
            }

            record Rec(Task held) { }

            record LoadedRec(Task held) { }

            public final class Driver {
                static Unsafe unsafe;
                static long offset;

                public static void main(String[] args) {
                    loadBox(new Box()).run();
                    Loader loader = new Loader();
                    storeLoader(loader, new InLoader());
                    loadLoader(loader).run();
                    Rec stored = new Rec(null);
                    storeRecord(stored, new InRecord());
                    stored.held().run();
                    loadRecord(new LoadedRec(new FromRecord())).run();
                    server();
                }

                static Task loadBox(Object container) {
                    return (Task) unsafe.getObject(container, offset);
                }

                static void storeLoader(Object container, Object value) {
                    unsafe.putObject(container, offset, value);
                }

                static Task loadLoader(Object container) {
                    return (Task) unsafe.getObject(container, offset);
                }

                static void storeRecord(Object container, Object value) {
                    unsafe.putObject(container, offset, value);
                }

                static Task loadRecord(Object container) {
                    return (Task) unsafe.getObject(container, offset);
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * A fixture whose only offset site is one of {@code jdk.internal.misc.Unsafe} that no list row covers and whose
     * bytecode does not tell the field.
     */
    private static final String UNREAD = """
            package fixture;

            import jdk.internal.misc.Unsafe;

            public final class Driver {
                static java.lang.reflect.Field held;

                public static void main(String[] args) {
                    offset();
                    server();
                }

                static long offset() {
                    return Unsafe.getUnsafe().objectFieldOffset(held);
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;";

    private static final String MAIN = "fixture/Driver#main([Ljava/lang/String;)V";

    @TempDir
    static Path root;

    private static Map<String, Map<Integer, Set<String>>> graphOff = Map.of();
    private static Map<String, Map<Integer, Set<String>>> graphOn = Map.of();
    private static Map<String, List<String>> told = Map.of();

    @BeforeAll
    static void analyse() throws IOException {
        final Path jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        graphOff = ObjectMethodsGraphTest.sites(run(jar, "off", ""));
        graphOn = ObjectMethodsGraphTest.sites(run(jar, "on", "unsafe-sun-misc-offsets:true;"));
        told = PremiseRowsTest.told("unsafe-sun-misc-offsets");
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
    void withTheOptionAnOffsetOfAnUnknownFieldRefusesTheRunBeforeTheAnalysis(@TempDir final Path directory)
            throws IOException {
        final Path jar = VarHandleGraphTest.compile(
                directory.resolve("fixture"),
                "fixture",
                UNREAD,
                "--add-exports",
                "java.base/jdk.internal.misc=ALL-UNNAMED");
        assertThatThrownBy(() -> CallGraphRun.analyse(
                        directory.resolve("on"),
                        directory.resolve("work-on"),
                        jar,
                        List.of(),
                        "fixture.Driver",
                        List.of(),
                        List.of(),
                        List.of(),
                        OPTIONS + "unsafe-sun-misc-offsets:true;" + ObjectMethodsGraphTest.modulePlugins(),
                        "fixture/Driver#server()Lfixture/Driver$Server;",
                        List.of("client fixture", "format 1")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("an offset of Unsafe is not covered: " + UnsafeOffsetUses.LIST
                        + " has no row of fixture/Driver#offset()J in client");
        assertThat(directory.resolve("on").resolve("summary.txt")).doesNotExist();
    }

    @Test
    void withoutTheOptionTheAccessesReachTheHiddenAndRecordFields() {
        assertThat(callees(graphOff, MAIN))
                .contains(
                        "fixture/Plain#run()V",
                        "fixture/InLoader#run()V",
                        "fixture/InRecord#run()V",
                        "fixture/FromRecord#run()V");
    }

    @Test
    void aFieldCoreReflectionNeverReturnsIsNeitherStoredNorLoaded() {
        assertThat(callees(graphOn, MAIN)).doesNotContain("fixture/InLoader#run()V");
    }

    @Test
    void aFieldOfARecordIsNeitherStoredNorLoaded() {
        assertThat(callees(graphOn, MAIN)).doesNotContain("fixture/InRecord#run()V", "fixture/FromRecord#run()V");
    }

    @Test
    void theHiddenFieldsAreToldAtTheAccessesThatMissThem() {
        assertThat(told.get("<fixture.Driver: void storeRecord(java.lang.Object,java.lang.Object)>"))
                .containsExactly("<fixture.Rec: fixture.Task held>");
        assertThat(told.get("<fixture.Driver: void storeLoader(java.lang.Object,java.lang.Object)>"))
                .isNotEmpty()
                .allMatch(field -> field.startsWith("<java.lang.ClassLoader: "));
        assertThat(told).doesNotContainKey("<fixture.Driver: fixture.Task loadBox(java.lang.Object)>");
    }

    @Test
    void aPlainObjectsOwnFieldIsStillLoaded() {
        assertThat(callees(graphOn, MAIN)).contains("fixture/Plain#run()V");
    }

    private static Set<String> callees(final Map<String, Map<Integer, Set<String>>> graph, final String method) {
        final Set<String> callees = new HashSet<>();
        graph.getOrDefault(method, Map.of()).values().forEach(callees::addAll);
        return callees;
    }
}
