package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.config.LoggerConfigs;

/**
 * Tai-e on a fixture with and without the option {@link CallGraphRun#INSTANCE_OF_FOLD_OPTION}: the result with it is
 * the one without it but for the branches of the folded tests and what only they reach, it holds every call the fixture
 * makes on the JVM, and a replay of its export writes it again.
 */
@SlowTest
class InstanceOfFoldGraphTest {

    private static final String FIXTURE = """
            package fixture;

            class Level {
                private final boolean client;
                Level(boolean client) { this.client = client; }
                boolean isClientSide() { return this.client; }
                Driver.Server getServer() { return null; }
            }
            final class ClientLevel extends Level { ClientLevel() { super(true); } }
            class ServerLevel extends Level { ServerLevel() { super(false); } }
            class RealLevel extends Level { RealLevel(boolean client) { super(client); } }

            public final class Driver {
                static class Server { }

                public static void main(String[] args) {
                    Level level = args.length > 5 ? new RealLevel(true) : new ClientLevel();
                    if (!level.isClientSide()) { server(); }
                    positive(level);
                    negated(level);
                    both(level, args.length);
                    both(level, 3);
                    stored(level);
                    array(new ServerLevel[1]);
                    real(new RealLevel(true));
                    positive(null);
                    guarded(level, args.length);
                    switched(level);
                    integrated(level);
                }

                static void positive(Object level) {
                    if (level instanceof ServerLevel found) { positiveDead(found); }
                    positiveLive();
                }

                static void negated(Object level) {
                    if (!(level instanceof ServerLevel)) { negatedLive(); } else { negatedDead(); }
                }

                static void both(Object level, int k) {
                    if (k > 1 && level instanceof ServerLevel && k < 9) { bothDead(); }
                    if (k > 1 || level instanceof ServerLevel) { eitherLive(); }
                }

                static void stored(Object level) {
                    boolean result = level instanceof ServerLevel;
                    if (result) { storedKept(); }
                }

                static void array(Object levels) {
                    if (levels instanceof ServerLevel[]) { arrayLive(); }
                }

                static void real(Object level) {
                    if (level instanceof RealLevel) { realLive(); }
                }

                static void guarded(Object level, int k) {
                    try {
                        if (level instanceof ServerLevel) { guardedDead(); }
                        guardedLive(k);
                    } catch (IllegalStateException e) {
                        handled();
                    }
                }

                static void switched(Object level) {
                    switch (level) {
                        case ServerLevel found -> switchedKept(found);
                        default -> switchedLive();
                    }
                }

                static void integrated(Object value) {
                    if (value instanceof Server) { integratedDead(); }
                }

                static void server() { }
                static void positiveDead(ServerLevel level) { onlyDead(); }
                static void onlyDead() { }
                static void positiveLive() { }
                static void negatedLive() { }
                static void negatedDead() { }
                static void bothDead() { }
                static void eitherLive() { }
                static void storedKept() { }
                static void arrayLive() { }
                static void realLive() { }
                static void guardedDead() { }
                static void guardedLive(int k) { if (k == 0) { throw new IllegalStateException(); } }
                static void handled() { }
                static void switchedKept(ServerLevel level) { }
                static void switchedLive() { }
                static void integratedDead() { }
            }
            """;

