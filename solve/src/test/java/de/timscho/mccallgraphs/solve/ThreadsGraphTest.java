package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Reader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.ir.stmt.StoreField;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.natives.DefaultNativeModel;

/**
 * Threads that a container starts, the exceptions that a virtual machine makes, and natives without a library use of
 * their own, with the JDK analysed under the module's own options, against what a virtual machine runs on the same class.
 */
@SlowTest
class ThreadsGraphTest {

    private static final String SOURCE = """
            package fixture;
            import java.lang.management.ManagementFactory;
            import java.lang.management.MemoryPoolMXBean;
            import java.nio.channels.SocketChannel;
            import java.util.Set;
            import java.util.TreeSet;
            import java.util.concurrent.ConcurrentSkipListSet;
            import java.util.concurrent.ExecutorService;
            import java.util.concurrent.Executors;
            public final class Main {
                static final class Server { }
                Server server() { return null; }
                static Class<?>[] analysed() {
                    return new Class<?>[] {
                        sun.security.mscapi.SunMSCAPI.class,
                        sun.security.krb5.Credentials.class,
                        sun.net.www.protocol.http.ntlm.NTLMAuthentication.class,
                        sun.util.locale.provider.HostLocaleProviderAdapterImpl.class,
                        com.sun.management.internal.PlatformMBeanProviderImpl.class,
                        sun.awt.windows.WToolkit.class,
                        sun.awt.Win32GraphicsDevice.class,
                        sun.java2d.d3d.D3DGraphicsDevice.class,
                        jdk.internal.vm.ThreadDumper.class
                    };
                }
                static native byte[] bytes();
                static native int[][] numbers();
                static native String[][] texts();
                static native Object[] objects();
                static native Server served();
                static final Set<String> RAN = new ConcurrentSkipListSet<>();
                static void pools() {
                    for (MemoryPoolMXBean bean : ManagementFactory.getMemoryPoolMXBeans()) {
                        if (bean.getUsage().getUsed() >= 0) { RAN.add("pools"); }
                        managers(bean);
                    }
                }
                static void managers(MemoryPoolMXBean bean) {
                    for (String name : bean.getMemoryManagerNames()) {
                        if (name.concat("x").length() > 0) { RAN.add("managers"); }
                    }
                }
                static void fault() {
                    Object[] array = new String[1];
                    array[0] = Integer.valueOf(RAN.size());
                }
                static void uncaught(Thread thread, Throwable thrown) {
                    if (thrown instanceof ArrayStoreException made) { stored(made); }
                    System.out.println(RAN);
                }
                static void stored(ArrayStoreException made) {
                    if (made.getMessage().concat("x").length() > 0) { RAN.add("stored"); }
                    if (made.getCause() == null) { RAN.add("cause"); }
                }
                public static void main(String[] args) throws Exception {
                    pools();
                    Thread.setDefaultUncaughtExceptionHandler(Main::uncaught);
                    fault();
                }
            }
            """;

    /** A pool starts a thread of the program's class. */
    private static final String POOLED = """
            package fixture;
            import java.util.concurrent.ExecutorService;
            import java.util.concurrent.Executors;
            public final class Main {
                static final class Server { }
                Server server() { return null; }
                static class MyThread extends Thread {
                    MyThread(Runnable target) { super(target); }
                    void used() { System.out.print("used"); }
                }
                static void pooled() { ((MyThread) Thread.currentThread()).used(); }
                public static void main(String[] args) {
                    ExecutorService pool = Executors.newFixedThreadPool(1, MyThread::new);
                    pool.execute(Main::pooled);
                    pool.shutdown();
                }
            }
            """;

