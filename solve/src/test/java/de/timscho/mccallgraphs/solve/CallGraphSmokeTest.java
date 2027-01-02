package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.STRING;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.config.LoggerConfigs;

/** Tai-e on a fixture program compiled in the test, through the plugins and the writer, run twice. */
@SlowTest
class CallGraphSmokeTest {

    private static final String MAIN_SOURCE = """
            package fixture;

            import java.util.function.Function;
            import java.util.function.Supplier;

            public final class Main {
                interface Shape { int area(); }

                static final class Square implements Shape {
                    @Override public int area() { return 2; }
                }

                static final class Circle implements Shape {
                    @Override public int area() { return 3; }
                }

                public static void main(String[] args) {
                    Supplier<Shape> make = Square::new;
                    Shape shape = make.get();
                    int area = shape.area();
                    Function<String, Integer> size = Main::size;
                    int length = size.apply("text");
                    String joined = "n" + args.length + area + length;
                    keep(joined);
                    stamp();
                    magnitude(args.length);
                    Shape none = null;
                    if (args.length > 99) {
                        none.area();
                    }
                    new Server().tick();
                    Side.Leak held = Side.Leak.last;
                    if (held != null) {
                        held.onlyMock();
                        held.both();
                        Runnable bound = held::onlyBound;
                        bound.run();
                    }
                    Runnable task = args.length > 0 ? Side.Made.task : Main::own;
                    task.run();
                    new Side.Leak().both();
                    Side.Made made = Side.Made.kept;
                    if (made != null) {
                        made.onlyRoot();
                    }
                    Side.Made.create().viaFactory();
                    Side.Leak.keepParam(null, new Side.Leak());
                    Side.Leak given = Side.Leak.param;
                    if (given != null) {
                        given.onlyParam();
                    }
                    Object table = Side.Table.INSTANCE;
                    Side.Child.value = table == null ? 0 : 1;
                    Side.WithDefault.value = 1;
                    Side.WithoutDefault.value = 1;
                }

                static final class Server {
                    void tick() { serverTick(); }
                }

                static Server server() { return null; }

                static void serverTick() { }

                static void own() { }

                static Integer size(String text) { return text.length(); }

                static void keep(String text) { }

                static long stamp() { return System.nanoTime(); }

                static int magnitude(int count) { return Math.abs(count); }

                static Shape unused() { return new Circle(); }
            }
            """;

    private static final String SIDE_SOURCE = """
            package fixture;

            public final class Side {
                public static void run() { helper(); }

                static void helper() { }

                public static int leaf() { return 1; }

                abstract static class Base {
                    Base() { hook(); }

                    int value() { return hook(); }

                    abstract int hook();
                }

                static final class Kept extends Base {
                    @Override
                    int hook() { return 2; }
                }

                static final class Own extends Base {
                    @Override
                    int value() { return 3; }

                    @Override
                    int hook() { return 4; }
                }

                static final class Leak {
                    static Leak last;

                    static Leak param;

                    void store() { last = this; }

                    static void keepParam(Leak given, Leak other) { param = given; }

                    void onlyMock() { }

                    void onlyParam() { }

                    void onlyBound() { }

                    void both() { }
                }

                static final class Made {
                    static Made kept;

                    static Runnable task;

                    static void make() {
                        kept = new Made();
                        task = Made::rootStatic;
                        RootTable.count = 1;
                        Object mixin = Mixin.TAG;
                        Object plain = Plain.TAG;
                    }

                    static void rootStatic() { }

                    static Made create() { return new Made(); }

                    void onlyRoot() { }

                    void viaFactory() { }
                }

                static final class Table {
                    static final Table INSTANCE;

                    static {
                        Table table = new Table();
                        table.fill();
                        INSTANCE = table;
                    }

                    void fill() { }
                }

                static class Parent {
                    static {
                        new Parent().parentFill();
                    }

                    void parentFill() { }
                }

                static final class Child extends Parent {
                    static int value;
                }

                static final class RootTable {
                    static int count;

                    static {
                        new RootTable().rootFill();
                    }

                    void rootFill() { }
                }

                interface Mixin {
                    Object TAG = new Object();

                    default void mixed() { }
                }

                interface Plain {
                    Object TAG = new Object();
                }

                static final class WithDefault implements Mixin {
                    static int value;
                }

                static final class WithoutDefault implements Plain {
                    static int value;
                }
            }
            """;
    private static final String PASS_SOURCE = """
            package fixture;

            import java.util.ArrayList;
            import java.util.HashMap;
            import java.util.List;
            import java.util.Map;

            public final class Pass {
                public static void main(String[] args) {
                    Map<String, List<String>> groups = new HashMap<>();
                    groups.computeIfAbsent(args.length > 0 ? args[0] : "k", key -> fresh()).add("v");
                    List.of("a", "b").forEach(Pass::visit);
                    bound(args.length);
                    gone(args.length);
                }

                static int bound(int count) { return Integer.max(count, 1); }

                static int gone(int count) { return Gone.value(count); }

                /** Left out of the fixture jar: the analysis holds it as a phantom class. */
                static final class Gone {
                    static int value(int count) { return count; }
                }

                static List<String> fresh() { return new ArrayList<>(); }

                static void visit(String text) { keep(text); }

                static void keep(String text) { }
            }
            """;
    private static final String PASS_MAIN = "fixture/Pass#main([Ljava/lang/String;)V";
    private static final String PASS_LAMBDA = "fixture/Pass#lambda$main$0(Ljava/lang/String;)Ljava/util/List;";
    private static final String PASS_VISIT = "fixture/Pass#visit(Ljava/lang/String;)V";
    private static final String PASS_FRESH = "fixture/Pass#fresh()Ljava/util/List;";
    private static final String PASS_KEEP = "fixture/Pass#keep(Ljava/lang/String;)V";
    private static final String PASS_BOUND = "fixture/Pass#bound(I)I";
    /** A JDK method the full scope analyses, whose one call ({@code Math#max}) has its callee. */
    private static final String INTEGER_MAX = "java/lang/Integer#max(II)I";

