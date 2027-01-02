package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.ir.stmt.StoreField;

/**
 * What natives give whose results code of the libraries uses, with the JDK analysed under the module's own options, against
 * what a virtual machine runs on the same class.
 */
@SlowTest
class LibraryNativesGraphTest {

    private static final String SOURCE = """
            package fixture;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            import java.lang.management.GarbageCollectorMXBean;
            import java.lang.management.ManagementFactory;
            import java.lang.management.ThreadInfo;
            import java.net.Inet4Address;
            import java.net.InetAddress;
            import java.net.InetSocketAddress;
            import java.net.InterfaceAddress;
            import java.net.NetworkInterface;
            import java.net.Proxy;
            import java.net.ProxySelector;
            import java.net.URI;
            import java.nio.ByteBuffer;
            import java.nio.channels.ServerSocketChannel;
            import java.nio.channels.SocketChannel;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.nio.file.attribute.UserDefinedFileAttributeView;
            import java.util.Collections;
            import java.util.Set;
            import java.util.TreeSet;
            public final class Main {
                static final class Server { }
                Server server() { return null; }
                static final Set<String> RAN = new TreeSet<>();
                static final ScopedValue<Held> SCOPED = ScopedValue.newInstance();
                static class Held { void used() { RAN.add("scoped"); } }
                @Retention(RetentionPolicy.RUNTIME) @interface Marked { String value(); }
                @Marked("a") static final class Annotated { }
                static void text(String text, String name) { if (text.length() >= 0) { RAN.add(name); } }
                /** Not noted: the machine may have none. */
                static void perhaps(String text) { if (text.length() < 0) { throw new AssertionError(); } }
                static void interfaces() throws Exception {
                    for (NetworkInterface next : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                        perhaps(next.getName().concat("x"));
                        addresses(next);
                        bindings(next);
                    }
                }
                static void addresses(NetworkInterface next) {
                    for (InetAddress address : Collections.list(next.getInetAddresses())) {
                        perhaps(address.getHostAddress().concat("x"));
                    }
                }
                static void bindings(NetworkInterface next) {
                    for (InterfaceAddress binding : next.getInterfaceAddresses()) {
                        if (binding != null) { perhaps(binding.getAddress().getHostAddress().concat("x")); }
                    }
                }
                static void byAddress() throws Exception {
                    NetworkInterface found = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress());
                    if (found != null) { perhaps(found.getDisplayName().concat("x")); }
                }
                static void accepted(ServerSocketChannel server) throws Exception {
                    try (SocketChannel client = SocketChannel.open(server.getLocalAddress());
                            SocketChannel accepted = server.accept()) {
                        local((InetSocketAddress) client.getLocalAddress());
                        remote((InetSocketAddress) accepted.getRemoteAddress());
                    }
                }
                static void local(InetSocketAddress address) { text(address.getHostString().concat("x"), "local"); }
                static void remote(InetSocketAddress address) { text(address.getHostString().concat("x"), "remote"); }
                static void proxies() throws Exception {
                    for (Proxy proxy : ProxySelector.getDefault().select(new URI("http://localhost/"))) {
                        if (proxy.type() != null) { RAN.add("proxies"); }
                    }
                }
                static void owner(Path file) throws Exception { text(Files.getOwner(file).getName().concat("x"), "owner"); }
                static void streams(Path file) throws Exception {
                    UserDefinedFileAttributeView view = Files.getFileAttributeView(file, UserDefinedFileAttributeView.class);
                    view.write("a", ByteBuffer.wrap(new byte[1]));
                    for (String name : view.list()) { text(name.concat("x"), "streams"); }
                }
                static void content(Path file) throws Exception {
                    String type = Files.probeContentType(file);
                    if (type != null) { perhaps(type.concat("x")); }
                }
                static void annotation() { text(Annotated.class.getAnnotation(Marked.class).value().concat("x"), "annotation"); }
                static void packages() {
                    for (Package next : Package.getPackages()) { text(next.getName().concat("x"), "packages"); }
                }
                static void memory() {
                    if (ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() >= 0) { RAN.add("memory"); }
                }
                static void collectors() {
                    for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
                        if (bean.getCollectionCount() >= 0) { RAN.add("collectors"); }
                    }
                }
                static void dump() {
                    for (ThreadInfo info : ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)) {
                        text(info.getThreadName().concat("x"), "dump");
                        frames(info);
                    }
                }
                static void frames(ThreadInfo info) {
                    for (StackTraceElement frame : info.getStackTrace()) {
                        text(frame.getMethodName().concat("x"), "frames");
                    }
                }
                static void recorder() { if (jdk.jfr.FlightRecorder.isAvailable()) { RAN.add("recorder"); } }
                static void scoped() { ScopedValue.where(SCOPED, new Held()).run(Main::scopedGet); }
                static void scopedGet() { SCOPED.get().used(); }
                public static void main(String[] args) throws Exception {
                    Path file = Files.createTempFile("fixture", ".txt");
                    interfaces();
                    byAddress();
                    try (ServerSocketChannel server = ServerSocketChannel.open()) {
                        server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                        accepted(server);
                    }
                    proxies();
                    owner(file);
                    streams(file);
                    content(file);
                    annotation();
                    packages();
                    memory();
                    collectors();
                    dump();
                    scoped();
                    recorder();
                    Files.delete(file);
                    System.out.println(RAN);
                }
            }
            """;