    /** The initialization of the main class fails. */
    private static final String FAILING = """
            package fixture;
            public final class Main extends Base {
                static final class Server { }
                Server server() { return null; }
                static class Handler {
                    static void uncaught(Thread thread, Throwable thrown) {
                        System.out.print("uncaught ");
                        if (thrown instanceof ExceptionInInitializerError error) { cause(error.getCause()); }
                        if (thrown instanceof Fatal fatal) { fatal(fatal); }
                    }
                    static void fatal(Fatal fatal) { System.out.print(fatal.getMessage()); }
                    static void cause(Throwable cause) { System.out.print(cause.getMessage()); }
                }
                static class Fatal extends Error {
                    @Override public String getMessage() { return "fatal "; }
                }
                static class Marker extends RuntimeException {
                    @Override public String getMessage() { return "marker "; }
                    @Override public Throwable fillInStackTrace() { return this; }
                }
                public static void main(String[] args) { }
            }
            class Base {
                static {
                    Thread.setDefaultUncaughtExceptionHandler(Main.Handler::uncaught);
                    if (System.nanoTime() != 0) { throw new Main.Marker(); }
                    if (System.nanoTime() != 1) { throw new Main.Fatal(); }
                }
            }
            """;

    private static final String CONCAT = "java/lang/String#concat(Ljava/lang/String;)Ljava/lang/String;";

    /** The calls on what the natives and the virtual machine give, by fixture method. */
    private static final List<List<String>> CALLED = List.of(
            List.of("pools()V", "java/lang/management/MemoryUsage#getUsed()J"),
            List.of("managers(Ljava/lang/management/MemoryPoolMXBean;)V", CONCAT),
            List.of("stored(Ljava/lang/ArrayStoreException;)V", "java/lang/Throwable#getMessage()Ljava/lang/String;"),
            List.of("stored(Ljava/lang/ArrayStoreException;)V", "java/lang/Throwable#getCause()Ljava/lang/Throwable;"),
            List.of("stored(Ljava/lang/ArrayStoreException;)V", CONCAT));

    /** The natives without a model of their own that return strings or arrays of primitive values. */
    private static final Map<String, List<String>> RESULTS = Map.of(
            "<sun.nio.ch.Iocp: java.lang.String getErrorMessage(int)>", List.of("java.lang.String"),
            "<sun.util.locale.provider.HostLocaleProviderAdapterImpl: java.lang.String[] getEras(java.lang.String,java.lang.String[])>",
                    List.of("java.lang.String", "java.lang.String[]", "element", "copy"),
            "<sun.net.www.protocol.http.ntlm.NTLMAuthSequence: byte[] getNextToken(long,byte[],sun.net.www.protocol.http.ntlm.NTLMAuthSequence$Status)>",
                    List.of("byte[]", "copy"),
            "<fixture.Main: byte[] bytes()>", List.of("byte[]", "copy"),
            "<fixture.Main: int[][] numbers()>", List.of("int[]", "int[][]", "element", "copy"),
            "<fixture.Main: java.lang.String[][] texts()>",
                    List.of(
                            "java.lang.String",
                            "java.lang.String[]",
                            "element",
                            "java.lang.String[][]",
                            "element",
                            "copy"),
            "<fixture.Main: java.lang.Object[] objects()>", List.of(),
            "<fixture.Main: fixture.Main$Server served()>", List.of(),
            "<java.lang.Class: java.lang.Object[] getEnclosingMethod0()>", List.of());

