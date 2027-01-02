package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which calls without targets the graph calls dead ({@link AbsentReceivers}) and which library callees it marks as
 * wrappers of native code ({@link LibraryDowncalls}). The analysis finds no receiver for any of the first fixture's
 * calls; those that run on the JVM must not be dead.
 */
@SlowTest
class DeadCallsGraphTest {

    private static final String FIXTURE = """
            package fixture;

            class Level {
                private final boolean client;
                Level(boolean client) { this.client = client; }
                boolean isClientSide() { return this.client; }
                Driver.Server getServer() { return null; }
            }
            final class ClientLevel extends Level { ClientLevel() { super(true); } }
            class ServerLevel extends Level {
                Helper held;
                ServerLevel() { super(false); }
                Helper helper() { return this.held; }
                Helper[] helpers() { return new Helper[] {this.held}; }
            }
            final class Thrown extends RuntimeException {
                void byCatch() { Driver.ran("byCatch"); }
            }
            class Helper {
                void byType() { }
                void byCall() { }
                void byCast() { }
                void byField() { }
                void byArray() { }
                void byNull() { }
                void byLoop() { }
                void byName() { Driver.ran("byName"); }
                void byMix() { Driver.ran("byMix"); }
                void byParameter() { Driver.ran("byParameter"); }
                void byStore() { Driver.ran("byStore"); }
                void folded() { }
                Helper next() { return this; }
            }

            public final class Driver {
                static class Server { }
                static Helper stored;
                static final java.util.Set<String> RAN = new java.util.TreeSet<>();
                static void ran(String name) { RAN.add(name); }

                public static void main(String[] args) throws Exception {
                    Level level = args.length > 5 ? null : new ClientLevel();
                    if (!level.isClientSide()) { ran("server"); }
                    folded(level);
                    byType(null, 0);
                    byCall(null, 0);
                    byCast(null, 0);
                    byField(null, 0);
                    byArray(null, 0);
                    byNull(0);
                    byLoop(null, 0);
                    byName();
                    byMix(null, 1);
                    byParameter(named(), 0);
                    byParameter(null, 0);
                    Driver.class.getDeclaredField(text("sto", "red")).set(null, named());
                    byStore();
                    byCatch();
                }

                static String text(String head, String tail) { return new StringBuilder(head).append(tail).toString(); }
                static Helper named() throws Exception {
                    return (Helper) Class.forName(text("fixture.", "Helper")).getDeclaredConstructor().newInstance();
                }
                static void folded(Object level) { if (level instanceof ServerLevel found) { found.held.folded(); } }
                static void byType(ServerLevel level, int k) { if (k > 0) { level.helper(); } }
                static void byCall(ServerLevel level, int k) { if (k > 0) { level.helper().byCall(); } }
                static void byCast(ServerLevel level, int k) {
                    if (k > 0) { Object found = level.helper(); ((Helper) found).byCast(); }
                }
                static void byField(ServerLevel level, int k) { if (k > 0) { level.held.byField(); } }
                static void byArray(ServerLevel level, int k) { if (k > 0) { level.helpers()[0].byArray(); } }
                static void byNull(int k) { Helper none = null; if (k > 0) { none.byNull(); } }
                static void byLoop(ServerLevel level, int k) {
                    Helper next = null;
                    for (int i = 0; i < k; i++) { next = next == null ? level.helper() : next.next(); next.byLoop(); }
                }
                static void byName() throws Exception { named().byName(); }
                static void byMix(ServerLevel level, int k) throws Exception {
                    Helper mixed = k > 0 ? named() : level.helper();
                    mixed.byMix();
                }
                static void byParameter(Helper helper, int k) {
                    if (k > 0) { helper = null; }
                    if (helper != null) { helper.byParameter(); }
                }
                static void byStore() { stored.byStore(); }
                static void byCatch() throws Exception {
                    try { toss(); } catch (Thrown thrown) { thrown.byCatch(); }
                }
                static void toss() throws Exception {
                    throw (RuntimeException) Class.forName(text("fixture.", "Thrown")).getDeclaredConstructor().newInstance();
                }
            }
            """;

