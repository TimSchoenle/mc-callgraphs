package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.ir.exp.InstanceFieldAccess;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Catch;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadArray;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.Type;

/**
 * What the virtual machine enters by itself and what natives return or store, with the JDK analysed under the module's own
 * options, against what a virtual machine runs on the same class: every call on what these give has a target.
 */
@SlowTest
class NativeObjectsGraphTest {

    private static final String SOURCE = """
            package fixture;
            import java.io.File;
            import java.lang.management.ManagementFactory;
            import java.lang.ref.ReferenceQueue;
            import java.lang.ref.SoftReference;
            import java.lang.ref.WeakReference;
            import java.net.InetAddress;
            import java.nio.file.DirectoryStream;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.time.ZoneId;
            import java.util.EnumMap;
            import java.util.EnumSet;
            import java.util.Set;
            import java.util.concurrent.ConcurrentSkipListSet;
            import java.util.stream.Stream;
            public final class Main {
                static final class Server { }
                Server server() { return null; }
                static final Set<String> RAN = new ConcurrentSkipListSet<>();
                static void text(String text, String name) { if (text.length() >= 0) { RAN.add(name); } }
                enum All { ONE; void used() { RAN.add("enumSet"); } }
                enum Key { ONE; void used() { RAN.add("enumMap"); } }
                enum None { ONE; void used() { RAN.add("enumComplement"); } }
                static class Held { void used() { RAN.add("held"); } }
                static final class Soft extends Held { @Override void used() { RAN.add("soft"); } }
                static final class Boom extends RuntimeException { void used() { RAN.add("uncaught"); } }
                static final class MainBoom extends RuntimeException { void used() { RAN.add("mainUncaught"); } }
                static final class Queued extends WeakReference<Object> {
                    Queued(Object referent, ReferenceQueue<Object> queue) { super(referent, queue); }
                    void used() { RAN.add("queued"); }
                }
                static final class Finalized {
                    @Override protected void finalize() { ended(); }
                    void ended() { RAN.add("finalized"); }
                }
                static final class Hook extends Thread {
                    @Override public void run() { hook(); }
                }
                static void hook() {
                    RAN.add("hook");
                    System.out.println(RAN);
                }
                static void enumSet() { for (All value : EnumSet.allOf(All.class)) { value.used(); } }
                static void enumMap(EnumMap<Key, String> map) { for (Key key : map.keySet()) { key.used(); } }
                static void enumComplement() {
                    for (None value : EnumSet.complementOf(EnumSet.noneOf(None.class))) { value.used(); }
                }
                static void property() { text(System.getProperty("java.version").concat("x"), "property"); }
                static void separator() { text(System.lineSeparator().concat("x"), "separator"); }
                static void out() { System.out.flush(); RAN.add("out"); }
                static void err() { System.err.flush(); RAN.add("err"); }
                static void in() throws Exception { System.in.available(); RAN.add("in"); }
                static void arguments() {
                    for (String argument : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
                        text(argument.concat("x"), "arguments");
                    }
                }
                static void listFiles(File directory) {
                    for (File file : directory.listFiles()) { text(file.getName().concat("x"), "listFiles"); }
                }
                static void canonical(File file) throws Exception { text(file.getCanonicalPath().concat("x"), "canonical"); }
                static void list(Path directory) throws Exception {
                    try (DirectoryStream<Path> paths = Files.newDirectoryStream(directory)) {
                        for (Path path : paths) { text(path.toString().concat("x"), "list"); }
                    }
                }
                static void walk(Path directory) throws Exception {
                    try (Stream<Path> paths = Files.walk(directory)) {
                        paths.forEach(Main::walked);
                    }
                }
                static void walked(Path path) { text(path.toString().concat("x"), "walk"); }
                static void real(Path path) throws Exception { text(path.toRealPath().toString().concat("x"), "real"); }
                static void store(Path path) throws Exception { text(Files.getFileStore(path).type().concat("x"), "store"); }
                static void address() throws Exception {
                    text(InetAddress.getByName("localhost").getHostName().concat("x"), "address");
                }
                static void addressName() throws Exception {
                    text(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}).getHostName().concat("x"), "addressName");
                }
                static void zone() { text(ZoneId.systemDefault().getId().concat("x"), "zone"); }
                static void name(Class<?> type) { text(type.getName().concat("x"), "name"); }
                static void simple(Class<?> type) { text(type.getSimpleName().concat("x"), "simple"); }
                static void interned(String text) { text(text.intern().concat("x"), "interned"); }
                static void mapped(String text) { text(System.mapLibraryName(text).concat("x"), "mapped"); }
                static void thrown(Throwable thrown) {
                    text(thrown.getStackTrace()[0].getMethodName().concat("x"), "thrown");
                }
                static void trace(Thread thread) {
                    text(thread.getStackTrace()[0].getMethodName().concat("x"), "trace");
                }
                static void traces() {
                    for (StackTraceElement[] trace : Thread.getAllStackTraces().values()) {
                        for (StackTraceElement element : trace) { text(element.getClassName().concat("x"), "traces"); }
                    }
                }
                static void message(Object nothing) {
                    NullPointerException thrown = new NullPointerException();
                    try {
                        nothing.hashCode();
                    } catch (NullPointerException e) {
                        thrown = e;
                    }
                    text(thrown.getMessage().concat("x"), "message");
                }
                static void environment() {
                    for (String value : System.getenv().values()) { text(value.concat("x"), "environment"); }
                }
                static void references() {
                    new WeakReference<>(KEPT).get().used();
                    new SoftReference<>(new Soft()).get().used();
                }
                static final Held KEPT = new Held();
                static void uncaught() throws Exception {
                    Thread thread = new Thread(Main::fail);
                    thread.setUncaughtExceptionHandler(Main::handle);
                    thread.start();
                    thread.join();
                }
                static void fail() { throw new Boom(); }
                static void handle(Thread thread, Throwable thrown) { if (thrown instanceof Boom boom) { boom.used(); } }
                static void handleMain(Thread thread, Throwable thrown) {
                    if (thrown instanceof MainBoom boom) { boom.used(); }
                }
                static void queue() throws Exception {
                    ReferenceQueue<Object> queue = new ReferenceQueue<>();
                    Queued kept = new Queued(new Object(), queue);
                    System.gc();
                    ((Queued) queue.remove(60_000)).used();
                    if (kept.get() != null) { RAN.add("never"); }
                }
                static void finalized() throws Exception {
                    new Finalized();
                    for (int i = 0; i < 600 && !RAN.contains("finalized"); i++) {
                        System.gc();
                        Thread.sleep(100);
                    }
                }
                public static void main(String[] args) throws Exception {
                    Runtime.getRuntime().addShutdownHook(new Hook());
                    Path directory = Files.createTempDirectory("fixture");
                    Path file = Files.createFile(directory.resolve("a.txt"));
                    enumSet();
                    EnumMap<Key, String> map = new EnumMap<>(Key.class);
                    map.put(Key.ONE, "");
                    enumMap(map);
                    enumComplement();
                    property();
                    separator();
                    out();
                    err();
                    in();
                    arguments();
                    listFiles(directory.toFile());
                    canonical(file.toFile());
                    list(directory);
                    walk(directory);
                    real(file);
                    store(file);
                    address();
                    addressName();
                    zone();
                    name(Main.class);
                    simple(Held.class);
                    interned(new String("a"));
                    mapped("a");
                    thrown(new Throwable());
                    trace(Thread.currentThread());
                    traces();
                    message(null);
                    environment();
                    references();
                    uncaught();
                    queue();
                    finalized();
                    Files.delete(file);
                    Files.delete(directory);
                    Thread.currentThread().setUncaughtExceptionHandler(Main::handleMain);
                    throw new MainBoom();
                }
            }
            """;