    private static final String DRIVER = "fixture/Driver#";
    private static final String MAIN = "fixture.Driver";
    private static final String GETTER = "fixture/Level#isClientSide()Z";
    private static final String SERVER_GETTER = "fixture/Level#getServer()Lfixture/Driver$Server;";
    private static final String BASE =
            "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;plugins:["
                    + CallGraphEntries.class.getName() + "," + NoServerPlugin.class.getName() + ","
                    + CallGraphDump.class.getName() + "]";
    private static final String FOLD = BASE + ";instance-of-fold:true";
    private static final String VERIFY = BASE + ";instance-of-fold:verify";
    private static final String ALLOCATING_FIXTURE =
            FIXTURE.replace("integrated(level);", """
                    integrated(level);
                            run(new ServerLevel(), new ServerPlayer(), new FakePlayer(), new Player(), args.length > 9);
                    """).replace("static void server() { }", """
                    static void server() { }
                        static class Player { void tick() { playerTick(); } }
                        static class ServerPlayer extends Player {
                            ServerPlayer() { made(); }
                            @Override void tick() { serverTick(); }
                        }
                        static class FakePlayer extends ServerPlayer { @Override void tick() { fakeTick(); } }
                        static void run(Level level, ServerPlayer server, Player fake, Player real, boolean first) {
                            level.isClientSide();
                            Player any = first ? server : first ? fake : real;
                            any.tick();
                            if (any instanceof ServerPlayer) { playerArm(); }
                        }
                        static void made() { }
                        static void playerTick() { }
                        static void serverTick() { }
                        static void fakeTick() { }
                        static void playerArm() { }
                    """);
    private static final String TYPES = FOLD + ";instanceless-types:[fixture/Driver$ServerPlayer]";
    private static final List<String> KEY = List.of("client fixture", "format 1");
    /** The methods the fold takes out: the arms of the folded tests, and what only they reach. */
    private static final Set<String> REMOVED = Set.of(
            DRIVER + "positiveDead(Lfixture/ServerLevel;)V",
            DRIVER + "onlyDead()V",
            DRIVER + "negatedDead()V",
            DRIVER + "bothDead()V",
            DRIVER + "guardedDead()V",
            DRIVER + "integratedDead()V");

    @TempDir
    static Path root;

    private static Path jar = Path.of("");
    private static Path base = Path.of("");
    private static Path fold = Path.of("");

    @BeforeAll
    static void solveBoth() throws IOException {
        jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        base = analyse(jar, "base", BASE);
        fold = analyse(jar, "fold", FOLD);
    }

    @Test
    void theFoldRemovesOnlyTheArmsOfTheFoldedTestsAndWhatOnlyTheyReach() throws IOException {
        final Set<String> removed = edges(base);
        removed.removeAll(edges(fold));

        assertThat(edges(base)).as("no edge is added").containsAll(edges(fold));
        assertThat(removed.stream()
                        .map(edge -> edge.substring(edge.lastIndexOf(' ') + 1))
                        .collect(Collectors.toSet()))
                .isEqualTo(REMOVED);
    }

    /** A stored result, an array test, a pattern switch, a test of a class with a client constructor. */
    @Test
    void keepsTheTestsThatAreNotFolded() throws IOException {
        assertThat(callees(fold))
                .contains(
                        DRIVER + "storedKept()V",
                        DRIVER + "arrayLive()V",
                        DRIVER + "realLive()V",
                        DRIVER + "switchedKept(Lfixture/ServerLevel;)V",
                        DRIVER + "handled()V");
    }