    private static final String CONCAT = "java/lang/String#concat(Ljava/lang/String;)Ljava/lang/String;";

    /** The calls on the natives' results, by fixture method. */
    private static final Map<String, String> CALLED = Map.ofEntries(
            Map.entry("interfaces()V", CONCAT),
            Map.entry(
                    "addresses(Ljava/net/NetworkInterface;)V",
                    "java/net/Inet4Address#getHostAddress()Ljava/lang/String;"),
            Map.entry(
                    "bindings(Ljava/net/NetworkInterface;)V",
                    "java/net/Inet6Address#getHostAddress()Ljava/lang/String;"),
            Map.entry("byAddress()V", CONCAT),
            Map.entry("local(Ljava/net/InetSocketAddress;)V", CONCAT),
            Map.entry("remote(Ljava/net/InetSocketAddress;)V", CONCAT),
            Map.entry("proxies()V", "java/net/Proxy#type()Ljava/net/Proxy$Type;"),
            Map.entry("owner(Ljava/nio/file/Path;)V", CONCAT),
            Map.entry("streams(Ljava/nio/file/Path;)V", CONCAT),
            Map.entry("content(Ljava/nio/file/Path;)V", CONCAT),
            Map.entry("packages()V", CONCAT),
            Map.entry("memory()V", "java/lang/management/MemoryUsage#getUsed()J"),
            Map.entry("collectors()V", "sun/management/GarbageCollectorImpl#getCollectionCount()J"),
            Map.entry("dump()V", CONCAT),
            Map.entry("frames(Ljava/lang/management/ThreadInfo;)V", CONCAT),
            Map.entry("scopedGet()V", "fixture/Main$Held#used()V"));

    private static final String STRING = "java.lang.String";
    private static final String V4 = "<java.net.Inet4Address: void <init>()>";
    private static final String V6 = "<java.net.Inet6Address: void <init>()>";
    private static final List<String> INTERFACE = List.of(
            "java.net.NetworkInterface",
            "<java.net.NetworkInterface: void <init>()>",
            STRING,
            "name",
            STRING,
            "displayName",
            "java.net.InetAddress[]",
            "java.net.InterfaceAddress[]",
            "java.net.InterfaceAddress",
            "<java.net.InterfaceAddress: void <init>()>",
            "java.net.Inet4Address",
            V4,
            "element",
            "address",
            "java.net.Inet6Address",
            V6,
            "element",
            "address",
            "java.net.Inet4Address",
            V4,
            "broadcast",
            "element",
            "java.net.NetworkInterface[]",
            "element",
            "addrs",
            "bindings",
            "childs",
            "parent");
    private static final List<String> BUFFER =
            List.of("java.nio.DirectByteBuffer", "<java.nio.DirectByteBuffer: void <init>(long,long)>");
    private static final String PROXY = "<java.net.Proxy: void <init>(java.net.Proxy$Type,java.net.SocketAddress)>";
    private static final String FILLED = "<sun.nio.fs.WindowsNativeDispatcher: void ";