    private static final String LIBRARY = """
            package lib;

            public final class Driver {
                interface Binding { void go(); int stop(); }
                interface Task { void go(); boolean equals(Object other); }
                interface Port { void go(); }
                static final class NativePort implements Port { public native void go(); }
                interface Known { void go(); int stop(); }
                static final class Made implements Known {
                    public void go() { }
                    public int stop() { return 0; }
                }
                public static final class Down implements java.util.function.Supplier<String> {
                    public native String get();
                }
                static Binding binding;
                static Task task;
                static final Port PORT = new NativePort();
                static Known known;
                public static native void down();
                public static void wrap() { twice(); }
                static void twice() { down(); }
                public static void generated() { binding.go(); }
                public static void known() { known.go(); }
                public static void task() { task.go(); }
                public static void port() { PORT.go(); }
                public static void plain() { }
                public static void jdk() { java.util.Objects.requireNonNullElseGet(null, new Down()); }
                public static void back(Runnable client) { client.run(); }
            }
            """;

    private static final String USER = """
            package fixture;

            class Level {
                private final boolean client;
                Level(boolean client) { this.client = client; }
                boolean isClientSide() { return this.client; }
                Driver.Server getServer() { return null; }
            }
            final class ClientLevel extends Level { ClientLevel() { super(true); } }
            class ServerLevel extends Level { ServerLevel() { super(false); } }

            public final class Driver {
                static class Server { }
                static final class Task implements Runnable { public void run() { lib.Driver.down(); } }
                static void own() { lib.Driver.down(); }
                public static void main(String[] args) {
                    Level level = new ClientLevel();
                    if (!level.isClientSide() || level instanceof ServerLevel) { return; }
                    lib.Driver.down();
                    lib.Driver.wrap();
                    lib.Driver.generated();
                    lib.Driver.known();
                    lib.Driver.task();
                    lib.Driver.port();
                    lib.Driver.plain();
                    lib.Driver.jdk();
                    lib.Driver.back(new Task());
                    own();
                }
            }
            """;

    private static final String DRIVER = "fixture/Driver#";
    private static final String HELPER = "fixture/Helper#";
    private static final String OPTIONS =
            "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;instance-of-fold:true;plugins:["
                    + CallGraphEntries.class.getName() + "," + NoServerPlugin.class.getName() + ","
                    + CallGraphDump.class.getName() + "]";
    private static final Set<String> RUN = Set.of("byName", "byMix", "byParameter", "byStore", "byCatch");

    @TempDir
    static Path root;

    private static Path client = Path.of("");
    private static Path graph = Path.of("");

    @BeforeAll
    static void solve() throws IOException {
        client = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        graph = analyse(client, List.of(), "dead");
    }