    /** The calls on the results of the entries and natives, by fixture method. */
    private static final Map<String, List<String>> CALLED = Map.ofEntries(
            Map.entry("enumSet()V", List.of("fixture/Main$All#used()V")),
            Map.entry("enumMap(Ljava/util/EnumMap;)V", List.of("fixture/Main$Key#used()V")),
            Map.entry("enumComplement()V", List.of("fixture/Main$None#used()V")),
            Map.entry("out()V", List.of("java/io/PrintStream#flush()V")),
            Map.entry("err()V", List.of("java/io/PrintStream#flush()V")),
            Map.entry("in()V", List.of("java/io/BufferedInputStream#available()I")),
            Map.entry("references()V", List.of("fixture/Main$Held#used()V", "fixture/Main$Soft#used()V")),
            Map.entry("queue()V", List.of("fixture/Main$Queued#used()V")),
            Map.entry("handle(Ljava/lang/Thread;Ljava/lang/Throwable;)V", List.of("fixture/Main$Boom#used()V")),
            Map.entry("handleMain(Ljava/lang/Thread;Ljava/lang/Throwable;)V", List.of("fixture/Main$MainBoom#used()V")),
            Map.entry("hook()V", List.of("java/io/PrintStream#println(Ljava/lang/Object;)V")));

