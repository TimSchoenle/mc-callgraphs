package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import pascal.taie.World;
import pascal.taie.analysis.graph.flowgraph.FlowKind;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.cs.element.InstanceField;
import pascal.taie.analysis.pta.core.cs.element.MockPointer;
import pascal.taie.analysis.pta.core.cs.element.Pointer;
import pascal.taie.analysis.pta.core.heap.Descriptor;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.PointerFlowEdge;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.config.LoggerConfigs;
import pascal.taie.ir.exp.Var;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;

/**
 * The coarse summaries shared per unified base ({@link UnifiedSummaries}) against one pair per object: the solved
 * export and the call graph text are byte for byte the same, with the model's own checks on, for member objects that
 * reach the accesses before and after them, with the fields of member objects unified and not.
 */
@SlowTest
class VarHandleUnifiedSummariesGraphTest {

    /**
     * Method, Constructor and Field objects and a Box at unresolved accesses, each kind with values of its own: a value
     * stored through one method object is loaded through another; {@code late} reaches its access through a chain of
     * copies; {@code held} is read from a static field; {@code many} joins every kind, an array and a Class object;
     * {@code elements} is an element access, which reaches nothing on them; two holders store under their own contexts.
     * A Class, a String and a Method are stored too, so the fields' types reject some of the values, and
     * {@code getOne} and {@code getText} load into narrower types than the fields hold.
     */
    private static final String FIXTURE = """
            package fixture;

            import java.lang.invoke.MethodHandles;
            import java.lang.invoke.VarHandle;
            import java.lang.reflect.Constructor;
            import java.lang.reflect.Field;
            import java.lang.reflect.Method;

            interface Task { void run(); }

            final class One implements Task { public void run() { } }
            final class Two implements Task { public void run() { } }
            final class Three implements Task { public void run() { } }
            final class Four implements Task { public void run() { } }
            final class Five implements Task { public void run() { } }
            final class Six implements Task { public void run() { } }
            final class Boxed implements Task { public void run() { } }

            final class Box { Task a; Task b; }

            public final class Driver {
                static final VarHandle ELEMENTS = MethodHandles.arrayElementVarHandle(Task[].class);
                static Object held;
                static Object stray;

                public static void main(String[] args) throws Exception {
                    Method[] methods = Driver.class.getDeclaredMethods();
                    Constructor<?>[] constructors = Box.class.getDeclaredConstructors();
                    Field[] fields = Box.class.getDeclaredFields();
                    Box box = new Box();
                    Method before = methods[0];
                    held = Box.class.getDeclaredField("a");

                    put(null, before, new One());
                    putConstructor(null, constructors[0], new Two());
                    putField(null, held, new Three());
                    putBox(null, box, new Boxed());
                    putAny(null, before, Box.class);
                    putAny(null, before, "text");
                    putAny(null, before, One.class.getDeclaredMethods()[0]);

                    Object many = before;
                    if (args.length > 1) { many = constructors[0]; }
                    if (args.length > 2) { many = fields[0]; }
                    if (args.length > 3) { many = box; }
                    if (args.length > 4) { many = new Task[1]; }
                    if (args.length > 5) { many = Box.class; }
                    elements(many, new Six());
                    runMany(getMany(null, many));

                    Holder first = new Holder();
                    first.store(null, before, new Four());
                    new Holder().store(null, fields[0], new Five());

                    late(One.class.getDeclaredMethods()[0]);
                    runMethod(getMethod(null, Two.class.getDeclaredMethods()[0]));
                    runOne(getOne(null, Two.class.getDeclaredMethods()[0]));
                    getText(null, Two.class.getDeclaredMethods()[0]);
                    runConstructor(getConstructor(null, Two.class.getDeclaredConstructors()[0]));
                    runField(getField(null, fields[0]));
                    box.a.run();
                    server();
                }

                static void late(Object method) { later(method); }
                static void later(Object method) { latest(method); }
                static void latest(Object method) { runLate(getLate(null, method)); }

                static void put(VarHandle handle, Object on, Task value) { handle.set(on, value); }
                static void putConstructor(VarHandle handle, Object on, Task value) { handle.setVolatile(on, value); }
                static void putField(VarHandle handle, Object on, Task value) { handle.setOpaque(on, value); }
                static void putBox(VarHandle handle, Object on, Task value) { handle.setRelease(on, value); }
                static void putAny(VarHandle handle, Object on, Object value) { handle.set(on, value); }
                static void elements(Object on, Task value) { ELEMENTS.set(on, 0, value); }

                static Object getMany(VarHandle handle, Object on) { return handle.get(on); }
                static Object getMethod(VarHandle handle, Object on) { return handle.get(on); }
                static One getOne(VarHandle handle, Object on) { return (One) handle.get(on); }
                static String getText(VarHandle handle, Object on) { return (String) handle.get(on); }
                static Object getConstructor(VarHandle handle, Object on) { return handle.getVolatile(on); }
                static Object getField(VarHandle handle, Object on) { return handle.getOpaque(on); }
                static Object getLate(VarHandle handle, Object on) { return handle.getAcquire(on); }

                static void runMany(Object task) { ((Task) task).run(); }
                static void runMethod(Object task) { ((Task) task).run(); }
                static void runOne(Task task) { task.run(); }
                static void runConstructor(Object task) { ((Task) task).run(); }
                static void runField(Object task) { ((Task) task).run(); }
                static void runLate(Object task) { ((Task) task).run(); }

                static Server server() { return null; }

                static final class Server { }

                static final class Holder {
                    void store(VarHandle handle, Object on, Task value) { handle.compareAndSet(on, null, value); }
                }
            }
            """;

