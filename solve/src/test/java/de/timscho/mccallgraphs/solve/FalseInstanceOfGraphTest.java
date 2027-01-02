package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The call sites behind an {@code instanceof} test that is false at the fixpoint ({@link FalseInstanceOf}): Tai-e with
 * the module's own plugin list on a fixture compiled in the test (the class {@code Gone} left out of the jar, so it is
 * phantom), the JDK analysed. A site guarded by a test of a type no object reaches is listed in
 * {@code false-instanceof.txt}; a site after a cast of null without a test, a site guarded by a test of an allocated
 * type, a site in the branch the false test takes, a site guarded by a test whose operand points to no object at all,
 * by a test of a {@code Throwable} type, of a phantom type, of a value whose class has a phantom ancestor or of a
 * fingerprint root's {@code Object} parameter are not.
 * A replay of the solved export writes the same graph, the file included.
 */
@SlowTest
class FalseInstanceOfGraphTest {

    private static final String FIXTURE = """
            package fixture;

            interface Task { void run(); }
            final class Guarded implements Task { public void run() { } }
            final class Kept implements Task { public void run() { } }
            class Level { }
            final class ClientLevel extends Level { }
            final class OtherLevel extends Level { }
            final class ServerLevel extends Level { }
            class Gone extends Level { }
            final class Child extends Gone { }
            final class Probe {
                void probe() {
                    Object self = this;
                    if (self instanceof Level) {
                        probed();
                    }
                }

                static void probed() { }
            }

            public final class Driver {
                public static void main(String[] args) {
                    Level level = args.length > 0 ? new ClientLevel() : new OtherLevel();
                    guarded(level);
                    negated(level);
                    allocated(level);
                    cast(null);
                    unknown(null);
                    switched(level, args.length);
                    caught(args.length);
                    phantomType(level);
                    phantomAncestor();
                    trapped(level, args.length);
                    reassigned(level, args.length);
                    parameter(level, args.length > 2, args.length);
                    implemented(level);
                    server();
                }

                static void guarded(Level level) {
                    if (level instanceof ServerLevel server) {
                        hurt(server, new Guarded());
                    }
                    after();
                }

                static void negated(Level level) {
                    if (!(level instanceof ServerLevel)) {
                        live();
                    } else {
                        dead();
                    }
                }

                static void allocated(Level level) {
                    if (level instanceof OtherLevel other) {
                        hurtOther(other, new Kept());
                    }
                }

                static void cast(Level level) {
                    ServerLevel server = (ServerLevel) level;
                    hurt(server, new Kept());
                }

                static void unknown(Level level) {
                    if (level instanceof ServerLevel server) {
                        hurt(server, new Kept());
                    }
                }

                static void switched(Level level, int k) {
                    if (level instanceof ServerLevel server) {
                        hurt(server, new Guarded());
                    }
                    switch (k) {
                        case 1 -> one();
                        case 2 -> two();
                        default -> other();
                    }
                }

                static void caught(int k) {
                    try {
                        fail(k);
                    } catch (Exception e) {
                        if (e instanceof InterruptedException) {
                            interrupted();
                        }
                    }
                }

                static void phantomType(Level level) {
                    if (level instanceof Gone) {
                        gone();
                    }
                }

                static void phantomAncestor() {
                    Object value = new Child();
                    if (value instanceof Level) {
                        base();
                    }
                }

                static void rooted(Object value) {
                    if (value instanceof ServerLevel server) {
                        hurt(server, new Kept());
                    }
                }

                static void trapped(Level level, int k) {
                    try {
                        if (level instanceof ServerLevel server) {
                            hurt(server, new Guarded());
                        }
                        fail(k);
                    } catch (RuntimeException e) {
                        handled();
                    }
                }

                static void reassigned(Level level, int k) {
                    boolean server = level instanceof ServerLevel;
                    if (k > 1) {
                        server = true;
                    }
                    if (server) {
                        overwritten();
                    }
                }

                static void parameter(Level level, boolean server, int k) {
                    if (k > 1) {
                        server = level instanceof ServerLevel;
                    }
                    if (server) {
                        passed();
                    }
                }

                static void implemented(Level level) {
                    if (level instanceof Task) {
                        task();
                    }
                }

                static void fail(int k) {
                    if (k > 3) {
                        throw new IllegalStateException();
                    }
                }

                static void hurt(ServerLevel server, Task task) { task.run(); }
                static void hurtOther(OtherLevel level, Task task) { task.run(); }
                static void one() { }
                static void two() { }
                static void other() { }
                static void after() { }
                static void live() { }
                static void dead() { }
                static void interrupted() { }
                static void gone() { }
                static void base() { }
                static void handled() { }
                static void overwritten() { }
                static void passed() { }
                static void task() { }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String MAIN = "fixture.Driver";
    private static final String BASE_OPTIONS =
            "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;";
    private static final String SERVER_GETTER = "fixture/Driver#server()Lfixture/Driver$Server;";
    private static final List<String> KEY = List.of("client fixture", "format 1");

    private static final String DRIVER = "fixture/Driver#";
    private static final String HURT = DRIVER + "hurt(Lfixture/ServerLevel;Lfixture/Task;)V";
    private static final String HURT_OTHER = DRIVER + "hurtOther(Lfixture/OtherLevel;Lfixture/Task;)V";
    private static final String GUARDED_INIT = "fixture/Guarded#<init>()V";
    private static final String GUARDED = DRIVER + "guarded(Lfixture/Level;)V";
    private static final String NEGATED = DRIVER + "negated(Lfixture/Level;)V";
    private static final String ALLOCATED = DRIVER + "allocated(Lfixture/Level;)V";
    private static final String CAST = DRIVER + "cast(Lfixture/Level;)V";
    private static final String UNKNOWN = DRIVER + "unknown(Lfixture/Level;)V";
    private static final String SWITCHED = DRIVER + "switched(Lfixture/Level;I)V";
    private static final String CAUGHT = DRIVER + "caught(I)V";
    private static final String PHANTOM_TYPE = DRIVER + "phantomType(Lfixture/Level;)V";
    private static final String PHANTOM_ANCESTOR = DRIVER + "phantomAncestor()V";
    private static final String ROOTED = DRIVER + "rooted(Ljava/lang/Object;)V";
    private static final String TRAPPED = DRIVER + "trapped(Lfixture/Level;I)V";
    private static final String REASSIGNED = DRIVER + "reassigned(Lfixture/Level;I)V";
    private static final String PARAMETER = DRIVER + "parameter(Lfixture/Level;ZI)V";
    private static final String IMPLEMENTED = DRIVER + "implemented(Lfixture/Level;)V";
    private static final String PROBE = "fixture/Probe#probe()V";
    private static final List<String> ROOTS = List.of(ROOTED, PROBE);

    @TempDir
    static Path root;

    private static Path out = Path.of("");
    private static Path jar = Path.of("");
    private static String options = BASE_OPTIONS;
    private static Map<String, Map<Integer, Set<String>>> graph = Map.of();

    @BeforeAll
    static void analyse() throws IOException {
        out = root.resolve("graph");
        final Path fixture = root.resolve("fixture");
        VarHandleGraphTest.compile(fixture, "fixture", FIXTURE);
        final Path classes = fixture.resolve("classes");
        Files.delete(classes.resolve("fixture/Gone.class"));
        jar = ObjectMethodsGraphTest.jar(classes, root.resolve("phantom.jar"));
        options = BASE_OPTIONS + ObjectMethodsGraphTest.modulePlugins();
        CallGraphRun.analyse(
                out,
                root.resolve("work"),
                jar,
                List.of(),
                MAIN,
                List.of(),
                ROOTS,
                List.of(),
                options,
                SERVER_GETTER,
                KEY);
        graph = ObjectMethodsGraphTest.sites(out);
    }

    @Test
    void listsTheSiteATestOfAnUnallocatedTypeGuardsAndNoOther() throws IOException {
        assertThat(bciOf(GUARDED, GUARDED_INIT))
                .as("the branch allocates a task, whose constructor call it holds")
                .isNotNegative();
        assertThat(rows())
                .as("the calls in the branch of the false tests, the call in the else branch of the negation and"
                        + " the call behind a test of a root's receiver; a switch's default case and a handler are"
                        + " reached")
                .containsExactlyInAnyOrder(
                        GUARDED + "\t" + bciOf(GUARDED, HURT),
                        GUARDED + "\t" + bciOf(GUARDED, GUARDED_INIT),
                        NEGATED + "\t" + bciOf(NEGATED, DRIVER + "dead()V"),
                        SWITCHED + "\t" + bciOf(SWITCHED, HURT),
                        SWITCHED + "\t" + bciOf(SWITCHED, GUARDED_INIT),
                        TRAPPED + "\t" + bciOf(TRAPPED, HURT),
                        TRAPPED + "\t" + bciOf(TRAPPED, GUARDED_INIT),
                        PROBE + "\t" + bciOf(PROBE, "fixture/Probe#probed()V"));
        assertThat(Files.readString(out.resolve(CallGraphWriter.SUMMARY), StandardCharsets.UTF_8))
                .contains("false-instanceof 8\n");
    }

    /**
     * A handler is reached from the statements of its range; a result variable with another definition, a parameter
     * holding a test result on one path only and a test of an interface stay undecided.
     */
    @Test
    void keepsAHandlerAReassignedResultAParameterAndAnInterfaceTest() throws IOException {
        assertThat(callers()).doesNotContain(REASSIGNED, PARAMETER, IMPLEMENTED);
        assertThat(bciOf(TRAPPED, DRIVER + "handled()V"))
                .as("the handler of the range keeps its call")
                .isNotNegative();
        assertThat(bciOf(REASSIGNED, DRIVER + "overwritten()V")).isNotNegative();
        assertThat(bciOf(PARAMETER, DRIVER + "passed()V")).isNotNegative();
        assertThat(bciOf(IMPLEMENTED, DRIVER + "task()V")).isNotNegative();
    }

    @Test
    void keepsTheSitesTheFalseTestDoesNotGuard() {
        assertThat(bciOf(GUARDED, DRIVER + "after()V"))
                .as("the call after the test's branch keeps its target")
                .isNotNegative();
        assertThat(bciOf(NEGATED, DRIVER + "live()V"))
                .as("the branch the false test takes keeps its target")
                .isNotNegative();
        assertThat(bciOf(SWITCHED, DRIVER + "other()V"))
                .as("the switch's default case keeps its target")
                .isNotNegative();
    }

    @Test
    void keepsACastOfNullATestOfAnAllocatedTypeAndATestOfAValueWithoutObjects() throws IOException {
        assertThat(callers()).doesNotContain(CAST, ALLOCATED, UNKNOWN);
        assertThat(bciOf(CAST, HURT))
                .as("the call after the cast of null has its target")
                .isNotNegative();
        assertThat(bciOf(ALLOCATED, HURT_OTHER)).isNotNegative();
        assertThat(bciOf(UNKNOWN, HURT)).isNotNegative();
    }

    /**
     * A caught exception may be one the analysis does not model (an implicit or native one), so a test of a
     * {@code Throwable} type stays undecided; a phantom type's subtypes and a phantom ancestor's supertypes are
     * unknown, so a test of a phantom type, or of a value whose class extends a phantom class, stays undecided too.
     */
    @Test
    void keepsTheSitesOfAThrowableTestAPhantomTypeTestAndAValueWithAPhantomAncestor() throws IOException {
        assertThat(callers()).doesNotContain(CAUGHT, PHANTOM_TYPE, PHANTOM_ANCESTOR);
        assertThat(bciOf(CAUGHT, DRIVER + "interrupted()V")).isNotNegative();
        assertThat(bciOf(PHANTOM_TYPE, DRIVER + "gone()V")).isNotNegative();
        assertThat(bciOf(PHANTOM_ANCESTOR, DRIVER + "base()V")).isNotNegative();
    }

    /**
     * A root's parameter receives a mock object of its declared type, which stands for a value of any subtype, so a
     * test of the parameter stays undecided even though the mock's own type is no subtype of the tested one.
     */
    @Test
    void keepsTheSiteATestOfARootsObjectParameterGuards() throws IOException {
        assertThat(callers()).doesNotContain(ROOTED);
        assertThat(bciOf(ROOTED, HURT))
                .as("the call behind the test of the root's parameter keeps its target")
                .isNotNegative();
    }

    @Test
    void aReplayOfTheSolvedExportWritesTheSameGraphByteForByte() throws IOException {
        final Path replayed = root.resolve("replayed/graph");
        Files.createDirectories(replayed.getParent());
        CallGraphRun.replay(
                replayed,
                SolvedExports.of(out),
                root.resolve("replay-work"),
                jar,
                List.of(),
                MAIN,
                List.of(),
                ROOTS,
                options,
                KEY);
        final NavigableMap<String, String> expected = files(out);
        assertThat(expected).containsKey(CallGraphWriter.FALSE_INSTANCEOF);
        assertThat(files(replayed)).as("the replayed graph directory").isEqualTo(expected);
    }

    private static List<String> rows() throws IOException {
        return Files.readAllLines(out.resolve(CallGraphWriter.FALSE_INSTANCEOF), StandardCharsets.UTF_8);
    }

    private static List<String> callers() throws IOException {
        final List<String> callers = new ArrayList<>();
        for (final String row : rows()) {
            callers.add(row.substring(0, row.indexOf('\t')));
        }
        return callers;
    }

    /** The bytecode index of the caller's site that has the callee as a target; -1 if none. */
    private static int bciOf(final String caller, final String callee) {
        for (final Map.Entry<Integer, Set<String>> site :
                graph.getOrDefault(caller, Map.of()).entrySet()) {
            if (site.getValue().contains(callee)) {
                return site.getKey();
            }
        }
        return -1;
    }

    /** Every file of a directory by name, its bytes as ISO-8859-1 text, so equal maps mean equal bytes. */
    private static NavigableMap<String, String> files(final Path directory) throws IOException {
        final NavigableMap<String, String> files = new TreeMap<>();
        try (Stream<Path> list = Files.list(directory)) {
            for (final Path file : list.toList()) {
                files.put(
                        file.getFileName().toString(),
                        new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1));
            }
        }
        return files;
    }
}