    /** The fixture methods that call {@code concat} on a result. */
    private static final List<String> TEXTS = List.of(
            "property()V",
            "separator()V",
            "arguments()V",
            "listFiles(Ljava/io/File;)V",
            "canonical(Ljava/io/File;)V",
            "list(Ljava/nio/file/Path;)V",
            "walked(Ljava/nio/file/Path;)V",
            "real(Ljava/nio/file/Path;)V",
            "store(Ljava/nio/file/Path;)V",
            "address()V",
            "addressName()V",
            "zone()V",
            "name(Ljava/lang/Class;)V",
            "simple(Ljava/lang/Class;)V",
            "interned(Ljava/lang/String;)V",
            "mapped(Ljava/lang/String;)V",
            "thrown(Ljava/lang/Throwable;)V",
            "trace(Ljava/lang/Thread;)V",
            "traces()V",
            "message(Ljava/lang/Object;)V",
            "environment()V");

    /** What the model of each native makes, calls and stores. */
    private static final Map<String, List<String>> MODELS = Map.ofEntries(
            Map.entry("<java.lang.Class: java.lang.String initClassName()>", List.of("java.lang.String")),
            Map.entry("<java.lang.Class: java.lang.String getSimpleBinaryName0()>", List.of("java.lang.String")),
            Map.entry("<java.lang.Class: java.lang.String getGenericSignature0()>", List.of("java.lang.String")),
            Map.entry(
                    "<java.lang.NullPointerException: java.lang.String getExtendedNPEMessage()>",
                    List.of("java.lang.String")),
            Map.entry(
                    "<java.lang.System: java.lang.String mapLibraryName(java.lang.String)>",
                    List.of("java.lang.String")),
            Map.entry(
                    "<java.lang.ProcessEnvironment: java.lang.String environmentBlock()>", List.of("java.lang.String")),
            Map.entry(
                    "<java.io.WinNTFileSystem: java.lang.String canonicalize0(java.lang.String)>",
                    List.of("java.lang.String")),
            Map.entry(
                    "<java.io.WinNTFileSystem: java.lang.String getFinalPath0(java.lang.String)>",
                    List.of("java.lang.String")),
            Map.entry(
                    "<java.io.WinNTFileSystem: java.lang.String getDriveDirectory(int)>", List.of("java.lang.String")),
            Map.entry("<java.net.Inet4AddressImpl: java.lang.String getLocalHostName()>", List.of("java.lang.String")),
            Map.entry(
                    "<java.net.Inet4AddressImpl: java.lang.String getHostByAddr(byte[])>", List.of("java.lang.String")),
            Map.entry("<java.net.Inet6AddressImpl: java.lang.String getLocalHostName()>", List.of("java.lang.String")),
            Map.entry(
                    "<java.net.Inet6AddressImpl: java.lang.String getHostByAddr(byte[])>", List.of("java.lang.String")),
            Map.entry(
                    "<java.util.TimeZone: java.lang.String getSystemTimeZoneID(java.lang.String)>",
                    List.of("java.lang.String")),
            Map.entry("<java.util.TimeZone: java.lang.String getSystemGMTOffsetID()>", List.of("java.lang.String")),
            Map.entry(
                    "<jdk.internal.loader.NativeLibraries: java.lang.String findBuiltinLib(java.lang.String)>",
                    List.of("java.lang.String")),
            Map.entry(
                    "<sun.nio.fs.WindowsNativeDispatcher: java.lang.String FindNextFile0(long,long)>",
                    List.of("java.lang.String")),
            Map.entry(
                    "<sun.nio.fs.WindowsNativeDispatcher: java.lang.String FormatMessage(int)>",
                    List.of("java.lang.String")),
            Map.entry(
                    "<sun.nio.fs.WindowsNativeDispatcher: java.lang.String GetFinalPathNameByHandle(long)>",
                    List.of("java.lang.String")),
            Map.entry(
                    "<sun.nio.fs.WindowsNativeDispatcher: java.lang.String GetFullPathName0(long)>",
                    List.of("java.lang.String")),
            Map.entry(
                    "<sun.nio.fs.WindowsNativeDispatcher: java.lang.String GetVolumePathName0(long)>",
                    List.of("java.lang.String")),
            Map.entry(
                    "<java.io.WinNTFileSystem: java.lang.String[] list0(java.io.File)>",
                    List.of("java.lang.String[]", "java.lang.String")),
            Map.entry(
                    "<jdk.internal.util.SystemProps$Raw: java.lang.String[] vmProperties()>",
                    List.of("java.lang.String[]", "java.lang.String")),
            Map.entry(
                    "<jdk.internal.util.SystemProps$Raw: java.lang.String[] platformProperties()>",
                    List.of("java.lang.String[]", "java.lang.String")),
            Map.entry(
                    "<sun.management.VMManagementImpl: java.lang.String[] getVmArguments0()>",
                    List.of("java.lang.String[]", "java.lang.String")),
            Map.entry("<java.lang.String: java.lang.String intern()>", List.of()),
            Map.entry(
                    "<java.lang.Thread: java.lang.Thread currentCarrierThread()>",
                    List.of("<java.lang.Thread: java.lang.Thread currentThread()>")),
            Map.entry(
                    "<java.lang.Thread: java.lang.Thread[] getThreads()>",
                    List.of("java.lang.Thread[]", "<java.lang.Thread: java.lang.Thread currentThread()>")),
            Map.entry(
                    "<java.lang.Thread: java.lang.Object getStackTrace0()>",
                    List.of(
                            "java.lang.StackTraceElement",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "store classLoaderName",
                            "store moduleName",
                            "store moduleVersion",
                            "store declaringClass",
                            "store methodName",
                            "store fileName",
                            "java.lang.StackTraceElement[]")),
            Map.entry(
                    "<java.lang.Thread: java.lang.StackTraceElement[][] dumpThreads(java.lang.Thread[])>",
                    List.of(
                            "java.lang.StackTraceElement",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "store classLoaderName",
                            "store moduleName",
                            "store moduleVersion",
                            "store declaringClass",
                            "store methodName",
                            "store fileName",
                            "java.lang.StackTraceElement[]",
                            "java.lang.StackTraceElement[][]")),
            Map.entry(
                    "<java.lang.StackTraceElement: void initStackTraceElements(java.lang.StackTraceElement[],java.lang.Object,int)>",
                    List.of(
                            "load of java.lang.StackTraceElement[]",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "store classLoaderName",
                            "store moduleName",
                            "store moduleVersion",
                            "store declaringClass",
                            "store methodName",
                            "store fileName")),
            Map.entry(
                    "<java.lang.StackTraceElement: void initStackTraceElement(java.lang.StackTraceElement,java.lang.StackFrameInfo)>",
                    List.of(
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "java.lang.String",
                            "store classLoaderName",
                            "store moduleName",
                            "store moduleVersion",
                            "store declaringClass",
                            "store methodName",
                            "store fileName")),
            Map.entry(
                    "<sun.nio.fs.WindowsNativeDispatcher: void FindFirstFile0(long,sun.nio.fs.WindowsNativeDispatcher$FirstFile)>",
                    List.of("java.lang.String", "store name")),
            Map.entry(
                    "<sun.nio.fs.WindowsNativeDispatcher: void GetVolumeInformation0(long,sun.nio.fs.WindowsNativeDispatcher$VolumeInformation)>",
                    List.of("java.lang.String", "java.lang.String", "store fileSystemName", "store volumeName")),
            Map.entry(
                    "<java.net.Inet4AddressImpl: java.net.InetAddress[] lookupAllHostAddr(java.lang.String)>",
                    List.of(
                            "java.net.InetAddress[]",
                            "byte[]",
                            "java.net.Inet4Address",
                            "<java.net.Inet4Address: void <init>(java.lang.String,byte[])>")),
            Map.entry(
                    "<java.net.Inet6AddressImpl: java.net.InetAddress[] lookupAllHostAddr(java.lang.String,int)>",
                    List.of(
                            "java.net.InetAddress[]",
                            "byte[]",
                            "byte[]",
                            "java.net.Inet4Address",
                            "<java.net.Inet4Address: void <init>(java.lang.String,byte[])>",
                            "java.net.Inet6Address",
                            "<java.net.Inet6Address: void <init>(java.lang.String,byte[])>")),
            Map.entry(
                    "<java.lang.Thread: void start0()>",
                    List.of(
                            "<java.lang.Thread: void run()>",
                            "<java.lang.Thread: void dispatchUncaughtException(java.lang.Throwable)>",
                            "<java.lang.Thread: void exit()>")));