    /** What the model of each native makes, calls, loads and stores, sorted. */
    private static final Map<String, List<String>> MODELS = Map.ofEntries(
            Map.entry(
                    "<sun.nio.fs.WindowsNativeDispatcher: java.lang.String ConvertSidToStringSid(long)>",
                    List.of(STRING)),
            Map.entry("<sun.nio.fs.WindowsNativeDispatcher: java.lang.String FindNextStream0(long)>", List.of(STRING)),
            Map.entry(
                    "<sun.nio.fs.RegistryFileTypeDetector: java.lang.String queryStringValue(long,long)>",
                    List.of(STRING)),
            Map.entry(
                    "<jdk.internal.loader.BootLoader: java.lang.String getSystemPackageLocation(java.lang.String)>",
                    List.of(STRING)),
            Map.entry(
                    "<jdk.internal.reflect.ConstantPool: java.lang.String getUTF8At0(java.lang.Object,int)>",
                    List.of(STRING)),
            Map.entry("<sun.management.VMManagementImpl: java.lang.String getVersion0()>", List.of(STRING)),
            Map.entry("<jdk.jfr.internal.JVM: java.lang.String getPid()>", List.of(STRING)),
            Map.entry("<jdk.jfr.internal.JVM: java.lang.String getDumpPath()>", List.of(STRING)),
            Map.entry(
                    "<jdk.internal.loader.BootLoader: java.lang.String[] getSystemPackageNames()>",
                    List.of(STRING + "[]", STRING, "element")),
            Map.entry(
                    "<jdk.internal.misc.VM: java.lang.String[] getRuntimeArguments()>",
                    List.of(STRING + "[]", STRING, "element")),
            Map.entry("<java.lang.Class: byte[] getRawAnnotations()>", List.of("byte[]")),
            Map.entry("<java.lang.Class: byte[] getRawTypeAnnotations()>", List.of("byte[]")),
            Map.entry("<java.lang.reflect.Executable: byte[] getTypeAnnotationBytes0()>", List.of("byte[]")),
            Map.entry("<java.lang.reflect.Field: byte[] getTypeAnnotationBytes0()>", List.of("byte[]")),
            Map.entry(
                    "<java.net.NetworkInterface: byte[] getMacAddr0(byte[],java.lang.String,int)>", List.of("byte[]")),
            Map.entry(
                    "<sun.nio.ch.UnixDomainSockets: byte[] localAddress0(java.io.FileDescriptor)>", List.of("byte[]")),
            Map.entry(
                    "<jdk.jfr.internal.JVM: long[] setMethodTraceFilters(java.lang.String[],java.lang.String[],java.lang.String[],int[])>",
                    List.of("long[]")),
            Map.entry("<jdk.jfr.internal.JVM: long[] drainStaleMethodTracerIds()>", List.of("long[]")),
            Map.entry(
                    "<java.lang.Class: jdk.internal.reflect.ConstantPool getConstantPool()>",
                    List.of("jdk.internal.reflect.ConstantPool")),
            Map.entry(
                    FILLED + "FindFirstStream0(long,sun.nio.fs.WindowsNativeDispatcher$FirstStream)>",
                    List.of(STRING, "name")),
            Map.entry(
                    FILLED + "LookupAccountSid0(long,sun.nio.fs.WindowsNativeDispatcher$Account)>",
                    List.of(STRING, "domain", STRING, "name")),
            Map.entry("<java.net.NetworkInterface: java.net.NetworkInterface[] getAll()>", INTERFACE),
            Map.entry("<java.net.NetworkInterface: java.net.NetworkInterface getByName0(java.lang.String)>", INTERFACE),
            Map.entry("<java.net.NetworkInterface: java.net.NetworkInterface getByIndex0(int)>", INTERFACE),
            Map.entry(
                    "<java.net.NetworkInterface: java.net.NetworkInterface getByInetAddress0(java.net.InetAddress)>",
                    INTERFACE),
            Map.entry(
                    "<sun.nio.ch.Net: java.net.InetAddress localInetAddress(java.io.FileDescriptor)>",
                    List.of("java.net.Inet4Address", V4, "java.net.Inet6Address", V6)),
            Map.entry(
                    "<sun.nio.ch.Net: int accept(java.io.FileDescriptor,java.io.FileDescriptor,java.net.InetSocketAddress[])>",
                    List.of(
                            "java.net.Inet4Address",
                            V4,
                            "java.net.InetSocketAddress",
                            "<java.net.InetSocketAddress: void <init>(java.net.InetAddress,int)>",
                            "element",
                            "java.net.Inet6Address",
                            V6,
                            "java.net.InetSocketAddress",
                            "<java.net.InetSocketAddress: void <init>(java.net.InetAddress,int)>",
                            "element")),
            Map.entry(
                    "<sun.nio.ch.UnixDomainSockets: int accept0(java.io.FileDescriptor,java.io.FileDescriptor,java.lang.Object[])>",
                    List.of("byte[]", "element")),
            Map.entry(
                    "<sun.net.spi.DefaultProxySelector: java.net.Proxy[] getSystemProxies(java.lang.String,java.lang.String)>",
                    List.of(
                            "<java.net.InetSocketAddress: java.net.InetSocketAddress createUnresolved(java.lang.String,int)>",
                            "java.net.Proxy[]",
                            "load HTTP",
                            "java.net.Proxy",
                            PROXY,
                            "element",
                            "load SOCKS",
                            "java.net.Proxy",
                            PROXY,
                            "element",
                            "load NO_PROXY",
                            "element")),
            Map.entry(
                    "<jdk.internal.perf.Perf: java.nio.ByteBuffer createLong(java.lang.String,int,int,long)>", BUFFER),
            Map.entry(
                    "<jdk.internal.perf.Perf: java.nio.ByteBuffer createByteArray(java.lang.String,int,int,byte[],int)>",
                    BUFFER),
            Map.entry(
                    "<jdk.internal.jimage.NativeImageBuffer: java.nio.ByteBuffer getNativeMap(java.lang.String)>",
                    BUFFER),
            Map.entry(
                    "<sun.management.MemoryImpl: java.lang.management.MemoryUsage getMemoryUsage0(boolean)>",
                    List.of(
                            "java.lang.management.MemoryUsage",
                            "<java.lang.management.MemoryUsage: void <init>(long,long,long,long)>")),
            Map.entry(
                    "<sun.management.MemoryImpl: java.lang.management.MemoryManagerMXBean[] getMemoryManagers0()>",
                    List.of(
                            "java.lang.management.MemoryManagerMXBean[]",
                            STRING,
                            "<sun.management.ManagementFactoryHelper: java.lang.management.MemoryManagerMXBean createMemoryManager(java.lang.String)>",
                            "element",
                            STRING,
                            STRING,
                            "<sun.management.ManagementFactoryHelper: java.lang.management.GarbageCollectorMXBean createGarbageCollector(java.lang.String,java.lang.String)>",
                            "element")),
            Map.entry(
                    "<sun.management.MemoryImpl: java.lang.management.MemoryPoolMXBean[] getMemoryPools0()>",
                    List.of(
                            "java.lang.management.MemoryPoolMXBean[]",
                            STRING,
                            "<sun.management.ManagementFactoryHelper: java.lang.management.MemoryPoolMXBean createMemoryPool(java.lang.String,boolean,long,long)>",
                            "element")),
            Map.entry(
                    "<sun.management.ThreadImpl: java.lang.management.ThreadInfo[] dumpThreads0(long[],boolean,boolean,int)>",
                    List.of(
                            "<java.lang.Thread: java.lang.Thread currentThread()>",
                            "java.lang.Object",
                            "<java.lang.Object: void <init>()>",
                            "java.lang.StackTraceElement",
                            STRING,
                            "classLoaderName",
                            STRING,
                            "moduleName",
                            STRING,
                            "moduleVersion",
                            STRING,
                            "declaringClass",
                            STRING,
                            "methodName",
                            STRING,
                            "fileName",
                            "java.lang.StackTraceElement[]",
                            "element",
                            "java.lang.Object[]",
                            "element",
                            "java.lang.management.ThreadInfo[]",
                            "int[]",
                            "java.lang.management.ThreadInfo",
                            "<java.lang.management.ThreadInfo: void <init>(java.lang.Thread,int,java.lang.Object,java.lang.Thread,long,long,long,long,java.lang.StackTraceElement[],java.lang.Object[],int[],java.lang.Object[])>",
                            "element")));

