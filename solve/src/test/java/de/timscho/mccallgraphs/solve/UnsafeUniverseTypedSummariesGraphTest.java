package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.InstanceField;
import pascal.taie.analysis.pta.core.cs.element.StaticField;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;

/**
 * Option {@code unsafe-universe-typed-summaries} of {@link VarHandlePlugin} (with {@code unsafe-offset-universe} and
 * {@code unsafe-sun-misc-offsets}): an object's universe stored summary is split by the declared type of its linked
 * universe fields, and the stored values flow into each through that type's filter. The fixture's coarse store applies
 * one value variable that holds a {@code Waiter}, a {@code Listener}, an object that is both, a task, a string and an
 * array on a base that holds a {@code Node} (universe fields of types {@code Waiter}, {@code Listener} and
 * {@code Object}), a {@code Pair} (two {@code Waiter} fields, one {@code Listener} field) and a {@code Lazy}, none of
 * whose fields is in the universe at first. The task {@code Late}, loaded from {@code Node.value}, reaches the offset
 * sites of {@code Node.task} (a new type on an object with summaries) and of {@code Lazy.NAME}: NAME is {@code l}
 * ({@code Lazy.l} joins, the accesses kept on {@code Lazy} are applied), or {@code missing} (the rule stands down
 * then).
 * The exact claim: every variable, field, static field and call edge holds the same facts with and without the option;
 * with it, each summary holds only the objects of its type.
 */