    /** What the model of each native makes, calls, loads and stores, in order. */
    private static final Map<String, String> MODELS = Map.ofEntries(
            Map.entry(
                    "<jdk.internal.vm.ThreadSnapshot: jdk.internal.vm.ThreadSnapshot create(java.lang.Thread)>",
                    "jdk.internal.vm.ThreadSnapshot | <jdk.internal.vm.ThreadSnapshot: void <init>()> | java.lang.StackTraceElement | java.lang.String | classLoaderName | java.lang.String | moduleName | java.lang.String | moduleVersion | java.lang.String | declaringClass | java.lang.String | methodName | java.lang.String | fileName | java.lang.StackTraceElement[] | element | java.lang.Object | <java.lang.Object: void <init>()> | jdk.internal.vm.ThreadSnapshot$ThreadLock | <jdk.internal.vm.ThreadSnapshot$ThreadLock: void <init>()> | obj | jdk.internal.vm.ThreadSnapshot$ThreadLock[] | element | <java.lang.Thread: java.lang.Thread currentThread()> | java.lang.String | name | carrierThread | stackTrace | locks | blockerObject | parkBlockerOwner | copy"),
            Map.entry(
                    "<com.sun.management.internal.DiagnosticCommandImpl: com.sun.management.internal.DiagnosticCommandInfo[] getDiagnosticCommandInfo(java.lang.String[])>",
                    "java.lang.String | java.lang.String | java.lang.String | java.lang.String | com.sun.management.internal.DiagnosticCommandArgumentInfo | <com.sun.management.internal.DiagnosticCommandArgumentInfo: void <init>(java.lang.String,java.lang.String,java.lang.String,java.lang.String,boolean,boolean,boolean,int)> | com.sun.management.internal.DiagnosticCommandArgumentInfo[] | element | com.sun.management.internal.DiagnosticCommandInfo[] | java.lang.String | java.lang.String | java.lang.String | <java.util.Arrays: java.util.List asList(java.lang.Object[])> | com.sun.management.internal.DiagnosticCommandInfo | <com.sun.management.internal.DiagnosticCommandInfo: void <init>(java.lang.String,java.lang.String,java.lang.String,boolean,java.util.List)> | element | copy"),
            Map.entry(
                    "<com.sun.management.internal.GcInfoBuilder: void fillGcAttributeInfo(java.lang.management.GarbageCollectorMXBean,int,java.lang.String[],char[],java.lang.String[])>",
                    "java.lang.String | element | java.lang.String | element"),
            Map.entry(
                    "<com.sun.management.internal.GcInfoBuilder: com.sun.management.GcInfo getLastGcInfo0(java.lang.management.GarbageCollectorMXBean,int,java.lang.Object[],char[],java.lang.management.MemoryUsage[],java.lang.management.MemoryUsage[])>",
                    "java.lang.Boolean | <java.lang.Boolean: void <init>(boolean)> | element | java.lang.Character | <java.lang.Character: void <init>(char)> | element | java.lang.Byte | <java.lang.Byte: void <init>(byte)> | element | java.lang.Short | <java.lang.Short: void <init>(short)> | element | java.lang.Integer | <java.lang.Integer: void <init>(int)> | element | java.lang.Long | <java.lang.Long: void <init>(long)> | element | java.lang.Float | <java.lang.Float: void <init>(float)> | element | java.lang.Double | <java.lang.Double: void <init>(double)> | element | java.lang.management.MemoryUsage | <java.lang.management.MemoryUsage: void <init>(long,long,long,long)> | element | java.lang.management.MemoryUsage | <java.lang.management.MemoryUsage: void <init>(long,long,long,long)> | element | com.sun.management.GcInfo | <com.sun.management.GcInfo: void <init>(com.sun.management.internal.GcInfoBuilder,long,long,long,java.lang.management.MemoryUsage[],java.lang.management.MemoryUsage[],java.lang.Object[])> | copy"),
            Map.entry(
                    "<com.sun.management.internal.Flag: int getFlags(java.lang.String[],com.sun.management.internal.Flag[],int)>",
                    "java.lang.String | java.lang.Boolean | <java.lang.Boolean: void <init>(boolean)> | java.lang.Character | <java.lang.Character: void <init>(char)> | java.lang.Byte | <java.lang.Byte: void <init>(byte)> | java.lang.Short | <java.lang.Short: void <init>(short)> | java.lang.Integer | <java.lang.Integer: void <init>(int)> | java.lang.Long | <java.lang.Long: void <init>(long)> | java.lang.Float | <java.lang.Float: void <init>(float)> | java.lang.Double | <java.lang.Double: void <init>(double)> | load DEFAULT | java.lang.String | com.sun.management.internal.Flag | <com.sun.management.internal.Flag: void <init>(java.lang.String,java.lang.Object,boolean,boolean,com.sun.management.VMOption$Origin)> | element | java.lang.String | com.sun.management.internal.Flag | <com.sun.management.internal.Flag: void <init>(java.lang.String,java.lang.Object,boolean,boolean,com.sun.management.VMOption$Origin)> | element | java.lang.String | com.sun.management.internal.Flag | <com.sun.management.internal.Flag: void <init>(java.lang.String,java.lang.Object,boolean,boolean,com.sun.management.VMOption$Origin)> | element | java.lang.String | com.sun.management.internal.Flag | <com.sun.management.internal.Flag: void <init>(java.lang.String,java.lang.Object,boolean,boolean,com.sun.management.VMOption$Origin)> | element | java.lang.String | com.sun.management.internal.Flag | <com.sun.management.internal.Flag: void <init>(java.lang.String,java.lang.Object,boolean,boolean,com.sun.management.VMOption$Origin)> | element | java.lang.String | com.sun.management.internal.Flag | <com.sun.management.internal.Flag: void <init>(java.lang.String,java.lang.Object,boolean,boolean,com.sun.management.VMOption$Origin)> | element | java.lang.String | com.sun.management.internal.Flag | <com.sun.management.internal.Flag: void <init>(java.lang.String,java.lang.Object,boolean,boolean,com.sun.management.VMOption$Origin)> | element | java.lang.String | com.sun.management.internal.Flag | <com.sun.management.internal.Flag: void <init>(java.lang.String,java.lang.Object,boolean,boolean,com.sun.management.VMOption$Origin)> | element | java.lang.String | com.sun.management.internal.Flag | <com.sun.management.internal.Flag: void <init>(java.lang.String,java.lang.Object,boolean,boolean,com.sun.management.VMOption$Origin)> | element"),
            Map.entry(
                    "<sun.security.mscapi.CKeyPairGenerator$RSA: sun.security.mscapi.CKeyPair generateCKeyPair(java.lang.String,int,java.lang.String)>",
                    "sun.security.mscapi.CKeyPair | <sun.security.mscapi.CKeyPair: void <init>(java.lang.String,long,long,int)> | copy"),
            Map.entry(
                    "<sun.security.mscapi.CKeyStore: sun.security.mscapi.CPrivateKey storePrivateKey(java.lang.String,byte[],java.lang.String,int)>",
                    "<sun.security.mscapi.CPrivateKey: sun.security.mscapi.CPrivateKey of(java.lang.String,long,long,int)> | copy"),
            Map.entry(
                    "<sun.security.mscapi.CKeyStore: void loadKeysOrCertificateChains(java.lang.String,int)>",
                    "java.lang.String | java.util.ArrayList | <java.util.ArrayList: void <init>()> | byte[] | <sun.security.mscapi.CKeyStore: void generateCertificate(byte[],java.util.Collection)> | <sun.security.mscapi.CKeyStore: void generateCertificateChain(java.lang.String,java.util.Collection)> | <sun.security.mscapi.CKeyStore: void generateKeyAndCertificateChain(boolean,java.lang.String,long,long,int,java.util.Collection)>"),
            Map.entry(
                    "<sun.security.krb5.Credentials: sun.security.krb5.Credentials acquireDefaultNativeCreds(int[])>",
                    "byte[] | sun.security.krb5.internal.Ticket | <sun.security.krb5.internal.Ticket: void <init>(byte[])> | java.lang.String[] | java.lang.String | element | java.lang.String | sun.security.krb5.PrincipalName | <sun.security.krb5.PrincipalName: void <init>(java.lang.String[],java.lang.String)> | byte[] | sun.security.krb5.EncryptionKey | <sun.security.krb5.EncryptionKey: void <init>(int,byte[])> | byte[] | sun.security.krb5.internal.TicketFlags | <sun.security.krb5.internal.TicketFlags: void <init>(int,byte[])> | java.lang.String | sun.security.krb5.internal.KerberosTime | <sun.security.krb5.internal.KerberosTime: void <init>(java.lang.String)> | sun.security.krb5.Credentials | <sun.security.krb5.Credentials: void <init>(sun.security.krb5.internal.Ticket,sun.security.krb5.PrincipalName,sun.security.krb5.PrincipalName,sun.security.krb5.PrincipalName,sun.security.krb5.PrincipalName,sun.security.krb5.EncryptionKey,sun.security.krb5.internal.TicketFlags,sun.security.krb5.internal.KerberosTime,sun.security.krb5.internal.KerberosTime,sun.security.krb5.internal.KerberosTime,sun.security.krb5.internal.KerberosTime,sun.security.krb5.internal.HostAddresses)> | copy"),
            Map.entry(
                    "<sun.nio.ch.Net: java.net.InetAddress localInetAddress(java.io.FileDescriptor)>",
                    "java.net.Inet4Address | <java.net.Inet4Address: void <init>()> | copy | java.net.Inet6Address | <java.net.Inet6Address: void <init>()> | copy"),
            Map.entry(
                    "<sun.nio.ch.Net: java.net.InetAddress remoteInetAddress(java.io.FileDescriptor)>",
                    "java.net.Inet4Address | <java.net.Inet4Address: void <init>()> | copy | java.net.Inet6Address | <java.net.Inet6Address: void <init>()> | copy"),
            Map.entry(
                    "<sun.management.MemoryImpl: java.lang.management.MemoryUsage getMemoryUsage0(boolean)>",
                    "java.lang.management.MemoryUsage | <java.lang.management.MemoryUsage: void <init>(long,long,long,long)> | copy"),
            Map.entry(
                    "<sun.management.MemoryPoolImpl: java.lang.management.MemoryUsage getUsage0()>",
                    "java.lang.management.MemoryUsage | <java.lang.management.MemoryUsage: void <init>(long,long,long,long)> | copy"),
            Map.entry(
                    "<sun.management.MemoryPoolImpl: java.lang.management.MemoryUsage getPeakUsage0()>",
                    "java.lang.management.MemoryUsage | <java.lang.management.MemoryUsage: void <init>(long,long,long,long)> | copy"),
            Map.entry(
                    "<sun.management.MemoryPoolImpl: java.lang.management.MemoryUsage getCollectionUsage0()>",
                    "java.lang.management.MemoryUsage | <java.lang.management.MemoryUsage: void <init>(long,long,long,long)> | copy"),
            Map.entry(
                    "<sun.management.MemoryImpl: java.lang.management.MemoryManagerMXBean[] getMemoryManagers0()>",
                    "java.lang.management.MemoryManagerMXBean[] | java.lang.String | <sun.management.ManagementFactoryHelper: java.lang.management.MemoryManagerMXBean createMemoryManager(java.lang.String)> | element | java.lang.String | java.lang.String | <sun.management.ManagementFactoryHelper: java.lang.management.GarbageCollectorMXBean createGarbageCollector(java.lang.String,java.lang.String)> | element | copy"),
            Map.entry(
                    "<sun.management.MemoryPoolImpl: java.lang.management.MemoryManagerMXBean[] getMemoryManagers0()>",
                    "java.lang.management.MemoryManagerMXBean[] | java.lang.String | <sun.management.ManagementFactoryHelper: java.lang.management.MemoryManagerMXBean createMemoryManager(java.lang.String)> | element | java.lang.String | java.lang.String | <sun.management.ManagementFactoryHelper: java.lang.management.GarbageCollectorMXBean createGarbageCollector(java.lang.String,java.lang.String)> | element | copy"),
            Map.entry(
                    "<sun.management.MemoryImpl: java.lang.management.MemoryPoolMXBean[] getMemoryPools0()>",
                    "java.lang.management.MemoryPoolMXBean[] | java.lang.String | <sun.management.ManagementFactoryHelper: java.lang.management.MemoryPoolMXBean createMemoryPool(java.lang.String,boolean,long,long)> | element | copy"),
            Map.entry(
                    "<sun.management.MemoryManagerImpl: java.lang.management.MemoryPoolMXBean[] getMemoryPools0()>",
                    "java.lang.management.MemoryPoolMXBean[] | java.lang.String | <sun.management.ManagementFactoryHelper: java.lang.management.MemoryPoolMXBean createMemoryPool(java.lang.String,boolean,long,long)> | element | copy"),
            Map.entry(
                    "<sun.security.mscapi.CSignature: sun.security.mscapi.CPublicKey importPublicKey(java.lang.String,byte[],int)>",
                    "<sun.security.mscapi.CPublicKey: sun.security.mscapi.CPublicKey of(java.lang.String,long,long,int)> | copy"),
            Map.entry(
                    "<sun.security.mscapi.CSignature: sun.security.mscapi.CPublicKey importECPublicKey(java.lang.String,byte[],int)>",
                    "<sun.security.mscapi.CPublicKey: sun.security.mscapi.CPublicKey of(java.lang.String,long,long,int)> | copy"),
            Map.entry("<sun.awt.Win32GraphicsConfig: java.awt.Rectangle getBounds(int)>", "java.awt.Rectangle"),
            Map.entry("<sun.awt.windows.WWindowPeer: java.awt.Dimension getNativeWindowSize()>", "java.awt.Dimension"),
            Map.entry("<sun.awt.windows.WComponentPeer: java.awt.Point getLocationOnScreen()>", "java.awt.Point"),
            Map.entry("<sun.awt.windows.WToolkit: java.awt.Insets getScreenInsets(int)>", "java.awt.Insets"),
            Map.entry(
                    "<sun.awt.Win32GraphicsDevice: java.awt.DisplayMode getCurrentDisplayMode(int)>",
                    "java.awt.DisplayMode | <java.awt.DisplayMode: void <init>(int,int,int,int)> | copy"),
            Map.entry(
                    "<sun.java2d.d3d.D3DGraphicsDevice: java.awt.DisplayMode getCurrentDisplayModeNative(int)>",
                    "java.awt.DisplayMode | <java.awt.DisplayMode: void <init>(int,int,int,int)> | copy"),
            Map.entry(
                    "<sun.awt.Win32GraphicsDevice: void enumDisplayModes(int,java.util.ArrayList)>",
                    "java.awt.DisplayMode | <java.awt.DisplayMode: void <init>(int,int,int,int)> | <java.util.ArrayList: boolean add(java.lang.Object)>"),
            Map.entry(
                    "<sun.java2d.d3d.D3DGraphicsDevice: void enumDisplayModesNative(int,java.util.ArrayList)>",
                    "java.awt.DisplayMode | <java.awt.DisplayMode: void <init>(int,int,int,int)> | <java.util.ArrayList: boolean add(java.lang.Object)>"),
            Map.entry(
                    "<sun.awt.Win32GraphicsDevice: java.awt.image.ColorModel makeColorModel(int,boolean)>",
                    "java.awt.image.DirectColorModel | <java.awt.image.DirectColorModel: void <init>(int,int,int,int)> | copy | int[] | byte[] | java.math.BigInteger | <java.math.BigInteger: void <init>(byte[])> | java.awt.image.IndexColorModel | <java.awt.image.IndexColorModel: void <init>(int,int,int[],int,int,java.math.BigInteger)> | copy"),
            Map.entry(
                    "<sun.awt.windows.WToolkit: java.awt.image.ColorModel makeColorModel()>",
                    "java.awt.image.DirectColorModel | <java.awt.image.DirectColorModel: void <init>(int,int,int,int)> | copy | int[] | byte[] | java.math.BigInteger | <java.math.BigInteger: void <init>(byte[])> | java.awt.image.IndexColorModel | <java.awt.image.IndexColorModel: void <init>(int,int,int[],int,int,java.math.BigInteger)> | copy"));