    private static final String CONCAT = "java/lang/String#concat(Ljava/lang/String;)Ljava/lang/String;";

    private static final List<String> KEY = List.of("client fixture", "format 1");

    @TempDir
    Path root;

    @Test
    void reachesWhatAVirtualMachineRuns() throws IOException, InterruptedException {
        final Path classes = Files.createDirectories(this.root.resolve("classes"));
        final Path source = Files.writeString(this.root.resolve("Main.java"), SOURCE, StandardCharsets.UTF_8);
        assertThat(Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler")
                        .run(null, null, null, "-g", "-d", classes.toString(), source.toString()))
                .isZero();
        assertThat(this.run(classes))
                .as("what the virtual machine ran")
                .isEqualTo(
                        "[address, addressName, arguments, canonical, enumComplement, enumMap, enumSet, environment, err,"
                                + " finalized, held, hook, in, interned, list, listFiles, mainUncaught, mapped, message, name, out,"
                                + " property, queued, real, separator, simple, soft, store, thrown, trace, traces, uncaught, walk,"
                                + " zone]");

        this.analyse(this.jar(classes), NativeObjectsGraphTest.options());
        final Map<String, Set<String>> missing = new TreeMap<>();
        TEXTS.forEach(method -> this.check(method, List.of(CONCAT), missing));
        CALLED.forEach((method, called) -> this.check(method, called, missing));
        assertThat(missing).as("calls without their target").isEmpty();
        assertThat(this.callees("fixture/Main$Finalized#finalize()V")).contains("fixture/Main$Finalized#ended()V");
        final PointerAnalysisResult entered = World.get().getResult(PointerAnalysis.ID);
        assertThat(entered.getCallGraph().reachableMethods().map(JMethod::getSignature))
                .as("what the virtual machine enters at its start and end")
                .contains(
                        "<java.lang.System: void initPhase1()>",
                        "<java.lang.System: int initPhase2(boolean,boolean)>",
                        "<java.lang.System: void initPhase3()>",
                        "<java.lang.Shutdown: void shutdown()>");
        assertThat(pointees(thisOf("<java.lang.Thread: void exit()>")))
                .as("the main thread ends")
                .anyMatch(object -> object.contains("<main-thread>"));
        assertThat(pointees(thisOf("<java.lang.Thread: void dispatchUncaughtException(java.lang.Throwable)>")))
                .as("the main thread ends by an exception")
                .anyMatch(object -> object.contains("<main-thread>"));
        assertThat(method("<java.lang.Thread: void start0()>").getIR().getStmts().stream()
                        .filter(Catch.class::isInstance)
                        .flatMap(stmt -> pointees(((Catch) stmt).getExceptionRef()).stream()))
                .as("what run throws is caught")
                .anyMatch(object -> object.contains("fixture.Main$Boom"));
        MODELS.forEach(
                (signature, made) -> assertThat(made(signature)).as(signature).isEqualTo(made));
    }

