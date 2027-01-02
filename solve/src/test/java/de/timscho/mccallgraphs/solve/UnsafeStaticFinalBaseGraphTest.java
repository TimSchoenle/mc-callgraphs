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
 * Static final fields on a static field base ({@code Unsafe#staticFieldBase}) in the call graph: a store through the
 * base reaches every static field of the class but not a final one (premise static-final-own-stores), while a load still
 * returns what the final field holds. {@code Holder} has two static fields (the base's summaries), {@code Single}
 * one (the direct flow).
 */
@SlowTest
class UnsafeStaticFinalBaseGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.lang.reflect.Field;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Kept implements Task { public void run() { } }
            final class Stored implements Task { public void run() { } }

            final class Holder {
                static final Task FIXED = new Kept();
                static Task slot;
            }

            final class Single {
                static final Task ONLY = new Kept();
            }

            public final class Driver {
                static Unsafe unsafe;

                public static void main(String[] args) throws Exception {
                    store();
                    fixed();
                    slot();
                    load();
                    only();
                    server();
                }

                static void store() throws Exception {
                    Field slot = Holder.class.getDeclaredField("slot");
                    unsafe.putObject(unsafe.staticFieldBase(slot), unsafe.staticFieldOffset(slot), new Stored());
                    Field only = Single.class.getDeclaredField("ONLY");
                    unsafe.putObject(unsafe.staticFieldBase(only), unsafe.staticFieldOffset(only), new Stored());
                }

                static void fixed() { Holder.FIXED.run(); }

                static void slot() { Holder.slot.run(); }

                static void load() throws Exception {
                    Field fixed = Holder.class.getDeclaredField("FIXED");
                    ((Task) unsafe.getObject(unsafe.staticFieldBase(fixed), unsafe.staticFieldOffset(fixed))).run();
                }

                static void only() { Single.ONLY.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String KEPT = "fixture/Kept#run()V";
    private static final String STORED = "fixture/Stored#run()V";

    @TempDir
    static Path root;

    private static Map<String, Map<Integer, Set<String>>> graph = Map.of();
    private static Map<String, List<String>> told = Map.of();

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
                "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;"
                        + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        graph = ObjectMethodsGraphTest.sites(out);
        told = PremiseRowsTest.told(VarHandlePlugin.STATIC_FINAL_STORES);
    }

    @Test
    void theStoresTellTheStaticFinalFieldsTheyDoNotWrite() {
        assertThat(told).containsOnlyKeys("<fixture.Driver: void store()>");
        assertThat(told.get("<fixture.Driver: void store()>"))
                .containsExactlyInAnyOrder(
                        "<fixture.Holder: fixture.Task FIXED>", "<fixture.Single: fixture.Task ONLY>");
    }

    @Test
    void aStoreOnAStaticFieldBaseSkipsTheClassesStaticFinalField() {
        assertThat(callees("fixture/Driver#fixed()V")).containsExactly(KEPT);
    }

    @Test
    void aStoreOnAStaticFieldBaseReachesTheClassesOtherStaticField() {
        assertThat(callees("fixture/Driver#slot()V")).contains(STORED);
    }

    @Test
    void aLoadOnAStaticFieldBaseReturnsWhatTheClassesStaticFieldsHold() {
        // the coarse load reads every static field of Holder: FIXED (Kept) and the non-final slot (Stored)
        assertThat(callees("fixture/Driver#load()V")).contains(KEPT, STORED);
        // the cut is at the store: FIXED's own pointer never holds Stored
        assertThat(callees("fixture/Driver#fixed()V")).doesNotContain(STORED);
    }

    @Test
    void aStoreOnTheBaseOfASoleStaticFinalFieldSkipsIt() {
        assertThat(callees("fixture/Driver#only()V")).containsExactly(KEPT);
    }

    private static Set<String> callees(final String method) {
        final Set<String> callees = new HashSet<>();
        graph.getOrDefault(method, Map.of()).values().forEach(callees::addAll);
        return callees;
    }
}