@SlowTest
class UnsafeUniverseTypedSummariesGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import sun.misc.Unsafe;

            interface Task { void run(); }

            interface Waiter { }

            interface Listener { }

            final class Stored implements Task { public void run() { } }

            final class Waiting implements Waiter { }

            final class Hearing implements Listener { }

            final class Both implements Waiter, Listener { }

            final class Node { Waiter waiter; Listener listener; Object value; Task task; Object free; }

            final class Pair { Waiter first; Waiter second; Listener heard; }

            final class Lazy { Listener l; Object m; }

            final class Late implements Task {
                public void run() {
                    try {
                        Driver.offset = Driver.unsafe.objectFieldOffset(Node.class.getDeclaredField("task"));
                        Driver.offset = Driver.unsafe.objectFieldOffset(Lazy.class.getDeclaredField("NAME"));
                    } catch (NoSuchFieldException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }

            public final class Driver {
                static Unsafe unsafe;
                static long offset;
                static Object loaded;

                public static void main(String[] args) throws Exception {
                    offset = unsafe.objectFieldOffset(Node.class.getDeclaredField("waiter"));
                    offset = unsafe.objectFieldOffset(Node.class.getDeclaredField("listener"));
                    offset = unsafe.objectFieldOffset(Node.class.getDeclaredField("value"));
                    offset = unsafe.objectFieldOffset(Pair.class.getDeclaredField("first"));
                    offset = unsafe.objectFieldOffset(Pair.class.getDeclaredField("second"));
                    offset = unsafe.objectFieldOffset(Pair.class.getDeclaredField("heard"));
                    Node node = new Node();
                    Object[] bases = { node, new Pair(), new Lazy() };
                    Object[] values = { new Waiting(), new Hearing(), new Both(), new Stored(), new Late(), "text",
                            new Object[0] };
                    store(bases[0], values[0]);
                    loaded = load(bases[0]);
                    ((Task) node.value).run();
                    server();
                }

                static void store(Object base, Object value) {
                    unsafe.putObject(base, offset, value);
                }

                static Object load(Object base) {
                    return unsafe.getObject(base, offset);
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;"
            + "reflection-inference:string-constant;reflection-members:true;";

    private static final String UNIVERSE = "unsafe-sun-misc-offsets:true;unsafe-offset-universe:true;";

    private static final String TYPED = "unsafe-universe-typed-summaries:true;";

    private static final String STAND_DOWN = "unsafe-offset-universe stands down";

    private static final String STORED_SUMMARY = "CoarseUniverseStoredSummary";

    /** A variable the analysis generates, by its name and number. */
    private static final Pattern GENERATED = Pattern.compile("%([A-Za-z]+)[0-9]+");

    private static final String WAITER = "fixture.Waiter";
    private static final String LISTENER = "fixture.Listener";
    private static final String TASK = "fixture.Task";
    private static final String OBJECT = "java.lang.Object";
    private static final String WAITING = "fixture.Waiting";
    private static final String HEARING = "fixture.Hearing";
    private static final String BOTH = "fixture.Both";
    private static final String STORED = "fixture.Stored";
    private static final String LATE = "fixture.Late";
    private static final String NODE = "fixture.Node";
    private static final String PAIR = "fixture.Pair";
    private static final String LAZY = "fixture.Lazy";

    @TempDir
    static Path root;

    /** The facts of each run: variables, fields, static fields and call edges, as texts. */
    private static Map<String, Set<String>> plain = Map.of();

    private static Map<String, Set<String>> typed = Map.of();
    private static Map<String, Set<String>> plainDown = Map.of();
    private static Map<String, Set<String>> typedDown = Map.of();

    /** Per class of an object with a universe stored summary, per summary type, the types of the objects it holds. */
    private static Map<String, Map<String, Set<String>>> plainSummaries = Map.of();

    private static Map<String, Map<String, Set<String>>> typedSummaries = Map.of();
    private static Map<String, Map<String, Set<String>>> typedDownSummaries = Map.of();

    private static final List<String> typedLines = new ArrayList<>();
    private static final List<String> typedDownLines = new ArrayList<>();
    private static final List<String> plainDownLines = new ArrayList<>();

    @BeforeAll
    static void analyse() throws IOException {
        final Path joined =
                VarHandleGraphTest.compile(root.resolve("source-l"), "fixture", FIXTURE.replace("NAME", "l"));
        final Path down = VarHandleGraphTest.compile(
                root.resolve("source-missing"), "fixture", FIXTURE.replace("NAME", "missing"));
        plain = run(joined, "plain", UNIVERSE, new ArrayList<>());
        plainSummaries = Summaries.taken();
        typed = run(joined, "typed", UNIVERSE + TYPED, typedLines);
        typedSummaries = Summaries.taken();
        plainDown = run(down, "plain-down", UNIVERSE, plainDownLines);
        typedDown = run(down, "typed-down", UNIVERSE + TYPED, typedDownLines);
        typedDownSummaries = Summaries.taken();
    }

    /** Analyses a fixture with the summary reader as the first plugin and reads its facts. */
    private static Map<String, Set<String>> run(
            final Path jar, final String name, final String rules, final List<String> lines) throws IOException {
        final String withPlugins = ObjectMethodsGraphTest.modulePlugins()
                .replace("plugins:[", "plugins:[" + Summaries.class.getName() + ",");
        final Consumer<String> previous = VarHandlePlugin.divertDiagnostics(lines::add);
        try {
            CallGraphRun.analyse(
                    root.resolve(name),
                    root.resolve("work-" + name),
                    jar,
                    List.of(),
                    "fixture.Driver",
                    List.of(),
                    List.of(),
                    List.of(),
                    OPTIONS + rules + withPlugins,
                    "fixture/Driver#server()Lfixture/Driver$Server;",
                    List.of("client fixture", "format 1"));
        } finally {
            VarHandlePlugin.divertDiagnostics(previous);
        }
        return facts();
    }

    /**
     * The facts of the last run: the objects of each variable of the fixture's methods, of each instance field of each
     * object, of each static field, and the callees of each call site. An entry whose key names no fixture class keeps
     * a digest of its texts (their number and two hashes), so that the facts of the whole JDK fit the test heap.
     */
    private static Map<String, Set<String>> facts() {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final Map<String, Set<String>> facts = new TreeMap<>();
        for (final Var var : result.getVars()) {
            if (var.getMethod().getDeclaringClass().getName().startsWith("fixture.")) {
                put(
                        facts,
                        "var " + var.getMethod().getSignature() + " " + var.getName(),
                        texts(result.getPointsToSet(var)));
            }
        }
        for (final InstanceField field : result.getInstanceFields()) {
            put(
                    facts,
                    "field " + field.getBase().getObject() + " "
                            + field.getField().getSignature(),
                    texts(result.getPointsToSet(field.getBase().getObject(), field.getField())));
        }
        for (final StaticField field : result.getStaticFields()) {
            put(facts, "static " + field.getField().getSignature(), texts(result.getPointsToSet(field.getField())));
        }
        final Map<Invoke, Set<String>> callees = new HashMap<>();
        result.getCallGraph()
                .edges()
                .forEach(edge -> callees.computeIfAbsent(edge.getCallSite(), k -> new TreeSet<>())
                        .add(edge.getCallee().getSignature()));
        callees.forEach(
                (site, called) -> put(facts, "call " + site.getContainer().getSignature() + " " + site, called));
        return facts;
    }

    /**
     * A text without the numbers of the variables the analysis generates ({@code %objectmethods539}), which differ
     * between two runs of one program.
     */
    private static String unnumbered(final String text) {
        return GENERATED.matcher(text).replaceAll("%$1");
    }

    /**
     * Adds an entry of the facts, its key and texts {@link #unnumbered}: its texts if none or its key names a fixture
     * class, else their digest; entries whose keys become one are joined.
     */
    private static void put(final Map<String, Set<String>> facts, final String key, final Set<String> texts) {
        final Set<String> named = new TreeSet<>();
        texts.forEach(text -> named.add(unnumbered(text)));
        final Set<String> kept = named.isEmpty() || key.contains("fixture.")
                ? named
                : Set.of(named.size() + ":" + named.hashCode() + ":"
                        + List.copyOf(named).hashCode());
        facts.merge(unnumbered(key), kept, (old, more) -> {
            final Set<String> both = new TreeSet<>(old);
            both.addAll(more);
            return both;
        });
    }

    private static Set<String> texts(final Iterable<?> objects) {
        final Set<String> texts = new TreeSet<>();
        objects.forEach(object -> texts.add(String.valueOf(object)));
        return texts;
    }

    /** The types of the objects an instance field of the one object of a class holds in a run's facts. */
    private static Set<String> field(final Map<String, Set<String>> facts, final String owner, final String name) {
        final Set<String> types = new TreeSet<>();
        final String signature = "<" + owner + ": ";
        facts.forEach((key, held) -> {
            if (key.startsWith("field ")
                    && key.contains(" new " + owner + "}")
                    && key.contains(signature)
                    && key.endsWith(" " + name + ">")) {
                held.forEach(text -> types.add(typeOf(text)));
            }
        });
        return types;
    }

    /** The type of an object text of the facts: the class after {@code new }, else the text. */
    private static String typeOf(final String text) {
        final int at = text.lastIndexOf(" new ");
        return at < 0 ? text : text.substring(at + " new ".length(), text.length() - 1);
    }

    /** The summaries of the objects of one class in a run's summaries; there are some. */
    private static Map<String, Set<String>> of(
            final Map<String, Map<String, Set<String>>> summaries, final String owner) {
        return Objects.requireNonNull(summaries.get(owner), owner);
    }

    /** The entries of two runs' facts that differ, with both values (an absent entry as empty), at most 40. */
    private static List<String> differences(final Map<String, Set<String>> old, final Map<String, Set<String>> now) {
        final Set<String> keys = new TreeSet<>(old.keySet());
        keys.addAll(now.keySet());
        final List<String> differ = new ArrayList<>();
        for (final String key : keys) {
            final Set<String> before = old.getOrDefault(key, Set.of());
            final Set<String> after = now.getOrDefault(key, Set.of());
            if (!before.equals(after) && differ.size() < 40) {
                differ.add(key + ": " + before + " -> " + after);
            }
        }
        return differ;
    }

    @Test
    void theFactsAreTheSameWithAndWithoutTheOption() {
        assertThat(typedLines).noneMatch(line -> line.contains(STAND_DOWN));
        assertThat(differences(plain, typed)).isEmpty();
    }

    @Test
    void theFactsAfterAStandDownAreTheSameWithAndWithoutTheOption() {
        assertThat(typedDownLines).anyMatch(line -> line.contains(STAND_DOWN));
        assertThat(plainDownLines).anyMatch(line -> line.contains(STAND_DOWN));
        assertThat(differences(plainDown, typedDown)).isEmpty();
    }

    @Test
    void theFixtureReachesTheFieldsItIsAbout() {
        // the premises of the fixture: the typed fields take only their types, a late field and the lazy object fill
        assertThat(field(plain, NODE, "waiter")).contains(WAITING, BOTH).doesNotContain(HEARING, STORED);
        assertThat(field(plain, NODE, "listener")).contains(HEARING, BOTH).doesNotContain(WAITING);
        assertThat(field(plain, NODE, "value")).contains(WAITING, HEARING, BOTH, STORED, LATE);
        assertThat(field(plain, NODE, "task")).contains(STORED, LATE).doesNotContain(WAITING);
        assertThat(field(plain, NODE, "free")).isEmpty();
        assertThat(field(plain, PAIR, "second")).contains(WAITING, BOTH).doesNotContain(HEARING);
        assertThat(field(plain, LAZY, "l")).contains(HEARING, BOTH).doesNotContain(WAITING);
        assertThat(field(plain, LAZY, "m")).isEmpty();
    }

    @Test
    void withoutTheOptionAnObjectHasOneSummaryOfEveryStoredObject() {
        assertThat(of(plainSummaries, NODE)).containsOnlyKeys(OBJECT);
        assertThat(of(plainSummaries, NODE).get(OBJECT)).contains(WAITING, HEARING, BOTH, STORED, LATE);
        assertThat(of(plainSummaries, PAIR).get(OBJECT)).contains(WAITING, HEARING, STORED);
    }

    @Test
    void withTheOptionEachSummaryHoldsOnlyTheObjectsOfItsType() {
        assertThat(of(typedSummaries, NODE)).containsOnlyKeys(WAITER, LISTENER, OBJECT, TASK);
        assertThat(of(typedSummaries, NODE).get(WAITER)).containsExactlyInAnyOrder(WAITING, BOTH);
        assertThat(of(typedSummaries, NODE).get(LISTENER)).containsExactlyInAnyOrder(HEARING, BOTH);
        assertThat(of(typedSummaries, PAIR)).containsOnlyKeys(WAITER, LISTENER);
        assertThat(of(typedSummaries, PAIR).get(WAITER)).containsExactlyInAnyOrder(WAITING, BOTH);
    }

    @Test
    void aFieldOfANewTypeThatJoinsLaterGetsASummaryOfTheValuesStoredBefore() {
        assertThat(of(typedSummaries, NODE).get(TASK)).containsExactlyInAnyOrder(STORED, LATE);
        assertThat(of(typedSummaries, LAZY)).containsOnlyKeys(LISTENER);
        assertThat(of(typedSummaries, LAZY).get(LISTENER)).containsExactlyInAnyOrder(HEARING, BOTH);
        assertThat(typedLines)
                .anyMatch(line -> line.contains("unsafe-universe-typed-summaries: 7 stored summaries on 3"));
    }

    @Test
    void aStandDownLinksTheTypedSummariesToEveryFieldOfTheirObjects() {
        // Lazy.m and Node.free (Object) take the stored objects through the Object summaries made at the stand-down
        assertThat(of(typedDownSummaries, LAZY)).containsKeys(LISTENER, OBJECT);
        assertThat(field(typedDown, LAZY, "m")).contains(WAITING, HEARING, STORED);
        assertThat(field(typedDown, NODE, "free")).contains(WAITING, HEARING, STORED);
    }

    @Test
    void theOptionIsTakenOutOfTheAnalysisOptions() {
        assertThat(CallGraphRun.taieOptions("cs:ci;unsafe-universe-typed-summaries:true"))
                .isEqualTo("cs:ci");
        assertThat(CallGraphRun.unsafeRulesOption("cs:ci;unsafe-universe-typed-summaries:true"))
                .containsExactly(CallGraphRun.UNSAFE_UNIVERSE_TYPED_SUMMARIES_OPTION);
    }

    /** Takes, at the end of each run it is a plugin of, the universe stored summaries and the objects they hold. */
    public static final class Summaries implements Plugin {

        private static Map<String, Map<String, Set<String>>> last = Map.of();

        private @Nullable Solver solver;

        @Override
        public void setSolver(final Solver solver) {
            this.solver = solver;
        }

        @Override
        public void onFinish() {
            final Solver current = Objects.requireNonNull(this.solver, "the analysis sets the solver first");
            final Map<String, Map<String, Set<String>>> taken = new TreeMap<>();
            current.getCSManager()
                    .mockPointers()
                    .filter(pointer -> pointer.getDescriptor().description().equals(STORED_SUMMARY))
                    .forEach(pointer -> {
                        final Set<String> held = taken.computeIfAbsent(
                                        ((CSObj) pointer.getAllocation())
                                                .getObject()
                                                .getType()
                                                .getName(),
                                        key -> new TreeMap<>())
                                .computeIfAbsent(pointer.getType().getName(), key -> new TreeSet<>());
                        current.getPointsToSetOf(pointer)
                                .forEach(object ->
                                        held.add(object.getObject().getType().getName()));
                    });
            setLast(taken);
        }

        private static void setLast(final Map<String, Map<String, Set<String>>> taken) {
            last = taken;
        }

        /** The summaries the last run took, forgotten here so that a later read sees only a later run's. */
        static Map<String, Map<String, Set<String>>> taken() {
            final Map<String, Map<String, Set<String>>> taken = last;
            setLast(Map.of());
            return taken;
        }
    }
}