    private static final String PASS_GONE = "fixture/Pass#gone(I)I";
    /** The class file left out of the fixture jar, so the analysis holds its class as a phantom class. */
    private static final String PASS_GONE_CLASS = "Pass$Gone.class";

    private static final String GONE_VALUE = "fixture/Pass$Gone#value(I)I";

    private static final String BASE_VALUE = "fixture/Side$Base#value()I";
    private static final String BASE_INIT = "fixture/Side$Base#<init>()V";
    /** A root that stores its receiver, an entry mock object, into a static field that main reads. */
    private static final String LEAK_STORE = "fixture/Side$Leak#store()V";

    /** Main calls it only on the object of that static field, so only on the mock. */
    private static final String LEAK_ONLY_MOCK = "fixture/Side$Leak#onlyMock()V";

    /** Main calls it on that mock and on an object it allocates. */
    private static final String LEAK_BOTH = "fixture/Side$Leak#both()V";

    /** A root that allocates an object and stores it into a static field that main reads. */
    private static final String MADE_MAKE = "fixture/Side$Made#make()V";

    /** Main calls it only on the object of that static field, so only on an object only the root allocates. */
    private static final String MADE_ONLY_ROOT = "fixture/Side$Made#onlyRoot()V";

    /** A static factory main calls: it allocates the object main calls {@link #MADE_VIA_FACTORY} on. */
    private static final String MADE_CREATE = "fixture/Side$Made#create()Lfixture/Side$Made;";

    /** Main calls it on an object a method main reaches allocates, which main expands after its own sites. */
    private static final String MADE_VIA_FACTORY = "fixture/Side$Made#viaFactory()V";

    /** The target of a lambda object only the root {@link #MADE_MAKE} makes, called at main's site. */
    private static final String ROOT_STATIC = "fixture/Side$Made#rootStatic()V";

    /** The target of main's own lambda object at that site. */
    private static final String OWN = "fixture/Main#own()V";

    /** The method main binds to the root's mock receiver by a method reference and calls through it. */
    private static final String LEAK_ONLY_BOUND = "fixture/Side$Leak#onlyBound()V";

    /**
     * A root that main also calls: it stores its first parameter, which main passes as null, into a static field that
     * main reads, so that field holds only the mock object of the root's declared parameter, allocated in a method in
     * the main reach.
     */
    private static final String LEAK_KEEP_PARAM =
            "fixture/Side$Leak#keepParam(Lfixture/Side$Leak;Lfixture/Side$Leak;)V";