    private static final List<String> KEY = List.of("client fixture", "format 1");

    @TempDir
    Path root;

    @Test
    void reachesWhatAVirtualMachineRuns() throws IOException, InterruptedException {
        final Path classes = this.compile(SOURCE);
        assertThat(this.run(classes)).as("what the virtual machine ran").isEqualTo("[cause, managers, pools, stored]");

        this.analyse(this.jar(classes));
        final List<List<String>> missing = new ArrayList<>(CALLED);
        missing.removeIf(call -> this.callees("fixture/Main#" + call.getFirst()).contains(call.getLast()));
        assertThat(missing).as("calls without their target").isEmpty();
        RESULTS.forEach(
                (signature, made) -> assertThat(made(signature)).as(signature).isEqualTo(made));
        final Map<String, String> other = new TreeMap<>();
        MODELS.forEach((signature, made) -> {
            final String is = String.join(" | ", made(signature));
            if (!is.equals(made)) {
                other.put(signature, is);
            }
        });
        assertThat(other).as("models that are not as listed").isEmpty();
        missingMembersAreFound();
    }

    @Test
    void aThreadAPoolStartsIsACurrentThread() throws IOException, InterruptedException {
        final Path classes = this.compile(POOLED);
        assertThat(this.run(classes)).as("what the virtual machine ran").isEqualTo("used");

        this.analyse(this.jar(classes));
        assertThat(this.callees("fixture/Main#pooled()V")).contains("fixture/Main$MyThread#used()V");
    }

