package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.plugin.reflection.UnresolvedReflection;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;

/**
 * Option {@code serial-fills-created} ({@link CallGraphRun#SERIAL_FILLS_CREATED_OPTION}): the serialization field
 * reflector model fills only objects a stream made. Tai-e with the module's own plugin list and
 * {@link DeserializationPlugin} (so a stream yields objects) on one program, without and with the option.
 *
 * <p>The program writes objects it made itself with {@code new} and reads others back. The context object that
 * {@code defaultWriteObject} and {@code defaultReadObject} both take their object from is one class of the JDK, so the
 * analysis hands the written objects to the reader as well. Each {@code Seen} method is called with one field of one
 * object, so its parameter holds what the analysis lets that field hold. The same jar runs in the test's JVM: what a
 * field of a really read object holds there must be in the graph.
 */
@SlowTest
class SerialFillsCreatedGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.io.ByteArrayInputStream;
            import java.io.ByteArrayOutputStream;
            import java.io.Externalizable;
            import java.io.IOException;
            import java.io.InvalidObjectException;
            import java.io.ObjectInput;
            import java.io.ObjectInputStream;
            import java.io.ObjectOutput;
            import java.io.ObjectOutputStream;
            import java.io.Serializable;
            import java.lang.reflect.InvocationHandler;
            import java.lang.reflect.Method;
            import java.lang.reflect.Proxy;
            import java.util.ArrayList;
            import java.util.List;

            final class Seen {
                static final List<String> ROWS = new ArrayList<>();
                private static void row(String field, Object value) {
                    if (value != null) { ROWS.add(field + " " + value.getClass().getName()); }
                }
                static void written(Object value) { row("written", value); }
                static void hooked(Object value) { row("hooked", value); }
                static void inherited(Object value) { row("inherited", value); }
                static void bare(Object value) { row("bare", value); }
                static void linked(Object value) { row("linked", value); }
                static void swapped(Object value) { row("swapped", value); }
                static void component(Object value) { row("component", value); }
                static void constant(Object value) { row("constant", value); }
                static void external(Object value) { row("external", value); }
                static void picked(Object value) { row("picked", value); }
                static void fixed(Object value) { row("fixed", value); }
                static void handler(Object value) { row("handler", value); }
            }

            final class Named { }

            final class Task implements Serializable { }

            class Parent implements Serializable {
                Object inherited;
            }

            final class Hooked extends Parent {
                Object task;
                private void writeObject(ObjectOutputStream out) throws IOException { out.defaultWriteObject(); }
                private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
                    in.defaultReadObject();
                }
            }

            final class Bare implements Serializable {
                Object task;
                Bare next;
            }

            final class Stand implements Serializable {
                Object task;
                private Object readResolve() { Result made = new Result(); made.task = this.task; return made; }
            }

            final class Result { Object task; }

            record Pair(Object component) implements Serializable { }

            final class Outside implements Externalizable {
                Object task;
                public Outside() { }
                public void writeExternal(ObjectOutput out) throws IOException { out.writeObject(this.task); }
                public void readExternal(ObjectInput in) throws IOException, ClassNotFoundException {
                    this.task = in.readObject();
                }
            }

            final class Picking implements Serializable {
                Object task;
                private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
                    this.task = in.readFields().get("task", null);
                }
            }

            final class Fixed implements Serializable {
                final Object task;
                Fixed(Object task) { this.task = task; }
            }

            interface Action { Object act(); }

            final class Handler implements InvocationHandler, Serializable {
                Object task;
                public Object invoke(Object proxy, Method method, Object[] args) { return this.task; }
            }

            enum Colour { RED; Object extra = new StringBuilder(); }

            public final class Driver {

                public static void main(String[] args) throws Exception {
                    Hooked hooked = new Hooked();
                    Object early = hooked.task;
                    hooked.task = null;
                    Seen.written(early);
                    write(hooked);
                    written(hooked);
                    look(new ObjectInputStream(new ByteArrayInputStream(new byte[0])).readObject());
                    create(Named.class);
                    server();
                }

                static void written(Hooked hooked) { Seen.written(hooked.task); }

                static byte[] write(Object value) throws IOException {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    ObjectOutputStream out = new ObjectOutputStream(bytes);
                    out.writeObject(value);
                    out.flush();
                    return bytes.toByteArray();
                }

                static void look(Object read) {
                    if (read instanceof Hooked hooked) {
                        Seen.hooked(hooked.task);
                        Seen.inherited(hooked.inherited);
                    }
                    if (read instanceof Bare bare) {
                        Seen.bare(bare.task);
                        Seen.linked(bare.next);
                    }
                    if (read instanceof Result result) { Seen.swapped(result.task); }
                    if (read instanceof Pair pair) { Seen.component(pair.component()); }
                    if (read instanceof Colour colour) { Seen.constant(colour.extra); }
                    if (read instanceof Outside outside) { Seen.external(outside.task); }
                    if (read instanceof Picking picking) { Seen.picked(picking.task); }
                    if (read instanceof Fixed fixed) { Seen.fixed(fixed.task); }
                    if (read instanceof Action) { Seen.handler(Proxy.getInvocationHandler(read)); }
                }

                /** Runs in the test's JVM only, by its name: real streams, whose fields the graph must hold. */
                public static List<String> observe() throws Exception {
                    Hooked hooked = new Hooked();
                    hooked.task = new Task();
                    hooked.inherited = new Task[] { new Task() };
                    Bare bare = new Bare();
                    bare.task = Colour.RED;
                    bare.next = bare;
                    Stand stand = new Stand();
                    stand.task = new Task();
                    Outside outside = new Outside();
                    outside.task = new Task();
                    Picking picking = new Picking();
                    picking.task = new Task();
                    Object proxy = Proxy.newProxyInstance(
                            Action.class.getClassLoader(), new Class<?>[] {Action.class}, new Handler());
                    for (Object one : new Object[] {
                            hooked, bare, stand, new Pair(new Task()), Colour.RED,
                            outside, picking, new Fixed(new Task()), proxy}) {
                        look(new ObjectInputStream(new ByteArrayInputStream(write(one))).readObject());
                    }
                    return Seen.ROWS;
                }

                /** Two reflective calls: the body shows the first one's class, the second one's comes from a caller. */
                static void create(Class<?> given) throws Exception {
                    shown();
                    handed(given);
                }

                static Object shown() throws Exception {
                    Class<?> type = Class.forName("fixture.Named");
                    return type.getDeclaredConstructor().newInstance();
                }

                static Object handed(Class<?> given) throws Exception {
                    return given.getDeclaredConstructor().newInstance();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;"
            + "reflection-inference:string-constant;serial-stores-deserializable:true;";

    private static final String NEW_INSTANCE = "<java.io.ObjectStreamClass: java.lang.Object newInstance()>";
    private static final String REFLECTION =
            "<java.io.ObjectStreamReflection: void defaultReadObject(java.io.ObjectStreamClass,java.lang.Object,"
                    + "java.io.ObjectInputStream)>";

    @TempDir
    static Path root;

    private static final Map<String, Set<String>> OFF = new HashMap<>();
    private static final Map<String, Set<String>> ON = new HashMap<>();
    private static final Map<String, Set<String>> OPEN = new HashMap<>();
    private static Set<String> sources = Set.of();

    @BeforeAll
    static void analyse() throws IOException {
        solve("off", "", OFF);
        solve("on", "serial-fills-created:true;", ON);
        sources =
                StreamFilledObjects.sources(
                                World.get().getClassHierarchy(),
                                store().getInvokeExp().getArg(0),
                                store())
                        .stream()
                        .map(source -> source.getMethod().getSignature())
                        .collect(Collectors.toSet());
    }

    /** The reflector's store, in the last analysed world. */
    private static Invoke store() {
        final List<Invoke> stores = Objects.requireNonNull(
                        World.get().getClassHierarchy().getJREClass("java.io.ObjectStreamClass$FieldReflector"))
                .getDeclaredMethods()
                .stream()
                .filter(method -> !method.isAbstract())
                .flatMap(method -> method.getIR().invokes(false))
                .filter(call -> call.getMethodRef().getName().equals("putReference"))
                .toList();
        assertThat(stores).hasSize(1);
        return stores.getFirst();
    }

    /** Fills a map with the classes of the objects each {@code Seen} parameter holds. */
    private static void solve(final String name, final String rules, final Map<String, Set<String>> seen)
            throws IOException {
        final Path base = root.resolve(name);
        CallGraphRun.analyse(
                base.resolve("graph"),
                base.resolve("work"),
                VarHandleGraphTest.compile(base.resolve("fixture"), "fixture", FIXTURE),
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                OPTIONS
                        + rules
                        + ObjectMethodsGraphTest.modulePlugins()
                                .replace(
                                        CallGraphDump.class.getName(),
                                        DeserializationPlugin.class.getName() + "," + CallGraphDump.class.getName()),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        OPEN.put(
                name,
                result.<Set<Invoke>>getResult(UnresolvedReflection.KEY, Set.of()).stream()
                        .map(call -> call.getContainer().getDeclaringClass().getName() + "#"
                                + call.getContainer().getName() + " "
                                + (call.isDynamic()
                                        ? "dynamic"
                                        : call.getMethodRef().getName()))
                        .collect(Collectors.toSet()));
        for (final JMethod method : Objects.requireNonNull(
                        World.get().getClassHierarchy().getClass("fixture.Seen"))
                .getDeclaredMethods()) {
            if (method.getParamCount() == 1) {
                final Var value = method.getIR().getParam(0);
                seen.put(
                        method.getName(),
                        result.getPointsToSet(value).stream()
                                .map(object -> object.getType().getName())
                                .collect(Collectors.toCollection(TreeSet::new)));
            }
        }
    }

    /** The planted wrong object: without the option the stream's values reach the field of an object only written. */
    @Test
    void withoutTheOptionAWrittenObjectIsFilled() {
        assertThat(OFF.get("written")).contains("fixture.Task");
    }

    /** With it nothing reaches the object, which a plain {@code new} made and no stream fills. */
    @Test
    void withTheOptionAWrittenObjectIsNotFilled() {
        assertThat(ON.get("written")).isEmpty();
    }

    /**
     * Every field of an object a stream made holds with the option what it held without, but for objects of classes that
     * are not serializable: a stream makes none, they came out of fields the reflector had filled wrongly.
     */
    @Test
    void anObjectFromTheStreamKeepsAllItsValues() {
        assertThat(ON.get("hooked")).contains("fixture.Task");
        for (final String field : List.of(
                "hooked",
                "inherited",
                "bare",
                "linked",
                "swapped",
                "component",
                "external",
                "picked",
                "fixed",
                "handler")) {
            final Set<String> lost = new TreeSet<>(OFF.get(field));
            lost.removeAll(ON.get(field));
            assertThat(lost)
                    .as(field)
                    .noneMatch(name -> name.startsWith("fixture."))
                    .noneMatch(SerialFillsCreatedGraphTest::isSerializable);
            assertThat(ON.get(field)).as(field).isNotEmpty();
        }
    }

    /**
     * What the JVM puts into the fields of really read objects is in the graph with the option. The array and the enum
     * constant, with its field, are the exceptions, with and without the option: only the stream names their class, so
     * no solve hands one out, and the mark of
     * {@link #theCallsAStreamDecidesAreMarkedAsNotWhollyKnown()} says so.
     */
    @Test
    void whatARealStreamFillsIsInTheGraph() throws Exception {
        final URL jar = root.resolve("on/fixture/fixture.jar").toUri().toURL();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar}, ClassLoader.getPlatformClassLoader())) {
            final List<?> rows = (List<?>)
                    loader.loadClass("fixture.Driver").getMethod("observe").invoke(null);
            assertThat(rows).hasSize(11);
            for (final Object row : rows) {
                final String[] parts = Objects.requireNonNull(row).toString().split(" ", -1);
                if (parts[0].equals("constant")) {
                    assertThat(OFF.get("constant")).isEmpty();
                } else if (parts[1].equals("[Lfixture.Task;") || parts[1].equals("fixture.Colour")) {
                    assertThat(OFF.get(parts[0]))
                            .as(row.toString())
                            .isNotEmpty()
                            .doesNotContain("fixture.Task[]", "fixture.Colour");
                } else {
                    assertThat(ON.get(parts[0])).as(row.toString()).contains(parts[1]);
                }
            }
        }
    }

    /**
     * The JDK's code leads to the stream's own instantiation, and from JDK 25 on to the object a serialization library
     * hands to the method handle of {@code ReflectionFactory}; to nothing else.
     */
    @Test
    void theJdksCodeNamesTheObjectsAStreamMakes() {
        final boolean handle = World.get().getClassHierarchy().getJREClass("java.io.ObjectStreamReflection") != null;
        assertThat(sources).isEqualTo(handle ? Set.of(NEW_INSTANCE, REFLECTION) : Set.of(NEW_INSTANCE));
    }

    /** Who asks at a place that hands an object of a stream on is told that the objects there are not all. */
    @Test
    void theCallsAStreamDecidesAreMarkedAsNotWhollyKnown() {
        final List<String> decided = List.of(
                "fixture.Driver#main readObject",
                "java.io.ObjectInputStream$FieldValues#<init> readObject0",
                "java.io.ObjectStreamClass#newInstance newInstance",
                "java.io.ObjectStreamClass$FieldReflector#setObjFieldValues putReference");
        final String lookup = "java.io.ObjectInputStream#resolveClass forName";
        assertThat(OPEN.get("on")).containsAll(decided).contains(lookup);
        assertThat(OPEN.get("off")).contains(lookup);
        assertThat(OPEN.get("off")).doesNotContain("fixture.Driver#main readObject");
    }

    /** Whether a class of the last analysed world is serializable; an array counts as one. */
    private static boolean isSerializable(final String name) {
        final ClassHierarchy hierarchy = World.get().getClassHierarchy();
        final JClass type = hierarchy.getClass(name);
        return type == null || hierarchy.isSubclass(hierarchy.getJREClass("java.io.Serializable"), type);
    }

    /** A reflective call whose class comes from elsewhere is marked, one whose body shows it is not. */
    @Test
    void aReflectiveCallIsMarkedUnlessItsBodyShowsWhatItRuns() {
        assertThat(OPEN.get("off"))
                .doesNotContain("fixture.Driver#shown newInstance", "fixture.Driver#handed newInstance");
        assertThat(OPEN.get("on"))
                .contains("fixture.Driver#handed newInstance")
                .doesNotContain("fixture.Driver#shown newInstance");
    }

    @Test
    void theOptionIsAnUnsafeRuleOption() {
        assertThat(CallGraphRun.unsafeRulesOption("cs:ci;serial-fills-created:true"))
                .containsExactly(CallGraphRun.SERIAL_FILLS_CREATED_OPTION);
        assertThat(CallGraphRun.taieOptions("cs:ci;serial-fills-created:true")).isEqualTo("cs:ci");
    }
}
