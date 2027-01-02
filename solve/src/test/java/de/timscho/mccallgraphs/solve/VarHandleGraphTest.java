package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.config.LoggerConfigs;

/**
 * Objects moved through {@code VarHandle} accesses in the call graph: Tai-e with the module's own plugin list on a
 * fixture compiled in the test, only the fixture analysed. Each access moves an object of its own class, so a call on
 * the object read back has that class's method as a target only when the access is modelled. A handle or lookup
 * parameter that the method reassigns on one path only names no field: its value on entry may be any handle.
 */
@SlowTest
class VarHandleGraphTest {

    private static final JavaCompiler COMPILER =
            Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");

    /**
     * The files of every {@link #compile} without a class path of its own: the JDK's and the test class path's
     * listings are read once per JVM, not once per fixture. A class path given to a compile stays in its file manager,
     * so such a compile gets its own.
     */
    private static final StandardJavaFileManager FILES = COMPILER.getStandardFileManager(null, null, null);

    private static final String FIXTURE = """
            package fixture;

            import java.lang.invoke.MethodHandles;
            import java.lang.invoke.VarHandle;
            import jdk.internal.invoke.MhUtil;

            interface Task { void run(); }

            final class Stored implements Task { public void run() { } }
            final class Loaded implements Task { public void run() { } }
            final class Element implements Task { public void run() { } }
            final class Global implements Task { public void run() { } }
            final class Swapped implements Task { public void run() { } }
            final class Expected implements Task { public void run() { } }
            final class Unknown implements Task { public void run() { } }
            final class StaticLoaded implements Task { public void run() { } }
            final class Reassigned implements Task { public void run() { } }
            final class Looked implements Task { public void run() { } }

            final class Pair {
                static final VarHandle A;
                static final VarHandle B;

                static {
                    try {
                        MethodHandles.Lookup lookup = MethodHandles.lookup();
                        A = lookup.findVarHandle(Pair.class, "a", Task.class);
                        B = lookup.findVarHandle(Pair.class, "b", Task.class);
                    } catch (ReflectiveOperationException e) {
                        throw new ExceptionInInitializerError(e);
                    }
                }

                Task a;
                Task b;
            }

            final class Other {
                Task x;

                static MethodHandles.Lookup lookup() { return MethodHandles.lookup(); }
            }

            final class Box {
                static final VarHandle VALUE;
                static final VarHandle CURRENT;
                static final VarHandle ELEMENTS = MethodHandles.arrayElementVarHandle(Task[].class);

                static {
                    try {
                        MethodHandles.Lookup lookup = MethodHandles.lookup();
                        VALUE = lookup.findVarHandle(Box.class, "value", Task.class);
                        CURRENT = lookup.findStaticVarHandle(Box.class, "current", Task.class);
                    } catch (ReflectiveOperationException e) {
                        throw new ExceptionInInitializerError(e);
                    }
                }

                static Task current;
                Task value;
            }

            final class Holder {
                VarHandle handle;
                Task slot;
            }

            final class FromInterface implements Task { public void run() { } }
            final class FromSuper implements Task { public void run() { } }

            interface Named { Task X = new FromInterface(); }

            class Base { static Task X; }

            final class Derived extends Base implements Named {
                // Of another type: the JVM resolves a field by name and type, so this one is passed over.
                static Object X;
                static final VarHandle INHERITED;

                static {
                    try {
                        // The JVM resolves X in Derived's superinterfaces before its superclass: Named.X, not Base.X.
                        INHERITED = MethodHandles.lookup().findStaticVarHandle(Derived.class, "X", Task.class);
                    } catch (ReflectiveOperationException e) {
                        throw new ExceptionInInitializerError(e);
                    }
                }
            }

            public final class Driver {
                public static void main(String[] args) {
                    run(new Holder());
                    server();
                }

                static void run(Holder holder) {
                    Box stored = new Box();
                    Box.VALUE.setRelease(stored, new Stored());
                    stored.value.run();
                    Box loaded = new Box();
                    loaded.value = new Loaded();
                    ((Task) Box.VALUE.getAcquire(loaded)).run();
                    Task[] elements = new Task[1];
                    Box.ELEMENTS.setVolatile(elements, 0, new Element());
                    elements[0].run();
                    Box.CURRENT.set(new Global());
                    Box.current.run();
                    Box.current = new StaticLoaded();
                    ((Task) Box.CURRENT.getAcquire()).run();
                    Box swapped = new Box();
                    boolean unused = Box.VALUE.compareAndSet(swapped, new Expected(), new Swapped());
                    swapped.value.run();
                    holder.handle.set(holder, new Unknown());
                    holder.slot.run();
                    Pair pair = new Pair();
                    reassigned(Pair.B, pair, Boolean.getBoolean("reset"));
                    readB(pair);
                    Other other = new Other();
                    viaLookup(Other.lookup(), other, Boolean.getBoolean("reset"));
                    readX(other);
                    Base.X = new FromSuper();
                    Named.X.run();
                    readInherited();
                }

                static void readInherited() { ((Task) Derived.INHERITED.get()).run(); }

                Task x;

                static void reassigned(VarHandle handle, Pair pair, boolean reset) {
                    if (reset) {
                        handle = Pair.A;
                    }
                    handle.setVolatile(pair, new Reassigned());
                }

                static void readB(Pair pair) { pair.b.run(); }

                static void viaLookup(MethodHandles.Lookup lookup, Other other, boolean reset) {
                    if (reset) {
                        lookup = MethodHandles.lookup();
                    }
                    // A lookup of Other on the path without the reset: the handle is for Other.x, not Driver.x.
                    VarHandle handle = MhUtil.findVarHandle(lookup, "x", Task.class);
                    handle.set(other, new Looked());
                }

                static void readX(Other other) { other.x.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /** A static handle the plugin cannot resolve: the field it writes is unknown, so the run is refused. */
    private static final String REFUSED = """
            package refused;