    @Test
    void passesOnWhatTheInitializationOfTheMainClassThrows() throws IOException, InterruptedException {
        final Path classes = this.compile(FAILING);
        assertThat(this.run(classes))
                .as("the virtual machine prints the error itself, with its cause")
                .contains("ExceptionInInitializerError", "Caused by: fixture.Main$Marker: marker");

        this.analyse(this.jar(classes));
        assertThat(this.callees("fixture/Main$Handler#cause(Ljava/lang/Throwable;)V"))
                .contains("fixture/Main$Marker#getMessage()Ljava/lang/String;");
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final Var cause = Objects.requireNonNull(World.get()
                        .getClassHierarchy()
                        .getMethod("<java.lang.ExceptionInInitializerError: void <init>(java.lang.Throwable)>"))
                .getIR()
                .getParam(0);
        assertThat(result.getPointsToSet(cause))
                .extracting(thrown -> thrown.getType().getName())
                .contains("fixture.Main$Marker", "fixture.Main$Fatal");
        final Var uncaught = Objects.requireNonNull(World.get()
                        .getClassHierarchy()
                        .getMethod("<java.lang.Thread: void dispatchUncaughtException(java.lang.Throwable)>"))
                .getIR()
                .getParam(0);
        assertThat(result.getPointsToSet(uncaught))
                .extracting(thrown -> thrown.getType().getName())
                .as("what the virtual machine may pass to the handler")
                .contains("fixture.Main$Fatal");
        final List<Obj> made = result.getPointsToSet(uncaught).stream()
                .filter(thrown -> thrown.toString().contains("<made-by-vm>"))
                .toList();
        assertThat(made).isNotEmpty();
        final JField message = Objects.requireNonNull(
                World.get().getClassHierarchy().getJREField("<java.lang.Throwable: java.lang.String detailMessage>"));
        final JField causeField = Objects.requireNonNull(
                World.get().getClassHierarchy().getJREField("<java.lang.Throwable: java.lang.Throwable cause>"));
        assertThat(made).allSatisfy(thrown -> {
            assertThat(result.getPointsToSet(thrown, message)).isNotEmpty();
            assertThat(result.getPointsToSet(thrown, causeField)).contains(thrown);
        });
        assertThat(this.callees("fixture/Main$Handler#fatal(Lfixture/Main$Fatal;)V"))
                .contains("fixture/Main$Fatal#getMessage()Ljava/lang/String;");
    }

