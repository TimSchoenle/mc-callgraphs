package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.config.LoggerConfigs;

/**
 * Objects moved through {@code Unsafe} accesses on a static field base ({@code Unsafe#staticFieldBase}) in the call
 * graph: Tai-e with the module's own plugin list on a fixture compiled in the test, only the fixture analysed. Each
 * access moves an object of its own class, so a call on the object read back has that class's method as a target only
 * when the access is modelled.
 */
@SlowTest
class UnsafeStaticBaseGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.lang.reflect.Field;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }
            final class Loaded implements Task { public void run() { } }

            final class Holder {
                static Task slot;
                static Task loaded;
            }

            public final class Driver {
                static Unsafe unsafe;

                public static void main(String[] args) throws Exception {
                    run();
                    server();
                }

                static void run() throws Exception {
                    Field slot = Holder.class.getDeclaredField("slot");
                    Object base = unsafe.staticFieldBase(slot);
                    unsafe.putObject(base, unsafe.staticFieldOffset(slot), new Stored());
                    Holder.slot.run();
                    Holder.loaded = new Loaded();
                    Field loaded = Holder.class.getDeclaredField("loaded");
                    ((Task) unsafe.getObject(unsafe.staticFieldBase(loaded), unsafe.staticFieldOffset(loaded))).run();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /** A static field base of a field the plugin cannot name: the class it writes is unknown, so the run is refused. */
    private static final String REFUSED = """
            package refused;

            import java.lang.reflect.Field;
            import sun.misc.Unsafe;

            public final class Driver {
                static Unsafe unsafe;
                static Field field;

                public static void main(String[] args) {
                    unsafe.putObject(unsafe.staticFieldBase(field), unsafe.staticFieldOffset(field), new Object());
                    server();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * A static field base of a {@code Field} parameter that the method assigns a lookup of {@code Holder.held} on one
     * path only: its value on entry (the caller's {@code Other.other}) names another class, so the run is refused.
     */
    private static final String REASSIGNED = """
            package reassigned;

            import java.lang.reflect.Field;
            import sun.misc.Unsafe;

            final class Holder {
                static Object held;
            }

            final class Other {
                static Object other;
            }

            public final class Driver {
                static Unsafe unsafe;

                public static void main(String[] args) throws NoSuchFieldException {
                    put(Other.class.getDeclaredField("other"), new Object());
                    server();
                }

                static void put(Field field, Object value) throws NoSuchFieldException {
                    if (field == null) {
                        field = Holder.class.getDeclaredField("held");
                    }
                    unsafe.putObject(unsafe.staticFieldBase(field), unsafe.staticFieldOffset(field), value);
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * {@code sun.misc.Unsafe#staticFieldBase} reached by reflection, so no call of it is modelled: the base the call
     * inside it returns stands for the declaring classes of the {@code Field} objects its parameter holds, here
     * {@code Holder}, so the object stored through it reaches {@code Holder.held}.
     */
    private static final String REFLECTED = """
            package reflected;

            import java.lang.reflect.Field;
            import java.lang.reflect.Method;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            final class Holder {
                static Task held;
            }

            public final class Driver {
                static final Unsafe UNSAFE = Unsafe.getUnsafe();

                public static void main(String[] args) throws Exception {
                    run();
                    server();
                }

                static void run() throws Exception {
                    Field held = Holder.class.getDeclaredField("held");
                    Method base = Unsafe.class.getMethod("staticFieldBase", Field.class);
                    UNSAFE.putObject(base.invoke(UNSAFE, held), UNSAFE.staticFieldOffset(held), new Stored());
                    Holder.held.run();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * {@code sun.misc.Unsafe#staticFieldBase} reached by reflection with a {@code Field} of {@code First} (with the
     * static reference fields given), and later with one of {@code Late}: only {@code Starter#run}, reached through the
     * load on the base, assigns that field. The store on the base made before must reach {@code Late.held} too once
     * the base stands for {@code Late}: through the summaries made before (two fields), or applied again (one field).
     */
    private static final String LATE = """
            package late;

            import java.lang.reflect.Field;
            import java.lang.reflect.Method;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            final class Starter implements Task {
                public void run() {
                    try {
                        Driver.late = Late.class.getDeclaredField("held");
                    } catch (NoSuchFieldException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }

            final class First {
                FIRST_FIELDS
            }

            final class Late {
                static Task held;
            }

            public final class Driver {
                static final Unsafe UNSAFE = Unsafe.getUnsafe();
                static Field late;

                public static void main(String[] args) throws Exception {
                    run();
                    server();
                }

                static void run() throws Exception {
                    First.slot = new Starter();
                    Field slot = First.class.getDeclaredField("slot");
                    Method base = Unsafe.class.getMethod("staticFieldBase", Field.class);
                    Object first = base.invoke(UNSAFE, slot);
                    ((Task) UNSAFE.getObject(first, UNSAFE.staticFieldOffset(slot))).run();
                    UNSAFE.putObject(first, UNSAFE.staticFieldOffset(slot), new Stored());
                    Object grown = base.invoke(UNSAFE, late);
                    check();
                }

                static void check() {
                    Late.held.run();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * {@code sun.misc.Unsafe#staticFieldBase} reached by reflection with a {@code Field} object that
     * {@code Field#copy} allocates, which names no member to the analysis: its root, the member object of
     * {@code Holder.held}, names {@code Holder}, so the run is not refused.
     */
    private static final String UNRESOLVED = """
            package unresolved;

            import java.lang.reflect.Field;
            import java.lang.reflect.Method;
            import sun.misc.Unsafe;

            final class Holder {
                static Object held;
            }

            public final class Driver {
                static final Unsafe UNSAFE = Unsafe.getUnsafe();

                public static void main(String[] args) throws Exception {
                    Field held = Holder.class.getDeclaredField("held");
                    Method copy = Field.class.getDeclaredMethod("copy");
                    Field copied = (Field) copy.invoke(held);
                    Method base = Unsafe.class.getMethod("staticFieldBase", Field.class);
                    UNSAFE.putObject(base.invoke(UNSAFE, copied), UNSAFE.staticFieldOffset(copied), new Object());
                    server();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * {@code jdk.internal.misc.Unsafe#staticFieldBase} reached by reflection with a {@code Field} object (FIELD_ARG):
     * the result of the reflective call is a base of its own that stands for the classes of the {@code Field} objects
     * the method's parameter holds, so the object stored through it reaches {@code Holder.held} when they name
     * {@code Holder}.
     */
    private static final String JDK_EDGE = """
            package PACKAGE;

            import java.lang.reflect.Field;
            import java.lang.reflect.Method;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            final class Holder {
                static Task held;
            }

            public final class Driver {
                static final Unsafe UNSAFE = Unsafe.getUnsafe();

                public static void main(String[] args) throws Exception {
                    run();
                    server();
                }

                static void run() throws Exception {
                    Field held = Holder.class.getDeclaredField("held");
                    Class<?> type = Class.forName("jdk.internal.misc.Unsafe");
                    Object unsafe = type.getMethod("getUnsafe").invoke(null);
                    Method base = type.getMethod("staticFieldBase", Field.class);
                    Object found = base.invoke(unsafe, FIELD_ARG);
                    UNSAFE.putObject(found, UNSAFE.staticFieldOffset(held), new Stored());
                    Holder.held.run();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * {@code sun.misc.Unsafe#staticFieldBase} reached by reflection with a {@code Field} object a reflective call of
     * the constructor of {@code Field} makes, so no member object: it stands for the classes of the {@code Class}
     * objects its field {@code clazz} holds, here those the constructor gets (CLAZZ and {@code Object}).
     */
    private static final String MADE = """
            package PACKAGE;

            import java.lang.reflect.Constructor;
            import java.lang.reflect.Field;
            import java.lang.reflect.Method;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            final class Holder {
                static Task held;
            }

            public final class Driver {
                static final Unsafe UNSAFE = Unsafe.getUnsafe();

                public static void main(String[] args) throws Exception {
                    run();
                    server();
                }

                static void run() throws Exception {
                    Constructor<?> make = Field.class.getDeclaredConstructors()[0];
                    Field made = (Field) make.newInstance(CLAZZ, "held", Object.class, 8, false, 0, null, null);
                    Method base = Unsafe.class.getMethod("staticFieldBase", Field.class);
                    UNSAFE.putObject(base.invoke(UNSAFE, made), 0L, new Stored());
                    Holder.held.run();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * A shape of a whole program that was refused: {@code jdk.internal.misc.Unsafe#staticFieldBase} reached by {@code Method.invoke}
     * with a {@code Field#copy} of {@code Holder.held} into whose fields a reflectively reached coarse
     * {@code putReferenceOpaque} (an offset the analysis cannot trace) stores the unknown class
     * ({@code Class#arrayType}): the base stands for every class, so the object stored through it reaches
     * {@code Holder.held} and {@code Other.other}, which no {@code Field} object names.
     */
    private static final String EVERY_CLASS = """
            package every;

            import java.lang.reflect.Field;
            import java.lang.reflect.Method;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            final class Holder {
                static Task held;
            }

            final class Other {
                static Task other;
            }

            public final class Driver {
                static final Unsafe UNSAFE = Unsafe.getUnsafe();

                public static void main(String[] args) throws Exception {
                    run();
                    server();
                }

                static void run() throws Exception {
                    Field held = Holder.class.getDeclaredField("held");
                    Field copied = (Field) Field.class.getDeclaredMethod("copy").invoke(held);
                    Class<?> type = Class.forName("jdk.internal.misc.Unsafe");
                    Object unsafe = type.getMethod("getUnsafe").invoke(null);
                    Method put = type.getMethod("putReferenceOpaque", Object.class, long.class, Object.class);
                    put.invoke(unsafe, copied, Long.valueOf(System.nanoTime()), Holder.class.arrayType());
                    Method base = type.getMethod("staticFieldBase", Field.class);
                    Object found = base.invoke(unsafe, copied);
                    UNSAFE.putObject(found, UNSAFE.staticFieldOffset(held), new Stored());
                    Holder.held.run();
                    Other.other.run();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * {@code sun.misc.Unsafe#staticFieldBase} reached by a direct call with the {@code Field} of {@code Holder.held}
     * first, and by reflection with the same object only in {@code Starter#run}, reached through the load on the
     * direct base: the reflective call adds no object to the method's parameter, so only the objects the parameter
     * held when its base was made name {@code Holder}.
     */
    private static final String ORDER = """
            package order;

            import java.lang.reflect.Field;
            import java.lang.reflect.Method;
            import sun.misc.Unsafe;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }

            final class Starter implements Task {
                public void run() {
                    try {
                        Method base = Unsafe.class.getMethod("staticFieldBase", Field.class);
                        Driver.UNSAFE.putObject(base.invoke(Driver.UNSAFE, Driver.held), 0L, new Stored());
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }

            final class Holder {
                static Task gate;
                static Task held;
            }

            public final class Driver {
                static final Unsafe UNSAFE = Unsafe.getUnsafe();
                static Field held;

                public static void main(String[] args) throws Exception {
                    run();
                    check();
                    server();
                }

                static void run() throws Exception {
                    Field local = Holder.class.getDeclaredField("held");
                    held = local;
                    Holder.gate = new Starter();
                    Object direct = UNSAFE.staticFieldBase(local);
                    Field gate = Holder.class.getDeclaredField("gate");
                    ((Task) UNSAFE.getObject(direct, UNSAFE.staticFieldOffset(gate))).run();
                }

                static void check() {
                    Holder.held.run();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String RUN = "fixture/Driver#run()V";
    private static final String SERVER_GETTER = "fixture/Driver#server()Lfixture/Driver$Server;";

    @TempDir
    static Path root;

    private static Map<String, Map<Integer, Set<String>>> graph = Map.of();
    private static List<String> unresolved = List.of();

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
                SERVER_GETTER,
                List.of("client fixture", "format 1"));
        graph = ObjectMethodsGraphTest.sites(out);
        unresolved = Files.readAllLines(out.resolve("unresolved.txt"), StandardCharsets.UTF_8);
    }

    @Test
    void anObjectStoredOnAStaticFieldBaseReachesTheStaticFieldsReaders() {
        assertThat(callees()).contains("fixture/Stored#run()V");
    }

    @Test
    void aLoadOnAStaticFieldBaseReturnsTheStaticFieldsObjects() {
        assertThat(callees()).contains("fixture/Loaded#run()V");
    }

    @Test
    void everyUnsafeReferenceAccessIsListedAsUnresolved() {
        assertThat(unresolved.stream()
                        .filter(row -> row.split("\t", -1)[2].equals("varhandle"))
                        .filter(row -> row.startsWith(RUN + "\t")))
                .as("the store and the load through Unsafe")
                .hasSize(2);
    }

    @Test
    void aStaticFieldBaseOfAnUnknownClassThatMovesAnObjectRefusesTheRun(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        assertRefused(refused, "refused", REFUSED, true, "from <refused.");
    }

    @Test
    void aStaticFieldBaseOfAFieldParameterTheMethodAlsoAssignsRefusesTheRun(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        assertRefused(refused, "reassigned", REASSIGNED, true, "from <reassigned.");
    }

    /** The JDK is analysed, so that the reflective call reaches the body of {@code sun.misc.Unsafe#staticFieldBase}. */
    @Test
    void aStaticFieldBaseMethodReachedByReflectionMovesObjectsIntoTheStaticFieldsOfItsFieldsClasses(
            @TempDir final Path reflected) throws IOException {
        assertThat(callees(analyseWithJdk(reflected, "reflected", REFLECTED), "reflected/Driver#run()V"))
                .contains("reflected/Stored#run()V");
    }

    @Test
    void aClassTheReflectedBaseNamesLaterGetsTheObjectsStoredOnTheBaseBeforeThroughItsSummaries(
            @TempDir final Path late) throws IOException {
        assertLateClassGetsTheStoredObject(late, "static Task slot; static Task other;");
    }

    @Test
    void aClassTheReflectedBaseNamesLaterGetsTheObjectsStoredOnTheBaseBeforeAppliedAgain(@TempDir final Path late)
            throws IOException {
        assertLateClassGetsTheStoredObject(late, "static Task slot;");
    }

    /** Asserts that {@link #LATE} with the given static fields of {@code First} moves the stored object late. */
    private static void assertLateClassGetsTheStoredObject(final Path late, final String firstFields)
            throws IOException {
        final Map<String, Map<Integer, Set<String>>> sites =
                analyseWithJdk(late, "late", LATE.replace("FIRST_FIELDS", firstFields));
        assertThat(callees(sites, "late/Driver#run()V"))
                .as("the load on the base reaches First.slot")
                .contains("late/Starter#run()V");
        assertThat(callees(sites, "late/Driver#check()V"))
                .as("the store on the base reaches Late.held once the base names Late")
                .contains("late/Stored#run()V");
    }

    @Test
    void aReflectedStaticFieldBaseOfACopiedFieldNamesTheClassOfItsRoot(@TempDir final Path copied) throws IOException {
        assertThat(analyseWithJdk(copied, "unresolved", UNRESOLVED))
                .as("the analysis ends without a refusal")
                .containsKey("unresolved/Driver#main([Ljava/lang/String;)V");
    }

    @Test
    void aReflectiveCallOfTheInternalStaticFieldBaseMovesObjectsIntoTheStaticFieldsOfItsFieldsClasses(
            @TempDir final Path jdkEdge) throws IOException {
        final String source = JDK_EDGE.replace("PACKAGE", "jdkedge").replace("FIELD_ARG", "held");
        assertThat(callees(analyseWithJdk(jdkEdge, "jdkedge", source), "jdkedge/Driver#run()V"))
                .contains("jdkedge/Stored#run()V");
    }

    @Test
    void aReflectiveCallOfTheInternalStaticFieldBaseWithACopiedFieldMovesObjectsIntoTheStaticFieldsOfItsRootsClass(
            @TempDir final Path copied) throws IOException {
        final String source = JDK_EDGE.replace("PACKAGE", "jdkunresolved")
                .replace("FIELD_ARG", "(Field) Field.class.getDeclaredMethod(\"copy\").invoke(held)");
        assertThat(callees(analyseWithJdk(copied, "jdkunresolved", source), "jdkunresolved/Driver#run()V"))
                .contains("jdkunresolved/Stored#run()V");
    }

    @Test
    void aStaticFieldBaseOfAFieldWhoseClazzMayBeTheUnknownClassMovesObjectsIntoTheStaticFieldsOfEveryClass(
            @TempDir final Path every) throws IOException {
        assertThat(callees(analyseWithJdk(every, "every", EVERY_CLASS), "every/Driver#run()V"))
                .as("Holder.held receives the stored object")
                .contains("every/Stored#run()V");
        final String onlyOther = EVERY_CLASS.replace("Holder.held.run();", "");
        assertThat(callees(analyseWithJdk(every.resolve("other"), "every", onlyOther), "every/Driver#run()V"))
                .as("Other.other, which no Field object names, receives the stored object")
                .contains("every/Stored#run()V");
    }

    @Test
    void aReflectedStaticFieldBaseOfAMadeFieldThatNamesNoClassAtAllRefusesTheRun(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        // No Class object among the arguments: the reflection model passes an argument to every parameter of its type.
        final String source =
                MADE.replace("PACKAGE", "nameless").replace("CLAZZ", "null").replace("Object.class, 8", "null, 8");
        assertThat(refusal(refused, "nameless", source))
                .contains("static field base of a class the analysis cannot name")
                .contains("its clazz field holds no Class object");
    }

    @Test
    void aReflectedStaticFieldBaseOfAMadeFieldMovesObjectsIntoTheStaticFieldsOfItsClazz(@TempDir final Path made)
            throws IOException {
        final String source = MADE.replace("PACKAGE", "made").replace("CLAZZ", "Holder.class");
        assertThat(callees(analyseWithJdk(made, "made", source), "made/Driver#run()V"))
                .contains("made/Stored#run()V");
    }

    @Test
    void aReflectedStaticFieldBaseOfAMadeFieldWhoseClazzNamesNoClassStandsForEveryClass(@TempDir final Path unnamed)
            throws IOException {
        final String source = MADE.replace("PACKAGE", "unnamed").replace("CLAZZ", "Holder.class.arrayType()");
        assertThat(callees(analyseWithJdk(unnamed, "unnamed", source), "unnamed/Driver#run()V"))
                .contains("unnamed/Stored#run()V");
    }

    @Test
    void aReflectedStaticFieldBaseNamesTheClassesOfTheFieldObjectsItsParameterHeldBefore(@TempDir final Path order)
            throws IOException {
        assertThat(callees(analyseWithJdk(order, "order", ORDER), "order/Driver#check()V"))
                .contains("order/Stored#run()V");
    }

    /** Analyses a fixture package with the JDK and returns its call sites. */
    private static Map<String, Map<Integer, Set<String>>> analyseWithJdk(
            final Path directory, final String name, final String source) throws IOException {
        analyseWithReflection(directory, name, VarHandleGraphTest.compile(directory.resolve(name), name, source));
        return ObjectMethodsGraphTest.sites(directory.resolve(name + "-graph"));
    }

    /**
     * Analyses a fixture package with the JDK in a directory of its own and returns the stack trace text of the
     * refusal the analysis must end with.
     */
    private static String refusal(final Path directory, final String name, final String source) throws IOException {
        final Path own = directory.resolve("refusal");
        final Path jar = VarHandleGraphTest.compile(own.resolve(name), name, source);
        final StringWriter trace = new StringWriter();
        try {
            analyseWithReflection(own, name, jar);
        } catch (final RuntimeException refused) {
            // The refusal may arrive wrapped by the analysis framework: its whole trace is the text.
            refused.printStackTrace(new PrintWriter(trace));
        } finally {
            // The failed analysis leaves its log file appender attached; reset its logging (see assertRefused).
            LoggerConfigs.reconfigure();
        }
        assertThat(trace.toString()).as("the analysis is refused").isNotEmpty();
        return trace.toString();
    }

    /**
     * Analyses a compiled fixture package with the JDK into {@code <name>-graph} of a directory, with the client
     * profile's reflection options that give {@code Field} objects ({@code reflection-members}).
     */
    private static void analyseWithReflection(final Path directory, final String name, final Path jar)
            throws IOException {
        CallGraphRun.analyse(
                directory.resolve(name + "-graph"),
                directory.resolve(name + "-work"),
                jar,
                List.of(),
                name + ".Driver",
                List.of(),
                List.of(),
                List.of(),
                EncapsulatedAccessorGraphTest.OPTIONS + ObjectMethodsGraphTest.modulePlugins(),
                name + "/Driver#server()L" + name + "/Driver$Server;",
                List.of("client " + name, "format 1"));
    }

    /**
     * Asserts that the analysis of a fixture package refuses the run for a static field base of an unknown class.
     *
     * @param onlyApp whether only the fixture is analysed, else the JDK too
     * @param from the text of the refusal that names the method of the base's call
     */
    private static void assertRefused(
            final Path refused, final String name, final String source, final boolean onlyApp, final String from)
            throws IOException {
        final Path jar = VarHandleGraphTest.compile(refused.resolve(name), name, source);
        assertThatThrownBy(() -> CallGraphRun.analyse(
                        refused.resolve(name + "-graph"),
                        refused.resolve(name + "-work"),
                        jar,
                        List.of(),
                        name + ".Driver",
                        List.of(),
                        List.of(),
                        List.of(),
                        "cs:ci;implicit-entries:false;only-app:" + onlyApp + ";handle-invokedynamic:false;"
                                + ObjectMethodsGraphTest.modulePlugins(),
                        name + "/Driver#server()L" + name + "/Driver$Server;",
                        List.of("client " + name, "format 1")))
                .hasStackTraceContaining("static field base of a class the analysis cannot name")
                .hasStackTraceContaining(from);
        // The failed analysis leaves its log file appender attached; reset its logging so a later analysis in this
        // JVM closes its own log file when it finishes.
        LoggerConfigs.reconfigure();
    }

    private static Set<String> callees() {
        return callees(graph, RUN);
    }

    private static Set<String> callees(final Map<String, Map<Integer, Set<String>>> sites, final String method) {
        final Set<String> callees = new HashSet<>();
        sites.getOrDefault(method, Map.of()).values().forEach(callees::addAll);
        return callees;
    }
}