    /** Main calls it only on the object of that static field, so only on the root's parameter mock. */
    private static final String LEAK_ONLY_PARAM = "fixture/Side$Leak#onlyParam()V";

    /** The class initializer of a class whose static field main reads: it calls a method on an object it allocates. */
    private static final String TABLE_INIT = "fixture/Side$Table#<clinit>()V";

    private static final String TABLE_FILL = "fixture/Side$Table#fill()V";

    /** The class initializer of the superclass of a class whose static field main writes. */
    private static final String PARENT_INIT = "fixture/Side$Parent#<clinit>()V";

    private static final String PARENT_FILL = "fixture/Side$Parent#parentFill()V";

    /** The class initializer of a class whose static field only the root {@link #MADE_MAKE} writes. */
    private static final String ROOT_TABLE_INIT = "fixture/Side$RootTable#<clinit>()V";

    private static final String ROOT_TABLE_FILL = "fixture/Side$RootTable#rootFill()V";

    /**
     * The class initializer of an interface with a default method, which the root {@link #MADE_MAKE} triggers and the
     * JVM runs before that of a class main touches that implements it.
     */
    private static final String MIXIN_INIT = "fixture/Side$Mixin#<clinit>()V";

    /** The same for an interface without a default method, which the JVM does not initialize with its class. */
    private static final String PLAIN_INIT = "fixture/Side$Plain#<clinit>()V";

    /** An abstract method of the fixture: no concrete method, so neither an entry nor a root. */
    private static final String ABSTRACT_HOOK = "fixture/Side$Base#hook()I";

    /** A method the fixture does not declare, as a root of another release's manifest. */
    private static final String ABSENT = "fixture/Side#absent()V";

    private static final List<String> ROOTS = List.of(BASE_VALUE, BASE_INIT, LEAK_STORE, MADE_MAKE, LEAK_KEEP_PARAM);

    private static final String MAIN = "fixture/Main#main([Ljava/lang/String;)V";
    /** The fixture's server getter: main allocates its return type, which the no-server premise removes. */
    private static final String SERVER_GETTER = "fixture/Main#server()Lfixture/Main$Server;";

    private static final String SERVER_TICK = "fixture/Main$Server#tick()V";

    private static final String SIZE = "fixture/Main#size(Ljava/lang/String;)Ljava/lang/Integer;";

    /** A JDK method whose body the fixture's app-only analysis leaves unanalysed, so its calls have no targets. */
    private static final String LENGTH = "java/lang/String#length()I";

    private static final String STAMP = "fixture/Main#stamp()J";

    /** A native JDK method: native code may call client code, so its passages are never complete. */
    private static final String NANO_TIME = "java/lang/System#nanoTime()J";

    private static final String MAGNITUDE = "fixture/Main#magnitude(I)I";

    /** A JDK method without calls, whose body the fixture's app-only analysis leaves unanalysed. */
    private static final String ABS = "java/lang/Math#abs(I)I";

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;"
            + "plugins:[" + CallGraphEntries.class.getName()
            + ",pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis," + CallGraphDump.class.getName() + "]";
    private static final List<String> KEY = List.of("client fixture", "format x");

    @TempDir
    Path root;