    /** A native or a member of a model that the library lacks fails from Java 25 on, unless its class is absent. */
    private static void missingMembersAreFound() {
        for (final String sig : List.of(
                "<java.lang.Thread: void start0()>",
                "<java.lang.StackTraceElement: void initStackTraceElements(java.lang.StackTraceElement[],java.lang.Object,int)>",
                "<java.net.Inet6Address: void <init>(java.lang.String,byte[])>",
                "<java.net.InterfaceAddress: java.net.Inet4Address broadcast>",
                "<java.net.Proxy$Type: java.net.Proxy$Type SOCKS>",
                "<java.lang.Thread: void dispatchUncaughtException(java.lang.Throwable)>")) {
            assertThat(catchThrowable(() -> model(25, sig)))
                    .as(sig)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(sig)
                    .hasMessageNotContainingAny("does not exist, but");
        }
        assertThat(catchThrowable(() -> model(24, "<java.net.InterfaceAddress: java.net.Inet4Address broadcast>")))
                .as("before Java 25")
                .isNull();
        final JMethod all = Objects.requireNonNull(World.get()
                .getClassHierarchy()
                .getMethod("<java.net.NetworkInterface: java.net.NetworkInterface[] getAll()>"));
        assertThat(catchThrowable(() -> model(25, "java.net.InterfaceAddress").buildNativeIR(all)))
                .as("an absent class")
                .isNull();
        assertThat(catchThrowable(() -> model(25, "jdk.jfr.internal.JVM")))
                .as("an absent class")
                .isNull();
    }