    private static final List<String> KEY = List.of("client fixture", "format 1");

    @TempDir
    Path root;

    @Test
    void reachesWhatAVirtualMachineRuns() throws IOException, InterruptedException {
        final Path classes = Files.createDirectories(this.root.resolve("classes"));
        final Path source = Files.writeString(this.root.resolve("Main.java"), SOURCE, StandardCharsets.UTF_8);
        assertThat(Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler")
                        .run(null, null, null, "-d", classes.toString(), source.toString()))
                .isZero();
        assertThat(this.run(classes))
                .as("what the virtual machine ran")
                .isEqualTo("[annotation, collectors, dump, frames, local,"
                        + " memory, owner, packages, proxies, recorder, remote, scoped, streams]");

        this.analyse(this.jar(classes));
        final Map<String, String> missing = new TreeMap<>(CALLED);
        missing.entrySet()
                .removeIf(call -> this.callees("fixture/Main#" + call.getKey()).contains(call.getValue()));
        assertThat(missing).as("calls without their target").isEmpty();
        MODELS.forEach((signature, made) ->
                assertThat(made(signature)).as(signature).containsExactlyInAnyOrderElementsOf(made));
    }

    private String run(final Path classes) throws IOException, InterruptedException {
        final Path output = this.root.resolve("output.txt");
        final Process process = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        UtcZone.ARGUMENT,
                        "-cp",
                        classes.toString(),
                        "fixture.Main")
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start();
        assertThat(process.waitFor(120, TimeUnit.SECONDS))
                .as("the fixture ended")
                .isTrue();
        return Files.readString(output, StandardCharsets.UTF_8).strip();
    }

    private static List<String> made(final String signature) {
        return Objects.requireNonNull(World.get().getClassHierarchy().getJREMethod(signature), signature)
                .getIR()
                .stmts()
                .map(LibraryNativesGraphTest::describe)
                .filter(text -> !text.isEmpty())
                .toList();
    }

    private static String describe(final Stmt stmt) {
        return switch (stmt) {
            case New made -> made.getRValue().getType().getName();
            case Invoke invoke -> invoke.getMethodRef().resolve().getSignature();
            case LoadField load -> "load " + load.getFieldRef().getName();
            case StoreField store -> store.getFieldRef().getName();
            case StoreArray store -> "element";
            default -> "";
        };
    }

    private Set<String> callees(final String method) {
        try {
            final Path out = this.root.resolve("graph");
            final SolvedCalls calls = SolvedCalls.read(out, KEY);
            return calls.reached().contains(method) ? calls.callees(method) : Set.of();
        } catch (final IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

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

    private void analyse(final Path jar) throws IOException {
        FinalProfile.analyse(
                this.root.resolve("graph"),
                this.root.resolve("work"),
                jar,
                List.of(),
                "fixture.Main",
                List.of(),
                List.of(),
                List.of("fixture/"),
                options(),
                "fixture/Main#server()Lfixture/Main$Server;",
                KEY);
    }
}