    @Test
    void writesTheCallGraphOfAFixtureTwiceAlike() throws IOException {
        final Path jar = this.fixtureJar();

        final long start = System.nanoTime();
        final Path first = this.analyse(jar, "first");
        System.out.println("fixture analysis: " + (System.nanoTime() - start) / 1_000_000 + " ms");
        final Path second = this.analyse(jar, "second");

        final SolvedCalls graph = SolvedCalls.read(first, KEY);
        final Map<String, Set<String>> callees = new HashMap<>();
        for (final String caller : graph.reachedClient()) {
            if (!graph.callees(caller).isEmpty()) {
                callees.put(caller, graph.callees(caller));
            }
        }
        assertThat(callees.get(MAIN))
                .as("virtual call on the factory's object, the factory constructor, the JDK Function lambda")
                .contains(
                        "fixture/Main$Square#area()I",
                        "fixture/Main$Square#<init>()V",
                        "fixture/Main#size(Ljava/lang/String;)Ljava/lang/Integer;",
                        "fixture/Main#keep(Ljava/lang/String;)V")
                .doesNotContain("fixture/Main$Circle#area()I");
        assertThat(callees.get(MAIN))
                .as("without the no-server premise the server object main allocates is a receiver")
                .contains(SERVER_TICK);
        assertThat(callees.get("fixture/Side#run()V"))
                .as("the further entry")
                .containsExactly("fixture/Side#helper()V");
        assertThat(callees.get(BASE_VALUE))
                .as("a root of an abstract class receives an object of each concrete client subclass that inherits it:"
                        + " its call on this reaches that subclass's override, not the one of a subclass that"
                        + " overrides the root itself")
                .containsExactly("fixture/Side$Kept#hook()I");
        assertThat(callees.get(BASE_INIT))
                .as("a constructor root receives an object of every concrete client subclass, which all run it")
                .contains("fixture/Side$Kept#hook()I", "fixture/Side$Own#hook()I");
        assertThat(callees).doesNotContainKey("fixture/Side$Own#value()I");
        assertThat(callees).doesNotContainKey("fixture/Main#unused()Lfixture/Main$Shape;");
        assertThat(SolvedCalls.read(first, KEY).reached())
                .as("a reached method without call sites and callers is named, an unreached one is not")
                .contains("fixture/Side#leaf()I")
                .doesNotContain("fixture/Main#unused()Lfixture/Main$Shape;");
        assertThat(Files.readString(first.resolve("unresolved.txt"), StandardCharsets.UTF_8))
                .contains(MAIN + "\t")
                .as("a client site whose library callee's library closure holds a call left without targets is marked")
                .containsPattern("(?m)^" + Pattern.quote(SIZE) + "\t\\d+\tpassage\t" + Pattern.quote(LENGTH) + "$")
                .as("a client site calling a native library method is marked: native code may call client code")
                .containsPattern("(?m)^" + Pattern.quote(STAMP) + "\t\\d+\tpassage\t" + Pattern.quote(NANO_TIME) + "$")
                .as("a client site calling a library method the app-only analysis did not process is marked, even when"
                        + " that body holds no call: the analysis never saw what it runs")
                .containsPattern("(?m)^" + Pattern.quote(MAGNITUDE) + "\t\\d+\tpassage\t" + Pattern.quote(ABS) + "$")
                .as("the concatenation's model is placed at its site, so the site is not listed")
                .doesNotContain("StringConcatFactory")
                .as("the lambda calls have edges, so no failed dispatch is listed for them")
                .doesNotContain("\tdispatch\t")
                .as("the call on a receiver that is null in its own body is listed, not dropped")
                .containsPattern("(?m)^" + Pattern.quote(MAIN) + "\t\\d+\tdead\tfixture/Main\\$Shape#area$");
        assertThat(Files.readString(first.resolve("key.txt"), StandardCharsets.UTF_8))
                .isEqualTo("client fixture\nformat x\n");
        assertThat(mainReached(first))
                .as("main and the profile's entries reach these; what only the fingerprint roots reach is left out")
                .contains(MAIN, SIZE, "fixture/Side#run()V", "fixture/Side#helper()V", "fixture/Side#leaf()I")
                .doesNotContain(BASE_VALUE, BASE_INIT, "fixture/Side$Kept#hook()I", "fixture/Side$Own#hook()I");
        assertThat(callees.get(MAIN))
                .as("the graph keeps main's calls on the mock receiver the root stored into the static field")
                .contains(LEAK_ONLY_MOCK, LEAK_BOTH);
        assertThat(mainReached(first))
                .as("a method main calls only on a root's mock receiver is not reached on real objects")
                .doesNotContain(LEAK_ONLY_MOCK, LEAK_STORE)
                .as("one main also calls on an object it allocates is, as is a call on main's own server object")
                .contains(LEAK_BOTH, SERVER_TICK);
        assertThat(callees.get(MAIN))
                .as("the graph keeps main's call on the object the root allocated into the static field")
                .contains(MADE_ONLY_ROOT, MADE_CREATE, MADE_VIA_FACTORY);
        assertThat(mainReached(first))
                .as("a method main calls only on an object that only a root allocates is not reached on real objects")
                .doesNotContain(MADE_ONLY_ROOT, MADE_MAKE)
                .as("one main calls on an object its static factory allocates is, once the factory is reached")
                .contains(MADE_CREATE, MADE_VIA_FACTORY);
        assertThat(callees.get(MAIN))
                .as("the lambda model's edges: main's own lambda, the root's lambda, the method bound to the mock")
                .contains(OWN, ROOT_STATIC, LEAK_ONLY_BOUND);
        assertThat(mainReached(first))
                .as("a lambda target is reached on a lambda object main makes, not on one only a root makes, and"
                        + " never through a handle bound to a root's mock")
                .contains(OWN)
                .doesNotContain(ROOT_STATIC, LEAK_ONLY_BOUND);
        assertThat(callees.get(MAIN))
                .as("the graph keeps main's call on the root's parameter mock the root stored into the static field")
                .contains(LEAK_KEEP_PARAM, LEAK_ONLY_PARAM);
        assertThat(mainReached(first))
                .as("a root main calls is reached, but a method main calls only on that root's parameter mock is not,"
                        + " although the root allocates the mock")
                .contains(LEAK_KEEP_PARAM)
                .doesNotContain(LEAK_ONLY_PARAM);
        assertThat(callees)
                .as("the analysis reaches every fixture class initializer and the calls they make on their objects")
                .containsKeys(TABLE_INIT, PARENT_INIT, ROOT_TABLE_INIT, MIXIN_INIT, PLAIN_INIT);
        assertThat(callees.get(TABLE_INIT)).contains(TABLE_FILL);
        assertThat(callees.get(PARENT_INIT)).contains(PARENT_FILL);
        assertThat(callees.get(ROOT_TABLE_INIT)).contains(ROOT_TABLE_FILL);
        assertThat(mainReached(first))
                .as("the class initializer main's static field read triggers, and the call it makes on an object it"
                        + " allocates, are reached on real objects")
                .contains(TABLE_INIT, TABLE_FILL)
                .as("so is the initializer of the superclass the JVM initializes before the class main writes to")
                .contains(PARENT_INIT, PARENT_FILL)
                .as("and of a superinterface with a default method, but not of one without")
                .contains(MIXIN_INIT)
                .doesNotContain(PLAIN_INIT)
                .as("a class initializer only a root triggers is not, nor the call it makes")
                .doesNotContain(ROOT_TABLE_INIT, ROOT_TABLE_FILL);
        try (Stream<Path> files = Files.list(first)) {
            for (final Path file : (Iterable<Path>) files::iterator) {
                assertThat(Files.readAllBytes(second.resolve(file.getFileName())))
                        .as(file.getFileName().toString())
                        .isEqualTo(Files.readAllBytes(file));
            }
        }

        final SolvedGraph solved = SolvedExports.assertAlike(first, second, KEY);
        assertThat(solved.header().contextSensitive()).isFalse();
        assertThat(solved.graph().contexts()).hasSize(1);
        assertThat(solved.program().methodFlags()[SolvedExports.method(solved, MAIN)])
                .as("main is a reached client entry whose body the analysis processed")
                .isEqualTo(SolvedGraph.CLIENT | SolvedGraph.ENTRY | SolvedGraph.REACHED | SolvedGraph.PROCESSED);
        assertProcessed(solved);
        assertThat(SolvedExports.callees(solved, MAIN))
                .as("the export holds the solve's edges, before any rule of the graph")
                .contains("fixture/Main$Square#area()I", "fixture/Main#keep(Ljava/lang/String;)V", SERVER_TICK)
                .doesNotContain("fixture/Main$Circle#area()I");
        assertThat(solved.graph().receivers().sets().size())
                .as("the instance sites' receiver sets")
                .isPositive();
    }