    /** Makes the model of a library without a member (a signature) or a class (a name). */
    private static DefaultNativeModel model(final int version, final String absent) {
        final ClassHierarchy real = World.get().getClassHierarchy();
        final ClassHierarchy without = (ClassHierarchy) Proxy.newProxyInstance(
                ClassHierarchy.class.getClassLoader(),
                new Class<?>[] {ClassHierarchy.class},
                (proxy, method, arguments) -> {
                    if (arguments != null
                            && arguments.length == 1
                            && arguments[0] instanceof String name
                            && (name.equals(absent) || name.startsWith("<" + absent + ":"))) {
                        return null;
                    }
                    try {
                        return method.invoke(real, arguments);
                    } catch (final InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        return new DefaultNativeModel(World.get().getTypeSystem(), without, version);
    }

    private Path compile(final String text) throws IOException {
        final Path classes = Files.createDirectories(this.root.resolve("classes"));
        final Path source = Files.writeString(this.root.resolve("Main.java"), text, StandardCharsets.UTF_8);
        final List<String> arguments = new ArrayList<>(List.of("-d", classes.toString(), source.toString()));
        arguments.addAll(List.of("--add-modules", "jdk.crypto.mscapi"));
        for (final String module : List.of(
                "jdk.crypto.mscapi/sun.security.mscapi",
                "java.security.jgss/sun.security.krb5",
                "java.base/sun.net.www.protocol.http.ntlm",
                "java.base/sun.util.locale.provider",
                "java.base/jdk.internal.vm",
                "jdk.management/com.sun.management.internal",
                "java.desktop/sun.awt.windows",
                "java.desktop/sun.awt",
                "java.desktop/sun.java2d.d3d")) {
            arguments.addAll(List.of("--add-exports", module + "=ALL-UNNAMED"));
        }
        assertThat(Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler")
                        .run(null, null, null, arguments.toArray(String[]::new)))
                .isZero();
        return classes;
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
        return Objects.requireNonNull(World.get().getClassHierarchy().getMethod(signature), signature)
                .getIR()
                .stmts()
                .map(ThreadsGraphTest::describe)
                .filter(text -> !text.isEmpty())
                .toList();
    }

    private static String describe(final Stmt stmt) {
        return switch (stmt) {
            case New made -> made.getRValue().getType().getName();
            case Invoke invoke -> invoke.getMethodRef().resolve().getSignature();
            case Copy copy -> "copy";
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