    private void check(final String method, final List<String> called, final Map<String, Set<String>> missing) {
        final Set<String> left = new TreeSet<>(called);
        left.removeAll(this.callees("fixture/Main#" + method));
        if (!left.isEmpty()) {
            missing.put(method, left);
        }
    }

    /** Runs the fixture in a virtual machine of its own, which its main method ends by an exception. */
    private String run(final Path classes) throws IOException, InterruptedException {
        final Path output = this.root.resolve("output.txt");
        final Process process = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        UtcZone.ARGUMENT,
                        "-Xmx64m",
                        "-cp",
                        classes.toString(),
                        "fixture.Main")
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start();
        process.getOutputStream().close();
        assertThat(process.waitFor(120, TimeUnit.SECONDS))
                .as("the fixture ended")
                .isTrue();
        return Files.readString(output, StandardCharsets.UTF_8).strip();
    }

    /** The types of the objects a native's model makes and the methods it calls, with repetition. */
    private static List<String> made(final String signature) {
        final List<String> listed = Objects.requireNonNull(MODELS.get(signature), signature);
        return method(signature)
                .getIR()
                .stmts()
                .filter(stmt -> stmt instanceof New
                        || stmt instanceof Invoke
                        || stmt instanceof LoadArray
                        || stmt instanceof StoreField)
                .map(NativeObjectsGraphTest::describe)
                .sorted(Comparator.comparingInt(listed::indexOf))
                .toList();
    }

    private static JMethod method(final String signature) {
        return Objects.requireNonNull(World.get().getClassHierarchy().getJREMethod(signature), signature);
    }

    private static Var thisOf(final String signature) {
        return Objects.requireNonNull(method(signature).getIR().getThis(), signature);
    }

    private static List<String> pointees(final Var pointer) {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        return result.getPointsToSet(pointer).stream().map(Obj::toString).toList();
    }

    private static String describe(final Stmt stmt) {
        return switch (stmt) {
            case New made -> made.getRValue().getType().getName();
            case Invoke invoke -> invoke.getMethodRef().resolve().getSignature();
            case LoadArray load -> "load of " + load.getArrayAccess().getBase().getType();
            case StoreField store -> {
                final Type base =
                        ((InstanceFieldAccess) store.getFieldAccess()).getBase().getType();
                assertThat(base)
                        .as("the object of %s", store)
                        .isEqualTo(store.getFieldRef().getDeclaringClass().getType());
                yield "store " + store.getFieldRef().getName();
            }
            default -> throw new IllegalArgumentException(stmt.toString());
        };
    }

    private Set<String> callees(final String method) {
        try {
            final Path out = this.root.resolve("graph");
            final SolvedCalls calls = SolvedCalls.read(out, KEY);
            return calls.reached().contains(method) ? calls.callees(method) : Set.of();
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The module's own options, with lazy members, as they are what the analysis of the client runs under. */
    private static String options() throws IOException {
        final Properties profile = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("profiles/client.properties"), StandardCharsets.UTF_8)) {
            profile.load(reader);
        }
        return profile.getProperty("options");
    }

    private Path jar(final Path classes) throws IOException {
        final Path jar = this.root.resolve("fixture.jar");
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream archive = new JarOutputStream(out);
                Stream<Path> files = Files.walk(classes)) {
            for (final Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                archive.putNextEntry(
                        new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                archive.write(Files.readAllBytes(file));
                archive.closeEntry();
            }
        }
        return jar;
    }

    private Set<String> analyse(final Path jar, final String options) throws IOException {
        final Path out = this.root.resolve("graph");
        FinalProfile.analyse(
                out,
                this.root.resolve("work"),
                jar,
                List.of(),
                "fixture.Main",
                List.of(),
                List.of(),
                List.of("fixture/"),
                options,
                "fixture/Main#server()Lfixture/Main$Server;",
                KEY);
        return SolvedCalls.read(out, KEY).reached();
    }
}