    @Test
    void aCallIsDeadOnlyWhenItsOwnBodyProvesThatNoObjectCanBeItsReceiver() throws IOException {
        final Map<String, String> kinds = kinds(graph, HELPER);

        assertThat(kinds)
                .containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
                        Map.entry("byCall", "dead"),
                        Map.entry("byCast", "dead"),
                        Map.entry("byField", "dead"),
                        Map.entry("byArray", "dead"),
                        Map.entry("byNull", "dead"),
                        Map.entry("byLoop", "dead"),
                        Map.entry("next", "dead"),
                        Map.entry("byName", "empty"),
                        Map.entry("byMix", "empty"),
                        Map.entry("byParameter", "empty"),
                        Map.entry("byStore", "empty")));
        assertThat(kinds(graph, "fixture/Thrown#"))
                .as("the handler gives an object of its own")
                .containsExactlyInAnyOrderEntriesOf(Map.of("byCatch", "empty"));
        assertThat(kinds(graph, "fixture/ServerLevel#"))
                .as("the class the call names has no instance")
                .containsExactlyInAnyOrderEntriesOf(Map.of("helper", "dead", "helpers", "dead"));
        assertThat(kinds(graph, "folded()"))
                .as("a call in the arm of a folded test")
                .containsExactlyInAnyOrderEntriesOf(Map.of("V", "dead"));
    }

    /** The analysis has no target for the calls that run here, so this is what an empty row must not hide. */
    @Test
    void noCallThatRunsOnTheJvmIsDead() throws Exception {
        final Object ran;
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {client.toUri().toURL()})) {
            final Class<?> driver = loader.loadClass("fixture.Driver");
            driver.getMethod("main", String[].class).invoke(null, (Object) new String[0]);
            final var field = driver.getDeclaredField("RAN");
            field.setAccessible(true);
            ran = new TreeSet<>((Set<?>) field.get(null));
        }

        assertThat(ran).isEqualTo(new TreeSet<>(RUN));
        assertThat(kinds(graph, HELPER)).containsAllEntriesOf(Map.of("byName", "empty", "byStore", "empty"));
    }

    /** A reader takes a dead call as one without a target, so no edge of the graph may say otherwise. */
    @Test
    void aCallWithoutATargetHasOneKindAndNoEdge() throws IOException {
        final Map<String, Map<Integer, Set<String>>> edges = ObjectMethodsGraphTest.sites(graph);
        final Set<String> sites = new TreeSet<>();
        int dead = 0;
        for (final String[] row : rows(graph)) {
            if (row[0].startsWith(DRIVER) && row[3].startsWith(HELPER)) {
                final String site = row[0] + "@" + row[1];
                assertThat(sites.add(site)).as(site).isTrue();
                assertThat(edges.getOrDefault(row[0], Map.of())).as(site).doesNotContainKey(Integer.parseInt(row[1]));
                dead += "dead".equals(row[2]) ? 1 : 0;
            }
        }
        assertThat(dead).isEqualTo(7);
    }

    @Test
    void aLibraryCalleeIsMarkedNativeWhenItsOwnLibraryLeavesTheCode() throws IOException {
        final Path library = VarHandleGraphTest.compile(root.resolve("lib"), "lib", LIBRARY);
        final Path user = VarHandleGraphTest.compile(root.resolve("user"), "fixture", USER, "-cp", library.toString());
        final Path out = analyse(user, List.of(library), "wrappers");

        final Set<String> marked = new TreeSet<>();
        final Set<String> incomplete = new TreeSet<>();
        for (final String[] row : rows(out)) {
            if (row[0].equals(DRIVER + "main([Ljava/lang/String;)V") && row[3].startsWith("lib/")) {
                final String callee = row[3].substring("lib/Driver#".length(), row[3].indexOf('('));
                if ("native".equals(row[2])) {
                    marked.add(callee);
                } else if ("passage".equals(row[2])) {
                    incomplete.add(callee);
                }
            }
        }
        assertThat(rows(out))
                .as("a client callee answers with its own sites")
                .noneMatch(row -> "native".equals(row[2]) && row[3].startsWith(DRIVER));
        assertThat(marked)
                .as("a native method, a wrapper of one and a call only a generated class can take")
                .containsExactly("down", "generated", "wrap");
        assertThat(incomplete)
                .as("every mark is also an incomplete passage, as are the calls that are no wrappers")
                .containsExactly("down", "generated", "jdk", "known", "port", "task", "wrap");
    }

    /** The kind of every row whose detail is a method of a class, by the method's name. */
    private static Map<String, String> kinds(final Path out, final String owner) throws IOException {
        final Map<String, String> kinds = new TreeMap<>();
        for (final String[] row : rows(out)) {
            if (row[0].startsWith(DRIVER) && row[3].startsWith(owner)) {
                final String name = row[3].substring(owner.length()).replaceAll("\\(.*", "");
                assertThat(kinds.put(name, row[2])).as(name).isIn(null, row[2]);
            }
        }
        return new HashMap<>(kinds);
    }

    private static List<String[]> rows(final Path out) throws IOException {
        return Files.readAllLines(out.resolve(CallGraphWriter.UNRESOLVED), StandardCharsets.UTF_8).stream()
                .map(row -> row.split("\t", -1))
                .toList();
    }

    private static Path analyse(final Path jar, final List<Path> libraries, final String name) throws IOException {
        final Path out = root.resolve(name);
        CallGraphRun.analyse(
                out,
                root.resolve(name + "-work"),
                jar,
                libraries,
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                OPTIONS,
                "fixture/Level#getServer()Lfixture/Driver$Server;",
                "fixture/Level#isClientSide()Z",
                List.of("client fixture", "format 1"));
        return out;
    }
}