    /**
     * Checks the processed flags of the fixture's export: a library method only-app left unprocessed has none, and the
     * dump's check refuses an export whose flags miss or add a processed method.
     */
    private static void assertProcessed(final SolvedGraph solved) {
        assertThat(solved.program().methodFlags()[SolvedExports.method(solved, LENGTH)])
                .as("a library method the solve reached, whose body only-app left unprocessed")
                .isEqualTo(SolvedGraph.REACHED);
        final Set<String> processed = new HashSet<>();
        for (int method = 0; method < solved.program().methodKeys().length; method++) {
            if ((solved.program().methodFlags()[method] & SolvedGraph.PROCESSED) != 0) {
                processed.add(solved.program().methodKeys()[method]);
            }
        }
        SolvedExport.requireProcessed(solved, processed);
        final Set<String> withLength = new HashSet<>(processed);
        withLength.add(LENGTH);
        assertThatThrownBy(() -> SolvedExport.requireProcessed(solved, withLength))
                .as("the dump refuses an export that misses a method whose body the analysis processed")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(LENGTH);
        final Set<String> withoutMain = new HashSet<>(processed);
        withoutMain.remove(MAIN);
        assertThatThrownBy(() -> SolvedExport.requireProcessed(solved, withoutMain))
                .as("and one that flags a method whose body the analysis did not process")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MAIN);
    }

    @Test
    void theCheckedInProfilesOptionsReachMainAndEveryRootOfTheFullScope() throws IOException {
        final Path jar = this.fixtureJar();
        final Properties profile = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("profiles/client.properties"), StandardCharsets.UTF_8)) {
            profile.load(reader);
        }
        final String options = profile.getProperty("options");
        assertThat(CallGraphKey.canonicalOptions(options))
                .as("the full scope: contexts in the fingerprint scopes, implicit entries, the JDK and the libraries "
                        + "analysed")
                .contains("cs:1-scopeHybrid", "implicit-entries:true", "only-app:false");
        assertThat(CallGraphKey.canonicalOptions(options))
                .as("after the fixed point: no statistics pass, the solve-only solver state released before the dump")
                .contains("log-statistics:false", "release-solver-state:true", "share-points-to-sets:true");
        assertThat(CallGraphKey.canonicalOptions(options))
                .as("the premise that no server object exists in the session")
                .contains(NoServerPlugin.class.getName());
        assertThat(CallGraphKey.canonicalOptions(options))
                .as("native code and the virtual machine call registered objects back")
                .contains(UpcallPlugin.class.getName());
        final Path out = this.root.resolve("profile");

        FinalProfile.analyse(
                out,
                this.root.resolve("profile-work"),
                jar,
                List.of(),
                "fixture.Main",
                List.of(),
                ROOTS,
                List.of("fixture/Side"),
                options,
                SERVER_GETTER,
                KEY);

        final SolvedCalls graph = SolvedCalls.read(out, KEY);
        assertThat(graph.callees(MAIN))
                .as("the main class is an entry")
                .contains("fixture/Main$Square#area()I", "fixture/Main#keep(Ljava/lang/String;)V");
        assertThat(Files.exists(out.resolve(CallGraphWriter.NO_SERVER)))
                .as("the profile runs the no-server plugin, which lists the allocations it dropped")
                .isTrue();
        assertThat(Files.readAllLines(out.resolve(CallGraphWriter.NO_SERVER), StandardCharsets.UTF_8))
                .as("main's allocation of the server is dropped")
                .singleElement(STRING)
                .matches(Pattern.quote(MAIN) + "\t\\d+\tfixture/Main\\$Server");
        assertThat(graph.callees(MAIN))
                .as("so the server's method is no target of main")
                .doesNotContain(SERVER_TICK);
        assertThat(SolvedCalls.read(out, KEY).reached())
                .as("nor reached at all")
                .doesNotContain(SERVER_TICK);
        assertThat(graph.callees(BASE_VALUE))
                .as("a root of an abstract class is an entry with the receivers of its concrete subclasses")
                .containsExactly("fixture/Side$Kept#hook()I");
        assertThat(graph.callees(BASE_INIT))
                .as("a constructor root is an entry")
                .contains("fixture/Side$Kept#hook()I", "fixture/Side$Own#hook()I");
    }

    @Test
    void aClientMethodLibraryCodeRunsIsAPassageOfTheClientSiteThatCallsTheLibrary() throws IOException {
        final Path jar = this.fixtureJar();
        final Properties profile = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("profiles/client.properties"), StandardCharsets.UTF_8)) {
            profile.load(reader);
        }
        final Path out = this.root.resolve("passage");

        FinalProfile.analyse(
                out,
                this.root.resolve("passage-work"),
                jar,
                List.of(),
                "fixture.Pass",
                List.of(),
                List.of(),
                List.of("fixture/Pass"),
                profile.getProperty("options"),
                SERVER_GETTER,
                KEY);

        final SolvedCalls graph = SolvedCalls.read(out, KEY);
        assertThat(graph.passages(PASS_MAIN))
                .as("the lambda HashMap#computeIfAbsent runs and the method List#forEach runs, each path stopping at"
                        + " its first client method")
                .contains(PASS_LAMBDA, PASS_VISIT)
                .doesNotContain(PASS_FRESH, PASS_KEEP);
        assertThat(graph.callees(PASS_MAIN))
                .as("they are callees of their calls")
                .contains(PASS_LAMBDA, PASS_VISIT)
                .doesNotContain(PASS_FRESH, PASS_KEEP);
        assertThat(Files.readString(out.resolve("summary.txt"), StandardCharsets.UTF_8))
                .containsPattern("(?m)^passage-edges [1-9]\\d*$");
        assertThat(graph.callees(PASS_BOUND))
                .as("the site calls the JDK method")
                .contains(INTEGER_MAX);
        assertThat(graph.callees(PASS_GONE))
                .as("the site calls the method of the phantom class")
                .contains(GONE_VALUE);
        assertThat(Files.readString(out.resolve(CallGraphWriter.UNRESOLVED), StandardCharsets.UTF_8))
                .as("a library callee the analysis processed, all of whose calls have callees, marks no site")
                .doesNotContain(PASS_BOUND + "\t")
                .as("a method of a phantom class has no body the analysis saw, so its site is marked")
                .containsPattern(
                        "(?m)^" + Pattern.quote(PASS_GONE) + "\t\\d+\tpassage\t" + Pattern.quote(GONE_VALUE) + "$");
    }

    @Test
    void aProfileEntryTheProgramDoesNotDeclareFailsTheRun() throws IOException {
        final Path jar = this.fixtureJar();

        assertThatThrownBy(() -> CallGraphRun.analyse(
                        this.root.resolve("strict"),
                        this.root.resolve("strict-work"),
                        jar,
                        List.of(),
                        "fixture.Main",
                        List.of(ABSENT),
                        List.of(),
                        List.of(),
                        OPTIONS,
                        KEY))
                .hasStackTraceContaining("declares no concrete entry " + ABSENT);
        // The failed analysis leaves its log file in the work directory open; reset its logging so the file closes.
        LoggerConfigs.reconfigure();
    }

    @Test
    void anUndeclaredOrAbstractRootFailsTheRunNamingEachSuchRoot() throws IOException {
        final Path jar = this.fixtureJar();
        final List<String> roots = new ArrayList<>(ROOTS);
        roots.add(ABSENT);
        roots.add(ABSTRACT_HOOK);

        assertThatThrownBy(() -> CallGraphRun.analyse(
                        this.root.resolve("strict-roots"),
                        this.root.resolve("strict-roots-work"),
                        jar,
                        List.of(),
                        "fixture.Main",
                        List.of(),
                        roots,
                        List.of(),
                        OPTIONS,
                        KEY))
                .as("a root of another release's manifest, or an abstract one, is a defect of the roots: never left"
                        + " out silently")
                .hasStackTraceContaining("declares no concrete method for 2 fingerprint roots")
                .hasStackTraceContaining(ABSENT)
                .hasStackTraceContaining(ABSTRACT_HOOK);
        LoggerConfigs.reconfigure();
    }

    @Test
    void aSolveStoppedBeforeTheVerifyLeavesNoCurrentGraph() throws IOException {
        final Path jar = this.fixtureJar();
        final Path out = this.root.resolve("solved");
        final Path export = out.resolveSibling(out.getFileName() + SolvedFormat.DIRECTORY_SUFFIX);

        CallGraphRun.solve(
                out,
                this.root.resolve("solved-work"),
                jar,
                List.of(),
                "fixture.Main",
                List.of("fixture/Side#run()V", "fixture/Side#leaf()I"),
                ROOTS,
                List.of(),
                OPTIONS,
                "",
                "",
                KEY);

        assertThat(out.resolve(CallGraphWriter.KEY))
                .as("no key before the verify")
                .doesNotExist();
        assertThat(CallGraphKey.isCurrent(out, KEY)).isFalse();
        assertThat(Files.readAllLines(out.resolve(CallGraphWriter.PENDING_KEY), StandardCharsets.UTF_8))
                .isEqualTo(KEY);
        assertThat(export).as("the export, not verified and not refused").isDirectory();

        CallGraphRun.main(new String[] {"verify", out.toString()});

        assertThat(CallGraphKey.isCurrent(out, KEY))
                .as("current after the verify step")
                .isTrue();
        assertThat(out.resolve(CallGraphWriter.PENDING_KEY)).doesNotExist();
    }

    @Test
    void aProbeWritesNoCallGraphAndNoSolvedExport() throws IOException {
        final Path jar = this.fixtureJar();
        final Path out = this.root.resolve("probed");
        final Path work = this.root.resolve("probed-work");

        CallGraphRun.probe(
                out,
                work,
                jar,
                List.of(),
                "fixture.Main",
                List.of("fixture/Side#run()V", "fixture/Side#leaf()I"),
                ROOTS,
                List.of(),
                OPTIONS,
                "",
                "",
                KEY,
                600);

        final Path probe = work.resolve(CallGraphRun.PROBE_DIRECTORY);
        assertThat(CallGraphKey.isCurrent(out, KEY)).as("no current graph").isFalse();
        assertThat(out).as("the graph's directory untouched").doesNotExist();
        assertThat(out.resolveSibling(out.getFileName() + SolvedFormat.DIRECTORY_SUFFIX))
                .doesNotExist();
        assertThat(probe.resolve(CallGraphWriter.KEY))
                .as("no key in the probe's output")
                .doesNotExist();
        assertThat(probe.resolveSibling(probe.getFileName() + SolvedFormat.DIRECTORY_SUFFIX))
                .as("no solved export of the probe")
                .doesNotExist();
    }

    private Path analyse(final Path jar, final String name) throws IOException {
        final Path out = this.root.resolve(name);
        CallGraphRun.analyse(
                out,
                this.root.resolve(name + "-work"),
                jar,
                List.of(),
                "fixture.Main",
                List.of("fixture/Side#run()V", "fixture/Side#leaf()I"),
                ROOTS,
                List.of(),
                OPTIONS,
                KEY);
        return out;
    }

    /**
     * The methods {@code mainreach.txt} names, checking its form: one range of method ids {@code first-last} per line,
     * the ranges ascending, disjoint and not adjacent.
     */
    private static Set<String> mainReached(final Path directory) throws IOException {
        final List<String> names = Files.readAllLines(directory.resolve("names.txt"), StandardCharsets.UTF_8);
        final Set<String> reached = new HashSet<>();
        int previous = -2;
        for (final String range : Files.readAllLines(directory.resolve("mainreach.txt"), StandardCharsets.UTF_8)) {
            final int dash = range.indexOf('-');
            final int first = Integer.parseInt(range.substring(0, dash));
            final int last = Integer.parseInt(range.substring(dash + 1));
            assertThat(first).as(range).isGreaterThan(previous + 1);
            assertThat(last).as(range).isGreaterThanOrEqualTo(first);
            for (int id = first; id <= last; id++) {
                reached.add(names.get(id));
            }
            previous = last;
        }
        return reached;
    }

    private Path fixtureJar() throws IOException {
        final Path sources = this.root.resolve("src/fixture");
        Files.createDirectories(sources);
        final Path main = Files.writeString(sources.resolve("Main.java"), MAIN_SOURCE, StandardCharsets.UTF_8);
        final Path side = Files.writeString(sources.resolve("Side.java"), SIDE_SOURCE, StandardCharsets.UTF_8);
        final Path pass = Files.writeString(sources.resolve("Pass.java"), PASS_SOURCE, StandardCharsets.UTF_8);
        final Path classes = this.root.resolve("classes");
        Files.createDirectories(classes);
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(
                        null,
                        null,
                        null,
                        "-g",
                        "-d",
                        classes.toString(),
                        main.toString(),
                        side.toString(),
                        pass.toString()))
                .isZero();
        final Path jar = this.root.resolve("fixture.jar");
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classes)) {
            walk.filter(Files::isRegularFile)
                    .filter(file -> !file.getFileName().toString().equals(PASS_GONE_CLASS))
                    .sorted()
                    .forEach(files::add);
        }
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream archive = new JarOutputStream(out)) {
            for (final Path file : files) {
                archive.putNextEntry(
                        new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                archive.write(Files.readAllBytes(file));
                archive.closeEntry();
            }
        }
        return jar;
    }
}