    /** Only method objects reach the accesses, several at each; the Field object of {@code held} reaches none. */
    private static final String ONLY_METHODS = """
            package fixture;

            import java.lang.invoke.VarHandle;
            import java.lang.reflect.Method;

            interface Task { void run(); }

            final class One implements Task { public void run() { } }

            final class Box { Task a; }

            public final class Driver {
                static Object held;

                public static void main(String[] args) throws Exception {
                    Method[] methods = Driver.class.getDeclaredMethods();
                    held = Box.class.getDeclaredField("a");
                    put(null, methods[0], new One());
                    ((Task) get(null, methods[0])).run();
                    server();
                }

                static void put(VarHandle handle, Object on, Task value) { handle.set(on, value); }
                static Object get(VarHandle handle, Object on) { return handle.get(on); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * A wrapper of {@code Unsafe} turns active after the member objects reached its parameter, which replays them: the
     * Method of its reflective call is only in {@code hidden} until {@link LateActivation} lets it reach {@code put}.
     */
    private static final String REPLAY = """
            package fixture;

            import java.lang.reflect.Method;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class One implements Task { public void run() { } }

            public final class Driver {
                static final Unsafe UNSAFE = Unsafe.getUnsafe();
                static Method hidden;
                static Method put;

                public static void main(String[] args) throws Exception {
                    Method[] methods = Driver.class.getDeclaredMethods();
                    UNSAFE.putObjectVolatile(methods[0], args.length, new One());
                    hidden = Unsafe.class.getMethod("putObjectVolatile", Object.class, long.class, Object.class);
                    put.invoke(UNSAFE, One.class.getDeclaredMethods()[0], args.length, new One());
                    ((Task) UNSAFE.getObject(methods[0], args.length)).run();
                    server();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final List<String> KEY = List.of("client fixture", "format 1");
    private static final String SERVER_GETTER = "fixture/Driver#server()Lfixture/Driver$Server;";
    private static final String MEMBERS = "reflection-inference:string-constant;reflection-members:true;";
    private static final String UNIFIED = MEMBERS + "reflection-members-unify:true;";
    private static final String LAZY = MEMBERS + "reflection-members-lazy:0;";
    private static final String SMALL = "implicit-entries:false;only-app:true;handle-invokedynamic:false;";
    private static final String JDK = "implicit-entries:false;only-app:false;handle-invokedynamic:false;";
    private static final String CI_UNIFIED = "cs:ci;" + SMALL + UNIFIED;

    private Path root = Path.of("");

    /** A parameter, not a field: the modes' graphs are compared with each other, so no golden graph is recorded. */
    @BeforeEach
    void directory(@TempDir final Path given) {
        this.root = given;
    }

    @ParameterizedTest
    @CsvSource({
        "ci, " + UNIFIED, "1-obj, " + UNIFIED, "1-call, " + UNIFIED, "1-type, " + UNIFIED,
        "ci, " + LAZY, "1-obj, " + LAZY, "1-call, " + LAZY, "1-type, " + LAZY,
    })
    void theSolvedResultIsTheSame(final String contexts, final String reflection) throws IOException {
        final Checked checked = checked(this.assertAlike(FIXTURE, "cs:" + contexts + ";" + SMALL + reflection));
        assertThat(checked.bases()).as("methods, constructors and fields").isEqualTo(3);
        assertThat(checked.members()).isGreaterThan(checked.bases());
    }

    /** Without the unification every object is its own base, and no base is shared. */
    @ParameterizedTest
    @ValueSource(strings = {"ci", "1-obj", "1-call", "1-type"})
    void theSolvedResultIsTheSameAndNothingSharedWithoutTheUnification(final String contexts) throws IOException {
        final Run run = this.assertAlike(FIXTURE, "cs:" + contexts + ";" + SMALL + MEMBERS);
        assertThat(checked(run)).isEqualTo(new Checked(0, 0, 0, 0));
        assertThat(offers(run).links()).isZero();
        assertThat(offers(run).shared()).isZero();
        assertThat(offers(run).total()).isPositive();
    }

    /** The fields of members are unified, but no member reaches an access. */
    @ParameterizedTest
    @ValueSource(strings = {"ci", "1-obj", "1-call", "1-type"})
    void aFixtureWithoutMembersIsTheSame(final String contexts) throws IOException {
        final Run run = this.assertAlike(VarHandleSummaryGraphTest.FIXTURE, "cs:" + contexts + ";" + SMALL + UNIFIED);
        assertThat(checked(run)).isEqualTo(new Checked(0, 0, 0, 0));
    }

    @Test
    void theModeOnGivesTheSameResultAndFlowsAsVerifyAndCountsNothing() throws IOException {
        final Path jar = this.jar(FIXTURE);
        this.solve(jar, CI_UNIFIED, "off");
        final long coarseOff = coarseEdges();
        final Run on = this.solve(jar, CI_UNIFIED, "on");
        final long coarseOn = coarseEdges();
        final Run verify = this.solve(jar, CI_UNIFIED, "verify");
        assertThat(coarseOn).isEqualTo(coarseEdges()).isPositive().isLessThan(coarseOff);
        SolvedExports.assertAlike(on.graph(), verify.graph(), KEY);
        assertThat(texts(on.graph())).isEqualTo(texts(verify.graph()));
        assertThat(checked(verify).members()).isGreaterThan(checked(verify).bases());
        assertThat(offers(verify).links()).isPositive();
        assertThat(offers(verify).shared()).isGreaterThan(offers(verify).links());
        assertThat(offers(verify).total()).isGreaterThan(offers(verify).shared());
        assertThat(on.messages().stream().filter(line -> line.startsWith("unified summaries")))
                .containsExactly("unified summaries: mode on");
    }

    /** Values stored through one member object are loaded through the others of its kind, and through no other kind. */
    @Test
    void eachKindKeepsItsOwnValues() throws IOException {
        final Run run = this.solve(this.jar(FIXTURE), CI_UNIFIED, "verify");
        final SolvedGraph graph = SolvedExports.assertReadsBack(run.graph(), KEY);
        final String one = "fixture/One#run()V";
        final String four = "fixture/Four#run()V";
        final String five = "fixture/Five#run()V";
        // Under ci both holders' values reach the objects of both: methods and fields.
        assertThat(SolvedExports.callees(graph, "fixture/Driver#runMethod(Ljava/lang/Object;)V"))
                .containsExactlyInAnyOrder(one, four, five);
        assertThat(SolvedExports.callees(graph, "fixture/Driver#runLate(Ljava/lang/Object;)V"))
                .containsExactlyInAnyOrder(one, four, five);
        assertThat(SolvedExports.callees(graph, "fixture/Driver#runOne(Lfixture/Task;)V"))
                .as("the load into One")
                .containsExactly(one);
        assertThat(SolvedExports.callees(graph, "fixture/Driver#runConstructor(Ljava/lang/Object;)V"))
                .containsExactly("fixture/Two#run()V");
        assertThat(SolvedExports.callees(graph, "fixture/Driver#runField(Ljava/lang/Object;)V"))
                .containsExactlyInAnyOrder("fixture/Three#run()V", four, five);
        assertThat(checked(run).members()).isGreaterThan(checked(run).bases());
    }

    /** The fields' types reject some of the stored values, and a narrower result takes only what it can hold. */
    @Test
    void theFieldAndResultTypesFilterTheSharedFlows() throws IOException {
        this.solve(this.jar(FIXTURE), CI_UNIFIED, "verify");
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        int rejecting = 0;
        for (final InstanceField field : result.getInstanceFields()) {
            if (!field.getBase().toString().contains("ReflectionMemberFields")
                    || !field.getBase().getObject().getType().getName().equals("java.lang.reflect.Method")) {
                continue;
            }
            final List<String> held = field.objects()
                    .map(object -> object.getObject().getType().getName())
                    .distinct()
                    .toList();
            switch (field.getType().getName()) {
                case "java.lang.Class" -> {
                    assertThat(held).as(field.toString()).containsExactly("java.lang.Class");
                    rejecting++;
                }
                case "java.lang.String" -> {
                    assertThat(held).as(field.toString()).containsExactly("java.lang.String");
                    rejecting++;
                }
                case "java.lang.reflect.Method" -> {
                    assertThat(held).as(field.toString()).containsExactly("java.lang.reflect.Method");
                    rejecting++;
                }
                case "java.lang.Object" -> {
                    assertThat(held)
                            .as(field.toString())
                            .contains("java.lang.Class", "java.lang.String", "java.lang.reflect.Method", "fixture.One");
                }
                default -> {
                    // A field of another type takes none of the stored values or only those it can hold.
                }
            }
        }
        assertThat(rejecting).as("fields of the three stored types").isGreaterThanOrEqualTo(3);
        assertThat(returned(result, "getText")).containsExactly("java.lang.String");
        assertThat(returned(result, "getOne")).containsExactly("fixture.One");
        assertThat(returned(result, "getMethod")).contains("java.lang.Class", "java.lang.String", "fixture.One");
    }

    /** The names of the types of the objects a method of the driver returns. */
    private static Set<String> returned(final PointerAnalysisResult result, final String method) {
        final JClass driver =
                Objects.requireNonNull(World.get().getClassHierarchy().getClass("fixture.Driver"));
        final JMethod declared = Objects.requireNonNull(driver.getDeclaredMethod(method));
        final Set<String> types = new HashSet<>();
        for (final Var variable : declared.getIR().getReturnVars()) {
            for (final Obj object : result.getPointsToSet(variable)) {
                types.add(object.getType().getName());
            }
        }
        return types;
    }

    @Test
    void theSummariesOfOneKindAreShared() throws IOException {
        final Path jar = this.jar(FIXTURE);
        final Checked checked = checked(this.solve(jar, CI_UNIFIED, "verify"));
        assertThat(checked.bases()).as("methods, constructors and fields").isEqualTo(3);
        assertThat(checked.members()).isGreaterThan(checked.bases());
        assertThat(checked.summaries()).as("a stored and a loaded one per base").isEqualTo(6);
        assertThat(this.solve(jar, CI_UNIFIED, "off").messages())
                .noneMatch(line -> line.startsWith("unified summaries"));
    }

    /** Where only members reach the accesses, the solver is offered each edge the check finds once, for all members. */
    @Test
    void eachSharedFlowIsOfferedOnce() throws IOException {
        final Run run = this.solve(this.jar(ONLY_METHODS), CI_UNIFIED, "verify");
        final long coarse = coarseEdges();
        final Checked checked = checked(run);
        assertThat(checked.bases()).isEqualTo(1);
        assertThat(checked.members()).isGreaterThan(1);
        assertThat(coarse).isEqualTo(checked.links());
        assertThat(offers(run).links()).as("one value and one result").isEqualTo(2);
        assertThat(offers(run).shared()).isEqualTo(2L * checked.members());
        assertThat(offers(run).total()).isEqualTo(offers(run).shared());
    }

    /** The JDK is analysed: the member objects reach the wrapper before its accesses are active. */
    @Test
    void membersThatReachAnAccessBeforeItIsActiveAreReplayed() throws IOException {
        LateActivation.waiting = 0;
        final Run run = this.assertAlike(REPLAY, "cs:ci;" + JDK + UNIFIED, LateActivation.class);
        final Pattern activation =
                Pattern.compile("pass-through method .* putObjectVolatile\\(.*, (\\d+) objects" + " replayed");
        final List<Integer> replayed = run.messages().stream()
                .map(activation::matcher)
                .filter(Matcher::matches)
                .map(matcher -> Integer.valueOf(matcher.group(1)))
                .toList();
        assertThat(LateActivation.waiting)
                .as("member objects at the wrapper's parameter before its activation")
                .isGreaterThan(1);
        assertThat(replayed).hasSize(1);
        assertThat(replayed.getFirst()).isGreaterThanOrEqualTo(LateActivation.waiting);
        assertThat(checked(run).bases()).isPositive();
        assertThat(checked(run).members()).isGreaterThan(checked(run).bases());
    }

    /** Member objects that reach an access only after every access was linked (a later phase) use the same summaries. */
    @Test
    void membersThatArriveInALaterPhaseAreTheSame() throws IOException {
        final Run verify = this.assertAlike(FIXTURE, CI_UNIFIED, LateMembers.class);
        final SolvedGraph graph = SolvedExports.assertReadsBack(verify.graph(), KEY);
        assertThat(SolvedExports.callees(graph, "fixture/Driver#runConstructor(Ljava/lang/Object;)V"))
                .as("the late field object at the constructor's load")
                .contains("fixture/Two#run()V", "fixture/Three#run()V");
        assertThat(checked(verify).members()).isGreaterThan(checked(verify).bases());
    }

    /** The plugin's own phase end runs the checks: a broken edge ends the run. */
    @Test
    void aMissingEdgeEndsTheRun(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        assertTamperedRefused(refused, FIXTURE, UNIFIED, RemovesAnEdge.class, "missing edges of");
    }

    @Test
    void anUnexpectedEdgeEndsTheRun(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        assertTamperedRefused(refused, FIXTURE, UNIFIED, AddsAnEdge.class, "unexpected edge");
    }

    @Test
    void anEdgeWithoutItsTypeFilterEndsTheRun(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        assertTamperedRefused(refused, FIXTURE, UNIFIED, AddsAnUnfilteredEdge.class, "unexpected transfer");
    }

    @Test
    void aSummaryOfAMemberBesideItsBasesEndsTheRun(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        assertTamperedRefused(
                refused, FIXTURE, UNIFIED, AddsAMembersSummary.class, "is a summary of an object beside its base's");
    }

    @Test
    void aBaseWithoutItsSummaryEndsTheRun(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        assertTamperedRefused(refused, ONLY_METHODS, UNIFIED, AddsAnUndeliveredMember.class, "no summary of the base");
    }

    /** A mapping that gives objects of different classes one base is refused where the summaries are named. */
    @Test
    void aBaseOfDifferentFieldsEndsTheRun(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        assertTamperedRefused(refused, FIXTURE, MEMBERS, UnifiesUnlikeObjects.class, "have different fields");
    }

    private static void assertTamperedRefused(
            final Path refused,
            final String fixture,
            final String reflection,
            final Class<? extends Plugin> tamper,
            final String message)
            throws IOException {
        final Path jar = VarHandleGraphTest.compile(refused.resolve("fixture"), "fixture", fixture);
        System.setProperty(UnifiedSummaries.PROPERTY, "verify");
        try {
            assertThatThrownBy(() ->
                            analyse(refused, "refused", jar, "cs:ci;" + SMALL + reflection + pluginsAfter(tamper)))
                    .hasStackTraceContaining("unified summaries")
                    .hasStackTraceContaining(message);
        } finally {
            System.clearProperty(UnifiedSummaries.PROPERTY);
            // The failed analysis leaves its log file appender attached; reset its logging so a later analysis in
            // this JVM closes its own log file when it finishes.
            LoggerConfigs.reconfigure();
        }
    }

    private static JClass driver(final Solver solver) {
        return Objects.requireNonNull(solver.getHierarchy().getClass("fixture.Driver"));
    }

    private static Pointer staticField(final Solver solver, final String name) {
        return solver.getCSManager()
                .getStaticField(Objects.requireNonNull(driver(solver).getDeclaredField(name)));
    }

    /** The object parameter of a method of the driver, in the empty context. */
    private static CSVar on(final Solver solver, final String method) {
        return solver.getCSManager()
                .getCSVar(
                        solver.getContextSelector().getEmptyContext(),
                        Objects.requireNonNull(driver(solver).getDeclaredMethod(method))
                                .getIR()
                                .getParam(1));
    }

    /** Whether an object is a member object: its instance fields are those of another object. */
    private static boolean isMember(final Solver solver, final CSObj object) {
        final JClass type =
                solver.getHierarchy().getClass(object.getObject().getType().getName());
        if (type == null) {
            return false;
        }
        for (final JField field : type.getDeclaredFields()) {
            if (!field.isStatic()) {
                return !solver.getCSManager()
                        .getInstanceField(object, field)
                        .getBase()
                        .equals(object);
            }
        }
        return false;
    }

    /** A plugin that acts once, at the first phase end. */
    private abstract static class AtFirstPhaseEnd implements Plugin {

        /** Set by the analysis, which instantiates the plugin by name, before any other call. */
        private @Nullable Solver solver;

        private boolean done;

        @Override
        public void setSolver(final Solver solver) {
            this.solver = solver;
        }

        @Override
        public void onPhaseFinish() {
            if (!this.done) {
                this.done = true;
                this.act(CallGraphDump.require(this.solver));
            }
        }

        abstract void act(Solver current);

        /** The first stored summary of a unified base. */
        static MockPointer shared(final Solver current) {
            return current.getCSManager()
                    .mockPointers()
                    .filter(pointer -> pointer.getDescriptor().description().equals("CoarseStoredSummary"))
                    .filter(pointer -> pointer.getAllocation() instanceof CSObj object
                            && object.toString().contains("ReflectionMemberFields"))
                    .findFirst()
                    .orElseThrow();
        }
    }

    /** Removes the edges of a shared stored summary. */
    public static final class RemovesAnEdge extends AtFirstPhaseEnd {
        @Override
        void act(final Solver current) {
            shared(current).removeEdgesIf(edge -> true);
        }
    }

    /** Adds an edge from a static field to a shared stored summary. */
    public static final class AddsAnEdge extends AtFirstPhaseEnd {
        @Override
        void act(final Solver current) {
            current.addPFGEdge(new PointerFlowEdge(FlowKind.OTHER, staticField(current, "stray"), shared(current)));
        }
    }

    /** Adds an edge without a type filter from a shared stored summary to one of its fields. */
    public static final class AddsAnUnfilteredEdge extends AtFirstPhaseEnd {
        @Override
        void act(final Solver current) {
            final MockPointer summary = shared(current);
            final InstanceField field = summary.getOutEdges().stream()
                    .map(PointerFlowEdge::target)
                    .filter(InstanceField.class::isInstance)
                    .map(InstanceField.class::cast)
                    .findFirst()
                    .orElseThrow();
            current.addPFGEdge(new PointerFlowEdge(FlowKind.OTHER, summary, field));
        }
    }

    /** Makes a stored summary of a member object beside its base's. */
    public static final class AddsAMembersSummary extends AtFirstPhaseEnd {
        @Override
        void act(final Solver current) {
            final MockPointer summary = shared(current);
            final CSObj member = on(current, "put")
                    .objects()
                    .filter(object -> isMember(current, object))
                    .findFirst()
                    .orElseThrow();
            current.getCSManager().getMockPointer(summary.getDescriptor(), member, summary.getType());
        }
    }

    /** Puts the Field object of {@code held} into an access's points-to set without telling the plugin. */
    public static final class AddsAnUndeliveredMember extends AtFirstPhaseEnd {
        @Override
        void act(final Solver current) {
            final List<CSObj> held =
                    new ArrayList<>(staticField(current, "held").getObjects());
            assertThat(held).isNotEmpty().allMatch(object -> isMember(current, object));
            held.forEach(object -> on(current, "put").getPointsToSet().addObject(object));
        }
    }

    /** Gives the method objects and the Box of the fixture one base, before any instance field exists. */
    public static final class UnifiesUnlikeObjects implements Plugin {

        private static final Descriptor BASE = () -> "UnlikeObjects";
        private static final Set<String> UNLIKE = Set.of("java.lang.reflect.Method", "fixture.Box");

        @Override
        public void setSolver(final Solver solver) {
            final CSManager manager = solver.getCSManager();
            manager.unifyInstanceFieldBases(object -> {
                if (!UNLIKE.contains(object.getObject().getType().getName())) {
                    return object;
                }
                return manager.getCSObj(
                        solver.getContextSelector().getEmptyContext(),
                        solver.getHeapModel()
                                .getMockObj(BASE, "base", driver(solver).getType()));
            });
        }
    }

    /** Lets the field object of {@code held} reach the object parameter of {@code getConstructor}. */
    public static final class LateMembers extends AtFirstPhaseEnd {
        @Override
        void act(final Solver current) {
            current.addPFGEdge(
                    new PointerFlowEdge(FlowKind.OTHER, staticField(current, "held"), on(current, "getConstructor")));
        }
    }

    /** Lets the Method object of {@code hidden} reach the reflective call, when the members reached the wrapper. */
    public static final class LateActivation extends AtFirstPhaseEnd {

        /** The member objects that were at the wrapper's object parameter. */
        private static int waiting;

        @Override
        void act(final Solver current) {
            final JClass unsafe = Objects.requireNonNull(current.getHierarchy().getClass("sun.misc.Unsafe"));
            final Var object = Objects.requireNonNull(unsafe.getDeclaredMethod("putObjectVolatile"))
                    .getIR()
                    .getParam(0);
            waiting = (int) current.getCSManager().getCSVarsOf(object).stream()
                    .flatMap(variable -> variable.objects())
                    .distinct()
                    .filter(held -> isMember(current, held))
                    .count();
            current.addPFGEdge(
                    new PointerFlowEdge(FlowKind.OTHER, staticField(current, "hidden"), staticField(current, "put")));
        }
    }

    /** The numbers of a run's verification line. */
    private record Checked(int bases, int members, int summaries, long links) {}

    private static Checked checked(final Run run) {
        final Matcher matched = find(
                run,
                "unified summaries verified at [1-9]\\d* phase ends, at the last: (\\d+) bases, (\\d+) members, (\\d+)"
                        + " summaries, (\\d+) links");
        return new Checked(
                Integer.parseInt(matched.group(1)),
                Integer.parseInt(matched.group(2)),
                Integer.parseInt(matched.group(3)),
                Long.parseLong(matched.group(4)));
    }

    /** The flows between a variable and an object or a summary that the last analysis offered the solver. */
    private static long coarseEdges() {
        return World.get()
                .<PointerAnalysisResult>getResult(PointerAnalysis.ID)
                .<VarHandleSites>getResult(VarHandleSites.KEY)
                .coarseEdges();
    }

    /** The counters a run of the mode verify logs. */
    private record Offers(long links, long shared, long total) {}

    private static Offers offers(final Run run) {
        final Matcher matched =
                find(run, "unified summaries: mode verify, (\\d+) shared links, (\\d+) shared of (\\d+) offers");
        return new Offers(
                Long.parseLong(matched.group(1)), Long.parseLong(matched.group(2)), Long.parseLong(matched.group(3)));
    }

    private static Matcher find(final Run run, final String pattern) {
        final List<Matcher> found = run.messages().stream()
                .map(Pattern.compile(pattern)::matcher)
                .filter(Matcher::matches)
                .toList();
        assertThat(found).as("one line of " + pattern + " in " + run.messages()).hasSize(1);
        System.out.println(found.getFirst().group());
        return found.getFirst();
    }

    private record Run(Path graph, List<String> messages) {}

    private Path jar(final String fixture) throws IOException {
        return VarHandleGraphTest.compile(this.root.resolve("fixture"), "fixture", fixture);
    }

    /** Compares the modes off and verify, and returns the run of the latter. */
    @SafeVarargs
    private Run assertAlike(final String fixture, final String options, final Class<? extends Plugin>... before)
            throws IOException {
        final Path jar = this.jar(fixture);
        final Run off = this.solve(jar, options, "off", before);
        final Run verify = this.solve(jar, options, "verify", before);
        SolvedExports.assertAlike(off.graph(), verify.graph(), KEY);
        assertThat(texts(verify.graph())).isEqualTo(texts(off.graph()));
        assertThat(texts(off.graph())).isNotEmpty();
        return verify;
    }

    @SafeVarargs
    private Run solve(final Path jar, final String options, final String mode, final Class<? extends Plugin>... before)
            throws IOException {
        final List<String> messages = new CopyOnWriteArrayList<>();
        final Consumer<String> previous = VarHandlePlugin.divertDiagnostics(messages::add);
        System.setProperty(UnifiedSummaries.PROPERTY, mode);
        try {
            final String plugins =
                    before.length == 0 ? ObjectMethodsGraphTest.modulePlugins() : pluginsAfter(before[0]);
            return new Run(analyse(this.root, mode, jar, options + plugins), messages);
        } finally {
            System.clearProperty(UnifiedSummaries.PROPERTY);
            VarHandlePlugin.divertDiagnostics(previous);
        }
    }

    /** The module's plugins after one that is asked first, so that the model's checks see what it did. */
    private static String pluginsAfter(final Class<? extends Plugin> first) throws IOException {
        return ObjectMethodsGraphTest.modulePlugins().replace("plugins:[", "plugins:[" + first.getName() + ",");
    }

    private static Path analyse(final Path root, final String name, final Path jar, final String options)
            throws IOException {
        final Path out = root.resolve("graph-" + name);
        CallGraphRun.analyse(
                out,
                root.resolve("work-" + name),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                options,
                SERVER_GETTER,
                KEY);
        return out;
    }

    /** The text of every file of a call graph directory, by name. */
    private static Map<String, String> texts(final Path directory) throws IOException {
        final Map<String, String> texts = new TreeMap<>();
        final Set<Path> files;
        try (Stream<Path> listed = Files.list(directory)) {
            files = Set.copyOf(listed.filter(Files::isRegularFile).toList());
        }
        for (final Path file : files) {
            texts.put(file.getFileName().toString(), Files.readString(file));
        }
        return texts;
    }
}