            import java.lang.invoke.VarHandle;

            public final class Driver {
                static VarHandle handle;

                public static void main(String[] args) {
                    handle.set(new Object());
                    server();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    /**
     * A static handle of a field two superinterfaces of its class declare with the same name and type: which one the
     * JVM resolves depends on the order of the interfaces, so the handle stays unresolved and the run is refused.
     */
    private static final String AMBIGUOUS = """
            package ambiguous;

            import java.lang.invoke.MethodHandles;
            import java.lang.invoke.VarHandle;

            interface First { Object X = new Object(); }

            interface Second { Object X = new Object(); }

            final class Both implements First, Second { }

            public final class Driver {
                static final VarHandle HANDLE;

                static {
                    try {
                        HANDLE = MethodHandles.lookup().findStaticVarHandle(Both.class, "X", Object.class);
                    } catch (ReflectiveOperationException e) {
                        throw new ExceptionInInitializerError(e);
                    }
                }

                public static void main(String[] args) {
                    HANDLE.set(new Object());
                    server();
                }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String RUN = "fixture/Driver#run(Lfixture/Holder;)V";
    private static final String REASSIGNED = "fixture/Driver#reassigned(Ljava/lang/invoke/VarHandle;Lfixture/Pair;Z)V";
    private static final String VIA_LOOKUP =
            "fixture/Driver#viaLookup(Ljava/lang/invoke/MethodHandles$Lookup;Lfixture/Other;Z)V";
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
                // MhUtil is internal to java.base: only the compiler needs it exported, the fixture never runs.
                compile(
                        root.resolve("fixture"),
                        "fixture",
                        FIXTURE,
                        "--add-exports",
                        "java.base/jdk.internal.invoke=ALL-UNNAMED"),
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
    void anObjectStoredThroughAFieldHandleReachesTheFieldsReaders() {
        assertThat(callees()).contains("fixture/Stored#run()V", "fixture/Swapped#run()V");
    }

    @Test
    void aFieldHandleLoadReturnsTheFieldsObjects() {
        assertThat(callees()).contains("fixture/Loaded#run()V");
    }

    @Test
    void arrayElementAndStaticFieldHandlesMoveTheirObjects() {
        assertThat(callees()).contains("fixture/Element#run()V", "fixture/Global#run()V");
    }

    @Test
    void aStaticFieldHandleLoadWithoutArgumentsReturnsTheFieldsObjects() {
        assertThat(callees()).contains("fixture/StaticLoaded#run()V");
    }

    @Test
    void theExpectedValueOfACompareAndSetIsNotStored() {
        assertThat(callees())
                .as("the expected value is compared, never written")
                .doesNotContain("fixture/Expected#run()V");
    }

    @Test
    void anUnresolvedHandleIsListedAndItsValueReachesEveryReferenceFieldOfTheReceiver() {
        assertThat(callees()).contains("fixture/Unknown#run()V");
        assertThat(unresolved.stream()
                        .filter(row -> row.split("\t", -1)[2].equals("varhandle"))
                        .map(row -> row.split("\t", -1)[0]))
                .as("only the handle read from an instance field and the two handles of reassigned parameters")
                .containsExactlyInAnyOrder(RUN, REASSIGNED, VIA_LOOKUP);
    }

    @Test
    void aHandleParameterReassignedOnOnePathStaysUnresolved() {
        assertThat(callees("fixture/Driver#readB(Lfixture/Pair;)V")).containsExactly("fixture/Reassigned#run()V");
    }

    @Test
    void aLookupParameterReassignedOnOnePathNamesNoClass() {
        assertThat(callees("fixture/Driver#readX(Lfixture/Other;)V")).containsExactly("fixture/Looked#run()V");
    }

    /**
     * {@code findStaticVarHandle(Derived.class, "X", Task.class)}: the JVM passes over Derived's own {@code X} of
     * another type and finds {@code Named.X} in Derived's superinterface before {@code Base.X} in its superclass.
     */
    @Test
    void aStaticHandleNamesTheFieldTheJvmResolvesByNameAndTypeThroughSuperinterfacesFirst() {
        assertThat(callees("fixture/Driver#readInherited()V")).containsExactly("fixture/FromInterface#run()V");
    }

    @Test
    void anUnresolvedStaticHandleThatMovesAnObjectRefusesTheRun(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        assertUnresolvedStaticRefused(refused, "refused", REFUSED);
    }

    @Test
    void aStaticHandleOfAFieldSeveralSuperinterfacesDeclareStaysUnresolved(
            // The aborted analysis leaves the jar open on Windows, so its directory is never deleted.
            @TempDir(cleanup = CleanupMode.NEVER) final Path refused) throws IOException {
        assertUnresolvedStaticRefused(refused, "ambiguous", AMBIGUOUS);
    }

    /** Asserts that the analysis of a fixture package refuses the run for an unresolved static handle. */
    private static void assertUnresolvedStaticRefused(final Path refused, final String name, final String source)
            throws IOException {
        final Path jar = compile(refused.resolve(name), name, source);
        assertThatThrownBy(() -> CallGraphRun.analyse(
                        refused.resolve(name + "-graph"),
                        refused.resolve(name + "-work"),
                        jar,
                        List.of(),
                        name + ".Driver",
                        List.of(),
                        List.of(),
                        List.of(),
                        "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;"
                                + ObjectMethodsGraphTest.modulePlugins(),
                        name + "/Driver#server()L" + name + "/Driver$Server;",
                        List.of("client " + name, "format 1")))
                .hasStackTraceContaining("unresolved static VarHandle");
        // The failed analysis leaves its log file appender attached; reset its logging so a later analysis in this
        // JVM closes its own log file when it finishes.
        LoggerConfigs.reconfigure();
    }

    private static Set<String> callees() {
        return callees(RUN);
    }

    /** The targets of every call site of a method. */
    private static Set<String> callees(final String method) {
        final Set<String> callees = new HashSet<>();
        graph.getOrDefault(method, Map.of()).values().forEach(callees::addAll);
        return callees;
    }

    /** Compiles one source file of a package into a jar of its own, with further compiler options. */
    static Path compile(final Path directory, final String packageName, final String source, final String... options)
            throws IOException {
        final Path sources = Files.createDirectories(directory.resolve("src").resolve(packageName));
        final Path file = Files.writeString(sources.resolve("Driver.java"), source, StandardCharsets.UTF_8);
        final Path classes = Files.createDirectories(directory.resolve("classes"));
        final List<String> arguments = new ArrayList<>(List.of(options));
        arguments.addAll(List.of("-g", "-d", classes.toString()));
        if (arguments.contains("-cp")) {
            try (StandardJavaFileManager files = COMPILER.getStandardFileManager(null, null, null)) {
                compile(files, arguments, file);
            }
        } else {
            compile(FILES, arguments, file);
        }
        return ObjectMethodsGraphTest.jar(classes, directory.resolve(packageName + ".jar"));
    }

    private static void compile(final StandardJavaFileManager files, final List<String> options, final Path source) {
        assertThat(COMPILER.getTask(null, files, null, options, null, files.getJavaFileObjects(source))
                        .call())
                .isTrue();
    }
}
