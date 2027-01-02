package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ReferenceType;

/**
 * The {@code Unsafe} accesses inside the JDK's field accessors of method and variable handles
 * ({@code java.lang.invoke.DirectMethodHandle$Holder}, {@code VarHandleReferences$Field*}), which only the JVM's handle
 * linkage calls: Tai-e with the module's own plugin list and the client profile's reflection options on a fixture
 * compiled in the test, the JDK analysed. With the reflective members of a known class the fixture's reflective calls
 * reach those package-private accessors, passing every element of their argument arrays to every parameter; the JVM
 * refuses these calls (the class is not accessible, and {@code setAccessible} from outside {@code java.base} throws), so
 * the coarse model inside them stays off and the objects of the arrays reach no field of the other objects. The field
 * accesses the fixture makes through {@code Field} and a {@code VarHandle}, and a JDK queue reached by ordinary calls
 * whose coarse accesses lie in encapsulated JDK methods, still move their objects.
 */
@SlowTest
class EncapsulatedAccessorGraphTest {

    /** The fixture, also analysed with lazy members by {@link LazyMembersGraphTest}. */
    static final String FIXTURE = """
            package fixture;

            import java.lang.invoke.MethodHandles;
            import java.lang.invoke.VarHandle;
            import java.lang.reflect.Field;
            import java.lang.reflect.Method;
            import java.util.concurrent.ForkJoinPool;

            interface Task { void run(); }
            final class Stored implements Task { public void run() { } }
            final class Other implements Task { public void run() { } }
            final class Leaked implements Task { public void run() { } }
            final class Pooled implements Runnable { public void run() { } }

            final class Box { Task a; Task b; }

            final class Crate { Task c; }

            public final class Driver {
                public static void main(String[] args) throws Throwable {
                    Box box = new Box();
                    Field field = Box.class.getDeclaredField("a");
                    field.set(box, new Stored());
                    readA(box);
                    VarHandle handle = MethodHandles.lookup().findVarHandle(Box.class, "b", Task.class);
                    handle.set(box, new Other());
                    readB(box);
                    Crate crate = new Crate();
                    invokeAll(Class.forName("java.lang.invoke.DirectMethodHandle$Holder"), crate);
                    invokeAll(Class.forName("java.lang.invoke.VarHandleReferences$FieldInstanceReadWrite"), crate);
                    readC(crate);
                    ForkJoinPool.commonPool().execute(new Pooled());
                    server();
                }

                static void invokeAll(Class<?> type, Crate crate) throws Throwable {
                    for (Method method : type.getDeclaredMethods()) {
                        method.setAccessible(true);
                        method.invoke(null, new Object[] {crate, new Leaked()});
                        method.invoke(null, new Object[] {crate, crate, new Leaked()});
                    }
                }

                static void readA(Box box) { box.a.run(); }

                static void readB(Box box) { box.b.run(); }

                static void readC(Crate crate) { crate.c.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;"
            + "reflection-inference:string-constant;reflection-members:true;";

    /** The bound of {@link #theCoarseBasesStaySmall} (our own). */
    private static final long MAX_COARSE_BASE_OBJECTS = 1_000L;

    private static final String HOLDER = "java.lang.invoke.DirectMethodHandle$Holder";
    private static final String REFERENCES = "java.lang.invoke.VarHandleReferences$";

    @TempDir
    static Path root;

    private static Map<String, Set<String>> graph = Map.of();
    private static Set<String> mainReached = Set.of();
    private static Set<Invoke> unresolved = Set.of();
    private static Set<Invoke> encapsulated = Set.of();
    private static long coarseBaseObjects;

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
                OPTIONS + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        graph = sites(out);
        mainReached = mainReached(out);
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final VarHandleSites sites = result.getResult(VarHandleSites.KEY);
        unresolved = Set.copyOf(sites.unresolved());
        encapsulated = Set.copyOf(sites.encapsulated());
        coarseBaseObjects = sites.coarseBaseObjects();
    }

    @Test
    void theReflectiveCallsReachTheHandleAccessorsAndTheirAccessesWait() {
        assertThat(callees("fixture/Driver#invokeAll(Ljava/lang/Class;Lfixture/Crate;)V"))
                .anyMatch(callee -> callee.startsWith("java/lang/invoke/DirectMethodHandle$Holder#fieldAccess"))
                .anyMatch(callee -> callee.startsWith("java/lang/invoke/VarHandleReferences$FieldInstanceReadWrite#"));
        assertThat(encapsulated)
                .anyMatch(site -> owner(site).equals(HOLDER))
                .anyMatch(site -> owner(site).startsWith(REFERENCES));
        assertThat(unresolved)
                .noneMatch(site -> owner(site).equals(HOLDER) || owner(site).startsWith(REFERENCES));
    }

    /**
     * Every native of the JDK's {@code Unsafe} that takes or gives a reference beside the object it accesses is an access
     * the plugin models, or one that moves no object a field or an array holds.
     */
    @Test
    void everyReferenceNativeOfUnsafeIsCovered() {
        final Map<String, String> other = Map.of(
                "objectFieldOffset1", "gives the place of a field",
                "allocateInstance",
                        "the fork's ClassObjModel makes one object per class of its argument"
                                + " that is not abstract, an interface, an array, a primitive or java.lang.Class,"
                                + " and reports an unknown or phantom class",
                "allocateUninitializedArray0", "makes an array of primitives",
                "defineClass0", "gives a class no jar of the closed world has",
                "staticFieldBase0", "the plugin models its caller staticFieldBase",
                "getUncompressedObject", "reads an address of native memory",
                "throwException", "throws its argument",
                "copyMemory0", "copies primitives only",
                "copySwapMemory0", "copies primitives only",
                "setMemory0", "stores bytes only");
        final List<String> open = declared("jdk.internal.misc.Unsafe").stream()
                .filter(JMethod::isNative)
                .filter(method -> VarHandlePlugin.unsafeAccess(method.getRef()) == null)
                .filter(method -> method.getReturnType() instanceof ReferenceType
                        || method.getParamTypes().stream().skip(1).anyMatch(ReferenceType.class::isInstance))
                .map(JMethod::getName)
                .filter(name -> !other.containsKey(name))
                .toList();
        assertThat(open).isEmpty();
        assertThat(declared("jdk.internal.misc.Unsafe").stream()
                        .filter(JMethod::isNative)
                        .filter(method -> VarHandlePlugin.unsafeAccess(method.getRef()) != null)
                        .map(JMethod::getName))
                .contains(
                        "getReference",
                        "putReferenceVolatile",
                        "compareAndSetReference",
                        "compareAndExchangeReference");
    }

    @Test
    void theArgumentsOfTheRefusedReflectiveCallsReachNoField() {
        assertThat(callees("fixture/Driver#readC(Lfixture/Crate;)V")).isEmpty();
    }

    @Test
    void theFieldAndHandleAccessesStillMoveTheirObjects() {
        assertThat(callees("fixture/Driver#readA(Lfixture/Box;)V")).containsExactly("fixture/Stored#run()V");
        assertThat(callees("fixture/Driver#readB(Lfixture/Box;)V")).containsExactly("fixture/Other#run()V");
    }

    /**
     * The common pool's queue stores its tasks by {@code Unsafe} accesses inside package-private methods of
     * {@code java.util.concurrent}, which ordinary calls reach: those accesses are active and recorded, and the pooled
     * task's run method is a target.
     */
    @Test
    void anEncapsulatedJdkMethodReachedByOrdinaryCallsKeepsItsCoarseAccesses() {
        assertThat(unresolved).anyMatch(site -> owner(site).startsWith("java.util.concurrent.ForkJoinPool"));
        assertThat(mainReached).contains("fixture/Pooled#run()V");
    }

    /**
     * The objects the coarse accesses' object variables received, summed: 27 with the accessors' accesses waiting,
     * 128,007 when they are coarse, as the reflective calls hand every array element to every parameter and
     * each object's fields then receive every stored object. The bound is our own margin between the two.
     */
    @Test
    void theCoarseBasesStaySmall() {
        assertThat(coarseBaseObjects).isPositive().isLessThan(MAX_COARSE_BASE_OBJECTS);
    }

    /**
     * The routes by which a reflective call reaches an encapsulated member without {@code setAccessible}, on the
     * fixture's {@code Method#invoke} site: a static member of another package is refused (the accessors above), an
     * instance method is not (the call may dispatch to it from an accessible declaration it overrides), nor is a
     * member of the caller's own package.
     */
    @Test
    void aReflectiveCallIsRefusedOnlyForAStaticMemberOfAnotherPackage() {
        final Invoke invoke = reflectiveInvoke();
        final JMethod accessor =
                declared(HOLDER).stream().filter(JMethod::isStatic).findFirst().orElseThrow();
        final JMethod dispatched = declared("java.util.concurrent.ForkJoinPool$WorkQueue").stream()
                .filter(method -> !method.isStatic() && !method.isPrivate() && !method.isConstructor())
                .findFirst()
                .orElseThrow();
        final JMethod samePackage = declared("fixture.Driver").stream()
                .filter(method -> method.getName().equals("readA"))
                .findFirst()
                .orElseThrow();
        assertThat(VarHandlePlugin.isRefusedByAccess(invoke, accessor)).isTrue();
        assertThat(VarHandlePlugin.isEncapsulatedJdkMethod(dispatched)).isTrue();
        // Both in one assertion, so a failure shows each route's answer.
        assertThat(List.of(
                        VarHandlePlugin.isRefusedByAccess(invoke, dispatched),
                        VarHandlePlugin.isRefusedByAccess(invoke, samePackage)))
                .containsExactly(false, false);
    }

    /**
     * The route by which a member reached without a refused reflective call turns on at a phase's end: its accesses
     * were found without a call edge (a class initialization's reach), which neither a fixture nor an edge drives.
     */
    @Test
    void aWaitingMemberWithoutARefusedReflectiveCallTurnsOnAtThePhaseEnd() {
        final List<JMethod> accessors = staticAccessors();
        final JMethod edgeless = accessors.get(0);
        final JMethod refused = accessors.get(1);
        assertThat(VarHandlePlugin.activatedAtPhaseEnd(List.of(edgeless, refused), Set.of(refused), Set.of(), Set.of()))
                .containsExactly(edgeless);
    }

    /**
     * The route by which an entry method turns on at a phase's end even when refused reflective calls reach it: no
     * call edge reaches an entry, and a JDK method cannot be a fixture's entry.
     */
    @Test
    void aWaitingEntryTurnsOnAtThePhaseEndDespiteARefusedReflectiveCall() {
        final JMethod entry = staticAccessors().get(0);
        assertThat(VarHandlePlugin.activatedAtPhaseEnd(List.of(entry), Set.of(entry), Set.of(entry), Set.of()))
                .containsExactly(entry);
    }

    /**
     * The route by which a member reached only by refused reflective calls turns on at a phase's end once its
     * {@code Method} object reached a JDK call of {@code setAccessible}, and only then.
     */
    @Test
    void aReflectivelyReachedMemberTurnsOnAtThePhaseEndOnlyWhenOpened() {
        final JMethod member = staticAccessors().get(0);
        // Both in one assertion, so a failure shows each case's answer.
        assertThat(List.of(
                        VarHandlePlugin.activatedAtPhaseEnd(List.of(member), Set.of(member), Set.of(), Set.of(member)),
                        VarHandlePlugin.activatedAtPhaseEnd(List.of(member), Set.of(member), Set.of(), Set.of())))
                .containsExactly(List.of(member), List.of());
    }

    /**
     * The calls whose receivers can open a member: a JDK class's {@code Method#setAccessible}
     * ({@code ObjectStreamClass#getInheritableMethod}) counts, the fixture's own does not (a class of the unnamed
     * module, to which no JDK module opens a {@code java.} package).
     */
    @Test
    void onlyAJdkCallOfSetAccessibleCanOpenAMember() {
        final Invoke jdk = setAccessibleSite("java.io.ObjectStreamClass", "getInheritableMethod");
        final Invoke fixture = setAccessibleSite("fixture.Driver", "invokeAll");
        assertThat(List.of(
                        VarHandlePlugin.isJdkAccessibleCall(jdk, jdk.getContainer()),
                        VarHandlePlugin.isJdkAccessibleCall(fixture, fixture.getContainer())))
                .containsExactly(true, false);
    }

    /**
     * The objects the fixture's {@code setAccessible} receives stand for the reflected accessors, as a JDK call's
     * receiver would, and the fixture's own objects stand for no member.
     */
    @Test
    void theReflectedMembersOfTheSetAccessibleReceiverAreTheAccessors() {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final Invoke site = setAccessibleSite("fixture.Driver", "invokeAll");
        final Var receiver = ((InvokeInstanceExp) site.getInvokeExp()).getBase();
        final Set<JMethod> members = new HashSet<>();
        for (final Obj object : result.getPointsToSet(receiver)) {
            members.addAll(VarHandlePlugin.reflectedMembers(object));
        }
        assertThat(members).containsAll(staticAccessors());
        final Var crate = site.getContainer().getIR().getParam(1);
        assertThat(result.getPointsToSet(crate))
                .isNotEmpty()
                .allMatch(object -> VarHandlePlugin.reflectedMembers(object).isEmpty());
    }

    /** The static accessors of {@code DirectMethodHandle$Holder}, encapsulated JDK members (at least two). */
    private static List<JMethod> staticAccessors() {
        final List<JMethod> accessors = declared(HOLDER).stream()
                .filter(JMethod::isStatic)
                .filter(VarHandlePlugin::isEncapsulatedJdkMethod)
                .toList();
        assertThat(accessors).hasSizeGreaterThan(1);
        return accessors;
    }

    /** The first call of {@code setAccessible} in a method of a class. */
    private static Invoke setAccessibleSite(final String type, final String method) {
        return declared(type).stream()
                .filter(candidate -> candidate.getName().equals(method))
                .flatMap(candidate -> candidate.getIR().invokes(false))
                .filter(site -> site.getMethodRef().getName().equals("setAccessible"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no call of setAccessible in " + type + "#" + method));
    }

    /** The fixture's {@code Method#invoke} site in {@code invokeAll}. */
    private static Invoke reflectiveInvoke() {
        return declared("fixture.Driver").stream()
                .filter(method -> method.getName().equals("invokeAll"))
                .flatMap(method -> method.getIR().invokes(false))
                .filter(site -> site.getMethodRef().getName().equals("invoke"))
                .findFirst()
                .orElseThrow();
    }

    private static Collection<JMethod> declared(final String type) {
        final JClass found =
                Objects.requireNonNull(World.get().getClassHierarchy().getClass(type), type);
        return found.getDeclaredMethods();
    }

    private static String owner(final Invoke site) {
        return site.getContainer().getDeclaringClass().getName();
    }

    private static Set<String> callees(final String method) {
        return graph.getOrDefault(method, Set.of());
    }

    /**
     * The direct callees of each caller of a graph: the targets of its sites, without its passage references
     * ({@code <site>~<passage set>}), which name library passages instead of callees.
     */
    private static Map<String, Set<String>> sites(final Path directory) throws IOException {
        final List<String> names = Files.readAllLines(directory.resolve("names.txt"), StandardCharsets.UTF_8);
        final Map<String, Set<String>> result = new HashMap<>();
        for (int shard = 0; shard < 16; shard++) {
            final Path file = directory.resolve(Integer.toHexString(shard) + ".txt");
            for (final String row : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                final String[] columns = row.split("\t", -1);
                final Set<String> callees =
                        result.computeIfAbsent(names.get(Integer.parseInt(columns[0])), key -> new HashSet<>());
                for (final String site : columns[1].split(";", -1)) {
                    addTargets(names, site, callees);
                }
            }
        }
        return result;
    }

    /** Adds the targets of one site ({@code <site>:<id>,<id>...}; a passage reference has none) to some callees. */
    private static void addTargets(final List<String> names, final String site, final Set<String> callees) {
        final int colon = site.indexOf(':');
        if (colon < 0) {
            return;
        }
        for (final String id : site.substring(colon + 1).split(",", -1)) {
            callees.add(names.get(Integer.parseInt(id)));
        }
    }

    /** The methods main reaches, from the graph's ranges of name indexes ({@code <first>-<last>} or one index). */
    private static Set<String> mainReached(final Path directory) throws IOException {
        final List<String> names = Files.readAllLines(directory.resolve("names.txt"), StandardCharsets.UTF_8);
        final Set<String> reached = new HashSet<>();
        for (final String line : Files.readAllLines(directory.resolve("mainreach.txt"), StandardCharsets.UTF_8)) {
            for (final String range : line.split(",", -1)) {
                if (range.isBlank()) {
                    continue;
                }
                final int dash = range.indexOf('-');
                final int first = Integer.parseInt(dash < 0 ? range : range.substring(0, dash));
                final int last = dash < 0 ? first : Integer.parseInt(range.substring(dash + 1));
                for (int index = first; index <= last; index++) {
                    reached.add(names.get(index));
                }
            }
        }
        return reached;
    }
}