    /** Runs the fixture: the methods it calls are marked by a copy of the source that records them. */
    @Test
    void everyMethodTheFixtureCallsOnTheJvmIsInTheResult() throws Exception {
        final String recording = FIXTURE.replaceAll(
                "static void (\\w+)\\(([^)]*)\\) \\{", "static void $1($2) { Calls.SEEN.add(\"$1\");");
        final Path recorder = VarHandleGraphTest.compile(
                root.resolve("recorder"),
                "fixture",
                recording.replace(
                        "public final class Driver {",
                        "final class Calls { static final java.util.Set<String> SEEN = new java.util.TreeSet<>();"
                                + " static String seen() { return String.join(\",\", SEEN); } }\n"
                                + "public final class Driver {\n"
                                + "public static String record() { main(new String[0]);"
                                + " main(new String[6]); return Calls.seen(); }"));
        final String seen;
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {recorder.toUri().toURL()})) {
            seen = (String) loader.loadClass(MAIN).getMethod("record").invoke(null);
        }
        final Set<String> reached = callees(fold).stream()
                .filter(callee -> callee.startsWith(DRIVER))
                .map(callee -> callee.substring(DRIVER.length(), callee.indexOf('(')))
                .collect(Collectors.toCollection(TreeSet::new));
        reached.add("main");

        assertThat(List.of(seen.split(",")))
                .contains("positiveLive", "negatedLive", "eitherLive", "arrayLive", "realLive", "handled")
                .isSubsetOf(reached);
    }

    @Test
    void theVerifyModeWritesTheSameGraph() throws IOException {
        assertThat(edges(analyse(jar, "verify", VERIFY))).isEqualTo(edges(fold));
    }

    /** Without the named type only the level is dropped; with it the players too, and the sites are listed. */
    @Test
    void dropsTheAllocationsOfTheClassesWithoutAnInstanceAndListsThem() throws IOException {
        final Path client = VarHandleGraphTest.compile(root.resolve("allocating"), "fixture", ALLOCATING_FIXTURE);
        final Path without = analyse(client, "allocating-fold", FOLD);
        final Path with = analyse(client, "allocating-types", TYPES);
        final Set<String> dropped = callees(without);
        dropped.removeAll(callees(with));

        assertThat(edges(without)).as("no edge is added").containsAll(edges(with));
        assertThat(dropped)
                .containsExactlyInAnyOrder(
                        DRIVER + "made()V",
                        DRIVER + "serverTick()V",
                        DRIVER + "fakeTick()V",
                        DRIVER + "playerArm()V",
                        "fixture/Driver$ServerPlayer#tick()V",
                        "fixture/Driver$FakePlayer#tick()V",
                        "fixture/Driver$ServerPlayer#<init>()V",
                        "fixture/Driver$FakePlayer#<init>()V");
        assertThat(callees(with)).contains(DRIVER + "playerTick()V");
        assertThat(droppedTypes(without)).containsExactly("fixture/ServerLevel");
        assertThat(droppedTypes(with))
                .containsExactly("fixture/Driver$FakePlayer", "fixture/Driver$ServerPlayer", "fixture/ServerLevel");
        assertThat(droppedTypes(base)).isEmpty();
        assertThat(droppedTypes(analyse(client, "allocating-base", BASE))).isEmpty();
    }

    /** A replay lists the dropped allocations of the named type again. */
    @Test
    void aReplayListsTheDroppedAllocationsAgain() throws IOException {
        final Path client = VarHandleGraphTest.compile(root.resolve("listing"), "fixture", ALLOCATING_FIXTURE);
        final Path out = analyse(client, "listing-types", TYPES);
        final Path work = root.resolve("listing-work");
        final Path replayed = root.resolve("listing-replayed/graph");
        Files.createDirectories(replayed.getParent());
        CallGraphRun.replay(
                replayed,
                SolvedExports.of(out),
                work,
                CallGraphRun.folded(client, work, List.of(), TYPES, SERVER_GETTER, GETTER),
                List.of(),
                MAIN,
                List.of(),
                List.of(),
                TYPES,
                KEY);

        assertThat(edges(replayed)).isEqualTo(edges(out));
        assertThat(replayed.resolve(CallGraphWriter.NO_SERVER))
                .hasSameTextualContentAs(out.resolve(CallGraphWriter.NO_SERVER), StandardCharsets.UTF_8);
    }

    /** A constructor reference makes an object no allocation makes: the verify mode refuses that of a named type. */
    @Test
    void theVerifyModeRefusesAnObjectOfANamedClass(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        final Path broken = VarHandleGraphTest.compile(
                refused.resolve("broken"),
                "fixture",
                ALLOCATING_FIXTURE.replace(
                        "array(new ServerLevel[1]);",
                        "java.util.function.Supplier<Player> made = ServerPlayer::new; made.get().tick();"));

        assertThatThrownBy(() -> analyse(
                        broken,
                        refused,
                        "named-verify",
                        TYPES.replace("instance-of-fold:true", "instance-of-fold:verify")))
                .hasStackTraceContaining("the instanceof tests of fixture/Driver$ServerPlayer are folded to false");
        LoggerConfigs.reconfigure();
    }

    /** Entry code that builds the class the premise excludes: the verify mode refuses the run. */
    @Test
    void theVerifyModeRefusesAnObjectOfAFoldedClass(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        final Path broken = VarHandleGraphTest.compile(
                refused.resolve("broken"),
                "fixture",
                FIXTURE.replace(
                        "array(new ServerLevel[1]);",
                        "java.util.function.Supplier<Level> made = ServerLevel::new; positive(made.get());"));

        assertThatThrownBy(() -> analyse(broken, refused, "broken-verify", VERIFY))
                .hasStackTraceContaining("the instanceof tests of fixture/ServerLevel are folded to false");
        // The failed analysis leaves its log file appender attached; reset its logging so a later analysis in this
        // JVM closes its own log file when it finishes.
        LoggerConfigs.reconfigure();
    }

    /**
     * Every removed edge lies in an arm of a folded test or in a method no edge reaches any more; the row of the
     * stored result stays.
     */
    @Test
    void theRowsOfTheFoldAreRowsOfTheBaseAndTheStoredResultKeepsItsRow() throws IOException {
        final List<String> rows = rows(fold);

        assertThat(rows(base)).containsAll(rows);
        assertThat(rows).anyMatch(row -> row.startsWith(DRIVER + "stored(Ljava/lang/Object;)V\t"));
        assertThat(rows).noneMatch(row -> row.startsWith(DRIVER + "positive(Ljava/lang/Object;)V\t"));
        assertThat(rows(base)).anyMatch(row -> row.startsWith(DRIVER + "positive(Ljava/lang/Object;)V\t"));
    }

    @Test
    void aReplayOfTheExportWritesTheSameGraph() throws IOException {
        final Path work = root.resolve("replay-work");
        final Path replayed = root.resolve("replayed/graph");
        Files.createDirectories(replayed.getParent());
        CallGraphRun.replay(
                replayed,
                SolvedExports.of(fold),
                work,
                CallGraphRun.folded(jar, work, List.of(), FOLD, SERVER_GETTER, GETTER),
                List.of(),
                MAIN,
                List.of(),
                List.of(),
                FOLD,
                KEY);

        assertThat(edges(replayed)).isEqualTo(edges(fold));
        assertThat(replayed.resolve(CallGraphWriter.FALSE_INSTANCEOF))
                .hasSameTextualContentAs(fold.resolve(CallGraphWriter.FALSE_INSTANCEOF), StandardCharsets.UTF_8);
    }

    /**
     * At every call of the original client in a method the main method reaches: a call of a folded arm is dead, and any
     * other call has the answer it had.
     */
    @Test
    void exactlyTheCallsOfTheFoldedArmsAreDead() throws IOException {
        final Map<String, Set<String>> before = answers(base);
        final Map<String, Set<String>> after = answers(fold);
        final Set<String> pruned = new TreeSet<>();
        int live = 0;
        try (BciIndex original = new BciIndex(jar)) {
            for (final String member : List.of(
                    "main([Ljava/lang/String;)V",
                    "positive(Ljava/lang/Object;)V",
                    "negated(Ljava/lang/Object;)V",
                    "both(Ljava/lang/Object;I)V",
                    "guarded(Ljava/lang/Object;I)V",
                    "integrated(Ljava/lang/Object;)V",
                    "real(Ljava/lang/Object;)V",
                    "array(Ljava/lang/Object;)V",
                    "stored(Ljava/lang/Object;)V")) {
                final String caller = DRIVER + member;
                for (final BciIndex.Site call : Objects.requireNonNull(original.sites("fixture/Driver", member))) {
                    final String site = caller + "@" + call.bci();
                    final String callee = DRIVER + call.key();
                    if (REMOVED.contains(callee) || call.key().equals("server()V")) {
                        pruned.add(callee);
                        assertThat(after.get(site)).as(callee).containsExactly("dead");
                    } else {
                        live++;
                        assertThat(after.get(site)).as(callee).isEqualTo(before.get(site));
                        // The fold of the getter takes its tested calls out of both clients; every other call has an
                        // answer.
                        assertThat(after.containsKey(site) || call.key().equals("isClientSide()Z"))
                                .as(callee)
                                .isTrue();
                    }
                }
            }
        }

        assertThat(pruned)
                .contains(
                        DRIVER + "positiveDead(Lfixture/ServerLevel;)V",
                        DRIVER + "negatedDead()V",
                        DRIVER + "bothDead()V",
                        DRIVER + "guardedDead()V",
                        DRIVER + "integratedDead()V",
                        DRIVER + "server()V");
        assertThat(live).isPositive();
        assertThat(rows(fold, "dead"))
                .as("the folded call of the getter runs")
                .noneMatch(row -> row.startsWith(DRIVER + "main(") && row.contains("isClientSide"));
    }

    /** The fold adds a dead row only where the folded client has no such call any more. */
    @Test
    void noSiteTheFoldedClientStillHasBecomesDead() throws IOException {
        final Set<String> added = rows(fold, "dead");
        added.removeAll(rows(base, "empty"));
        assertThat(added).isNotEmpty();
        try (BciIndex kept = new BciIndex(root.resolve("fold-work").resolve(ClientSideFold.JAR))) {
            for (final String row : added) {
                final String[] fields = row.split("\t", -1);
                final int hash = fields[0].indexOf('#');
                assertThat(kept.sites(fields[0].substring(0, hash), fields[0].substring(hash + 1)))
                        .as(row)
                        .noneMatch(site -> site.bci() == Integer.parseInt(fields[1]));
            }
        }
        assertThat(edges(fold))
                .noneMatch(edge -> added.stream()
                        .anyMatch(row -> edge.startsWith(row.split("\t", -1)[0] + "@" + row.split("\t", -1)[1] + " ")));
    }

    /** What a graph answers at each site, {@code caller@bci}: its callees or, without one, why there is none. */
    private static Map<String, Set<String>> answers(final Path out) throws IOException {
        final Map<String, Set<String>> answers = new TreeMap<>();
        ObjectMethodsGraphTest.sites(out)
                .forEach((caller, sites) ->
                        sites.forEach((bci, callees) -> answers.put(caller + "@" + bci, new TreeSet<>(callees))));
        for (final String row : Files.readAllLines(out.resolve(CallGraphWriter.UNRESOLVED), StandardCharsets.UTF_8)) {
            final String[] fields = row.split("\t", -1);
            answers.computeIfAbsent(fields[0] + "@" + fields[1], site -> new TreeSet<>())
                    .add(fields[2]);
        }
        return answers;
    }

    /** The rows of a kind, without the kind. */
    private static Set<String> rows(final Path out, final String kind) throws IOException {
        return Files.readAllLines(out.resolve(CallGraphWriter.UNRESOLVED), StandardCharsets.UTF_8).stream()
                .filter(row -> row.contains("\t" + kind + "\t"))
                .map(row -> row.replace("\t" + kind + "\t", "\t"))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static List<String> rows(final Path out) throws IOException {
        return Files.readAllLines(out.resolve(CallGraphWriter.FALSE_INSTANCEOF), StandardCharsets.UTF_8);
    }

    private static Set<String> droppedTypes(final Path out) throws IOException {
        return Files.readAllLines(out.resolve(CallGraphWriter.NO_SERVER), StandardCharsets.UTF_8).stream()
                .map(row -> row.substring(row.lastIndexOf('\t') + 1))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Path analyse(final Path client, final String name, final String options) throws IOException {
        return analyse(client, root, name, options);
    }

    private static Path analyse(final Path client, final Path directory, final String name, final String options)
            throws IOException {
        final Path out = directory.resolve(name);
        CallGraphRun.analyse(
                out,
                directory.resolve(name + "-work"),
                client,
                List.of(),
                MAIN,
                List.of(),
                List.of(),
                List.of(),
                options,
                SERVER_GETTER,
                GETTER,
                KEY);
        return out;
    }

    /** The edges of a graph, {@code caller@bci callee}: the bytecode index shows that no site moved. */
    private static Set<String> edges(final Path out) throws IOException {
        final Set<String> edges = new TreeSet<>();
        for (final Map.Entry<String, Map<Integer, Set<String>>> caller :
                ObjectMethodsGraphTest.sites(out).entrySet()) {
            caller.getValue()
                    .forEach((bci, callees) ->
                            callees.forEach(callee -> edges.add(caller.getKey() + "@" + bci + " " + callee)));
        }
        return edges;
    }

    private static Set<String> callees(final Path out) throws IOException {
        return edges(out).stream()
                .map(edge -> edge.substring(edge.lastIndexOf(' ') + 1))
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
