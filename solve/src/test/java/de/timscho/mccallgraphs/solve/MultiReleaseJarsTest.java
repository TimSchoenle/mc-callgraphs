package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import pascal.taie.World;

/**
 * {@link MultiReleaseJars}: the copy holds what a virtual machine of the client's Java loads, and the whole run
 * ({@link CallGraphRun#main}) analyses those bodies, with the upcalls of the version of LWJGL it then reads.
 */
@SlowTest
class MultiReleaseJarsTest {

    private static final String MULTI_RELEASE = "Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n";
    private static final String RELEASE = Integer.toString(Runtime.version().feature());
    /** The code of the stub's method with insertArguments, a row of the list of the tests. */
    private static final String INSERTED = "61dd01b9ff489a5888f37d0929faf069bf26a8a677a536debfc80be01e7b2a79";

    private static final String PLUGINS = "plugins:[pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis,"
            + UpcallPlugin.class.getName() + "," + CallGraphDump.class.getName() + "]";
    private static final String OPTIONS =
            "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;" + PLUGINS;

    /** The contexts and the reflection the analysis of the client runs under, on the fixture only. */
    private static final String CLIENT_OPTIONS = "cs:1-scopeHybrid;implicit-entries:false;only-app:true;"
            + "handle-invokedynamic:false;reflection-inference:string-constant;reflection-members:true;"
            + "reflection-members-lazy:0;reflection-members-unify:true;" + PLUGINS;

    private static final String UPCALL_CREATE =
            "org/lwjgl/system/Upcalls#upcallCreate(Ljava/lang/Class;Ljava/lang/Object;)J";
    /** The client of the tests of a listed leading type: callbacks, another lambda and another object are bound. */
    private static final String LISTED_MAIN = """
            package fixture;
            import org.lwjgl.system.CallbackI;
            import org.lwjgl.system.Upcalls;
            interface EventI extends CallbackI {
                void invoke(long event);
                @Override default void callback(long result, long arguments) { this.invoke(arguments); }
            }
            public final class Main implements EventI {
                static final class Plain { void plain() { plainRan(); } }
                @Override public void invoke(long event) { ran(); }
                static void ran() { }
                static void lambdaRan() { }
                static void otherRan() { }
                static void plainRan() { }
                public static void main(String[] args) throws ReflectiveOperationException {
                    new Main().address();
                    ((EventI) event -> lambdaRan()).address();
                    Upcalls.upcallCreate(Main.class, (Runnable) () -> otherRan());
                    Upcalls.upcallCreate(Main.class, new Plain());
                    Upcalls.upcallCreate(Main.class, Main.class.getDeclaredMethod("ran"));
                }
            }
            """;

    private static final String STUB =
            "java.lang.foreign.Linker.nativeLinker().upcallStub(Other.handle().bindTo(instance), null, null);";
    private static final String CAUGHT = "java.lang.foreign.Linker.nativeLinker().upcallStub("
            + "java.lang.invoke.MethodHandles.catchException(Other.handle().bindTo(instance), Throwable.class, field), null, null);";

    /** Classes that bind an object to the downcall handle of a final field; all but the first give their object away. */
    private static final String CONFINED = """
            package org.lwjgl.system;
            import java.lang.foreign.FunctionDescriptor;
            import java.lang.foreign.Linker;
            import java.lang.invoke.MethodHandle;
            import java.lang.invoke.MethodHandles;
            public final class Confined {
                static Object held;
                public static Object overwrite(String name) throws ReflectiveOperationException {
                    return MethodHandles.lookup().findSetter(Confined.class, name, MethodHandle.class);
                }
                static class Giver { Giver() { held = this; } }
                static class Absent { Absent() { held = this; } }
                interface Plain { default void greet() { } }
                interface Greeting extends Plain { @Override default void greet() { held = this; } }
                static final class ByGreeting implements Plain, Greeting {
                    private final MethodHandle ffm;
                    ByGreeting() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); this.greet(); }
                    MethodHandle bind(Object object) { return ffm.bindTo(object); }
                }
                static final class ByAbsent extends Absent {
                    private final MethodHandle ffm;
                    ByAbsent() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    MethodHandle bind(Object object) { return ffm.bindTo(object); }
                }
                static final class Fresh {
                    private final MethodHandle ffm;
                    private final int kind;
                    Fresh() { this.kind = this.kind(1); ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    private int kind(int given) { return this.kind + given; }
                    MethodHandle bind(Object object) {
                        if (this.kind == 0) { return this.other(); }
                        final MethodHandle bound = ffm.bindTo(object);
                        held = this;
                        return bound;
                    }
                    private MethodHandle other() { held = this; return null; }
                }
                static final class ByConstructor {
                    private final MethodHandle ffm;
                    ByConstructor() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); held = this; }
                    MethodHandle bind(Object object) { return ffm.bindTo(object); }
                }
                static final class ByHelper {
                    private final MethodHandle ffm;
                    ByHelper() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); this.help(); }
                    private void help() { held = this; }
                    MethodHandle bind(Object object) { return ffm.bindTo(object); }
                }
                static final class BySuper extends Giver {
                    private final MethodHandle ffm;
                    BySuper() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    MethodHandle bind(Object object) { return ffm.bindTo(object); }
                }
                static final class ByLambda {
                    private final MethodHandle ffm;
                    ByLambda() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); held = (Runnable) () -> this.bind(null); }
                    MethodHandle bind(Object object) { return ffm.bindTo(object); }
                }
                static final class ByBind {
                    private final MethodHandle ffm;
                    ByBind() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    MethodHandle bind(Object object) { held = this; return ffm.bindTo(object); }
                }
                static final class ByLoop {
                    private final MethodHandle ffm;
                    ByLoop() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    MethodHandle bind(Object object) {
                        MethodHandle bound = null;
                        for (int i = 0; i < 2; i++) { bound = ffm.bindTo(object); held = this; }
                        return bound;
                    }
                }
                static final class Finalized {
                    private final MethodHandle ffm;
                    Finalized() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    MethodHandle bind(Object object) { return ffm.bindTo(object); }
                    @Override protected void finalize() { held = this; }
                }
                static final class Kept {
                    private final MethodHandle ffm;
                    Kept() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    MethodHandle bind(Object object) { return ffm.bindTo(object); }
                }
                static final class Repeated {
                    private final MethodHandle ffm;
                    Repeated() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    MethodHandle bind(Object object) { return ffm.bindTo(object); }
                }
                static final class Reflected {
                    private final MethodHandle ffm;
                    Reflected() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    MethodHandle bind(Object object) { return ffm.bindTo(object); }
                }
                static class Extended {
                    private final MethodHandle ffm;
                    Extended() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    MethodHandle bind(Object object) { return ffm.bindTo(object); }
                }
                static final class Extending extends Extended { Extending() { held = this; } }
                static final class BySwitch {
                    private final MethodHandle ffm;
                    BySwitch() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    MethodHandle bind(Object object, int kind) {
                        held = this;
                        switch (kind) { case 1: return null; }
                        return ffm.bindTo(object);
                    }
                }
                static final class ByHandler {
                    private final MethodHandle ffm;
                    ByHandler() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    MethodHandle bind(Object object) {
                        try { held = this; throw new IllegalStateException(); } catch (IllegalStateException e) { }
                        return ffm.bindTo(object);
                    }
                }
                public static void bindAll(Object object, int count) throws ReflectiveOperationException {
                    new Fresh().bind(object);
                    new ByConstructor().bind(object);
                    new ByHelper().bind(object);
                    new BySuper().bind(object);
                    new ByLambda().bind(object);
                    new ByAbsent().bind(object);
                    new ByGreeting().bind(object);
                    new ByBind().bind(object);
                    new ByLoop().bind(object);
                    new Finalized().bind(object);
                    new Reflected().bind(object);
                    new Extending().bind(object);
                    new BySwitch().bind(object, count);
                    new ByHandler().bind(object);
                    final Kept kept = new Kept();
                    held = kept;
                    kept.bind(object);
                    final Repeated repeated = new Repeated();
                    for (int i = 0; i < count; i++) { repeated.bind(object); }
                    Reflected.class.getDeclaredMethod("bind", Object.class).invoke(new Reflected(), object);
                }
            }
            """;

    /** The shape of LWJGL's body for Java 25. */
    private static final String FOREIGN_UPCALLS = """
            package org.lwjgl.system;
            import java.lang.foreign.Arena;
            import java.lang.foreign.Linker;
            import java.lang.foreign.ValueLayout;
            import java.lang.invoke.MethodHandle;
            import java.lang.invoke.MethodHandles;
            import java.lang.invoke.MethodType;
            public final class Upcalls {
                private static MethodHandle wrap;
                private static MethodHandle other;
                static {
                    try {
                        wrap = MethodHandles.lookup().findStatic(
                                Upcalls.class, "wrapException", MethodType.methodType(void.class, Throwable.class));
                        other = MethodHandles.lookup().findStatic(
                                Upcalls.class, "wrapOther", MethodType.methodType(void.class, Throwable.class));
                    } catch (ReflectiveOperationException e) {
                        throw new ExceptionInInitializerError(e);
                    }
                }
                static void wrapException(Throwable thrown) { thrown.getMessage(); }
                static void wrapOther(Throwable thrown) { thrown.toString(); }
                static MethodHandle wrapException(int kind) {
                    return (MethodHandle) java.util.Optional.of(wrap).orElse(other);
                }
                static MethodHandle binder(Class<?> type) { return null; }
                public static long upcallCreate(Class<?> type, Object instance) {
                    MethodHandle handle = binder(type).bindTo(instance);
                    if (type != null) {
                        handle = handle.bindTo(Arena.global().allocate(ValueLayout.JAVA_LONG));
                    }
                    if (type != null) {
                        handle = MethodHandles.catchException(handle, Throwable.class, wrapException(1));
                    }
                    return Linker.nativeLinker().upcallStub(handle, null, Arena.global()).address();
                }
            }
            """;

    @TempDir
    Path root;

    /** The further entry methods {@link #run} names in the profile. */
    private String runEntries = "";

    @Test
    void theCopyHoldsTheHighestVersionNotAboveTheRelease() throws IOException {
        final Path jar = this.multiRelease();

        assertThat(this.read(MultiReleaseJars.view(jar, 25, this.root.resolve("25"))))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "META-INF/MANIFEST.MF", MULTI_RELEASE,
                        "META-INF/services/p.S", "root service",
                        "p/Kept.class", "root kept",
                        "p/Replaced.class", "25 replaced",
                        "p/New.class", "9 new"));
        assertThat(this.read(MultiReleaseJars.view(jar, 24, this.root.resolve("24"))))
                .as("a version above the release is not read")
                .containsEntry("p/Replaced.class", "9 replaced")
                .containsEntry("p/New.class", "9 new");
        assertThat(this.read(MultiReleaseJars.view(jar, 27, this.root.resolve("27"))))
                .containsEntry("p/Replaced.class", "27 replaced");
        assertThat(this.read(MultiReleaseJars.view(jar, 8, this.root.resolve("8"))))
                .as("Java 8 knows no versions")
                .containsEntry("p/Replaced.class", "root replaced")
                .doesNotContainKey("p/New.class");
    }

    @Test
    void theCopyOfAJarIsAlwaysTheSameBytes() throws IOException {
        final Path jar = this.multiRelease();
        final byte[] first = Files.readAllBytes(MultiReleaseJars.view(jar, 25, this.root.resolve("a")));
        final List<Map.Entry<String, String>> reversed =
                new ArrayList<>(this.multiReleaseEntries().entrySet());
        final Map<String, String> entries = new LinkedHashMap<>();
        reversed.reversed().forEach(entry -> entries.put(entry.getKey(), entry.getValue()));
        final Path other = this.jar("other.jar", entries);

        assertThat(Files.readAllBytes(MultiReleaseJars.view(other, 25, this.root.resolve("b"))))
                .isEqualTo(first);
    }

    @Test
    void aJarThatIsNoMultiReleaseJarIsUsedAsItIs() throws IOException {
        final Path plain = this.jar("plain.jar", Map.of("p/A.class", "a"));
        final Path declined = this.jar(
                "declined.jar",
                Map.of(
                        "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMulti-Release: false\r\n\r\n",
                        "p/A.class", "a",
                        "META-INF/versions/9/p/A.class", "ignored by the virtual machine"));

        assertThat(MultiReleaseJars.views(List.of(plain, declined), 25, this.root.resolve("work")))
                .containsExactly(plain, declined);
        assertThat(this.root.resolve("work")).doesNotExist();
    }

    @Test
    void twoJarsOfOneNameKeepTheirOwnCopies() throws IOException {
        final Path first = this.multiRelease();
        final Map<String, String> entries = this.multiReleaseEntries();
        entries.put("p/Kept.class", "another kept");
        final Path second = this.jar("other/" + first.getFileName(), entries);

        final List<Path> views = MultiReleaseJars.views(List.of(first, second), 25, this.root.resolve("work"));

        assertThat(this.read(views.get(0))).containsEntry("p/Kept.class", "root kept");
        assertThat(this.read(views.get(1))).containsEntry("p/Kept.class", "another kept");
    }

    @Test
    void refusesAJarTheJdkReadsOtherwiseThanItsManifestSays() throws IOException {
        final Path jar = this.jar(
                "odd.jar",
                Map.of(
                        "META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\r\nMulti-Release:  true\r\n\r\n",
                        "p/A.class",
                        "a"));

        assertThatThrownBy(() -> MultiReleaseJars.view(jar, 25, this.root.resolve("copy")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("odd.jar");
    }

    @Test
    void theRunAnalysesTheBodiesTheClientsJavaLoads() throws IOException {
        final Path lib = this.compiled("lib", "lib/Lib.java", """
                package lib;
                public final class Lib { public static void call(Runnable action) { } }
                """, List.of());
        final Path versioned = this.compiled("versioned", "lib/Lib.java", """
                package lib;
                public final class Lib { public static void call(Runnable action) { action.run(); } }
                """, List.of());
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                public final class Main implements Runnable {
                    @Override public void run() { ran(); }
                    static void ran() { }
                    public static void main(String[] args) { lib.Lib.call(new Main()); }
                }
                """, List.of(lib));
        final Path library = this.classJar("lib.jar", Map.of("", lib, "META-INF/versions/9/", versioned));

        assertThat(this.run(this.classJar("client.jar", Map.of("", main)), library))
                .as("only the body of versions/9 calls the client back")
                .contains("fixture/Main#run()V", "fixture/Main#ran()V");
    }

    @Test
    void theRunReadsAMultiReleaseClientThroughItsVersionsToo() throws IOException {
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                public final class Main {
                    static void ran() { }
                    public static void main(String[] args) { }
                }
                """, List.of());
        final Path versioned = this.compiled("versioned", "fixture/Main.java", """
                package fixture;
                public final class Main {
                    static void ran() { }
                    public static void main(String[] args) { ran(); }
                }
                """, List.of());

        assertThat(this.run(
                        this.classJar("client.jar", Map.of("", main, "META-INF/versions/9/", versioned)),
                        this.jar("lib.jar", Map.of("p/a.txt", "a"))))
                .contains("fixture/Main#ran()V");
    }

    @Test
    void theEntriesOfACopyAreInTheOrderOfTheirNames() throws IOException {
        final List<String> names = new ArrayList<>();
        try (ZipFile zip = new ZipFile(MultiReleaseJars.view(this.multiRelease(), 25, this.root.resolve("copy"))
                .toFile())) {
            zip.stream().forEach(entry -> names.add(entry.getName()));
        }

        assertThat(names)
                .containsExactly(
                        "META-INF/MANIFEST.MF",
                        "META-INF/services/p.S",
                        "p/Kept.class",
                        "p/New.class",
                        "p/Replaced.class");
    }

    @Test
    void aFailedWriteLeavesNoCopyAndACopyReplacesAnOlderOne() throws IOException {
        final Path directory = this.root.resolve("copy");
        final Path jar = this.multiRelease();
        final Path copy = MultiReleaseJars.view(jar, 8, directory);
        final byte[] old = Files.readAllBytes(copy);
        final Path pending = Files.createDirectory(directory.resolve("multi.jar.pending"));

        assertThatThrownBy(() -> MultiReleaseJars.view(jar, 25, directory)).isInstanceOf(IOException.class);
        assertThat(Files.readAllBytes(copy))
                .as("the copy is untouched until the new one is whole")
                .isEqualTo(old);

        Files.delete(pending);
        assertThat(this.read(MultiReleaseJars.view(jar, 25, directory)))
                .containsEntry("p/Replaced.class", "25 replaced");
        assertThat(pending).doesNotExist();
    }

    @Test
    void theCallbackIsEnteredInTheRootAndInTheVersionForJava25() throws IOException {
        final Path rootView = this.upcalls("root", """
                package org.lwjgl.system;
                public final class Upcalls {
                    public static long upcallCreate(Class<?> type, Object instance) {
                        return org.lwjgl.system.jni.JNINativeInterface.NewGlobalRef(instance);
                    }
                }
                """);
        final Path versioned = this.upcalls("versioned", FOREIGN_UPCALLS);
        final Path client = this.classJar("client.jar", Map.of("", this.callbackClient(rootView)));

        final List<String> rootNames = this.run(client, this.classJar("root-jar/fixture.jar", Map.of("", rootView)));
        assertThat(this.callees(UPCALL_CREATE))
                .as("the edge at the registering call of the root's body")
                .contains("fixture/EventI#callback(JJ)V");
        final List<String> foreign = this.run(
                client,
                this.classJar("both-jar/fixture.jar", Map.of("", rootView, "META-INF/versions/25/", versioned)));
        assertThat(this.callees(UPCALL_CREATE))
                .as("the edges at the calls of versions/25")
                .contains(
                        "fixture/EventI#callback(JJ)V",
                        "fixture/Main#invoke(J)V",
                        "org/lwjgl/system/Upcalls#wrapException(Ljava/lang/Throwable;)V",
                        "org/lwjgl/system/Upcalls#wrapOther(Ljava/lang/Throwable;)V");

        for (final List<String> names : List.of(rootNames, foreign)) {
            assertThat(names)
                    .as("the callback, and the lambda through the default callback of its interface")
                    .contains("fixture/Main#invoke(J)V", "fixture/Main#ran()V", "fixture/Main#lambdaRan()V");
        }
        assertThat(foreign)
                .as("a handle of unknown target may run a concrete or a private method too")
                .contains("fixture/Main#namedRan()V", "fixture/Main#hiddenRan()V");
        assertThat(foreign)
                .as("the body of versions/25, and both handlers with what a method reached before or after it throws")
                .contains(
                        "fixture/Main$Failure#getMessage()Ljava/lang/String;",
                        "fixture/Main$Failure#toString()Ljava/lang/String;",
                        "fixture/Main$Early#getMessage()Ljava/lang/String;")
                .doesNotContain("org/lwjgl/system/jni/JNINativeInterface#NewGlobalRef(Ljava/lang/Object;)J");
        assertThat(rootNames).doesNotContain("fixture/Main$Failure#getMessage()Ljava/lang/String;");
    }

    @Test
    void refusesAnUpcallItsReadingDoesNotCover(@TempDir(cleanup = CleanupMode.NEVER) final Path refused)
            throws IOException {
        // The analysis keeps the log of a run that fails open.
        int number = 0;
        for (final String[] body : List.of(
                row(
                        "java.lang.foreign.Linker.nativeLinker().upcallStub((java.lang.invoke.MethodHandle) instance, null, null)",
                        "a handle that is a parameter"),
                row(
                        "java.lang.foreign.Linker.nativeLinker().upcallStub(java.lang.invoke.MethodHandles.dropArguments("
                                + "Other.handle(), 0, int.class).bindTo(instance), null, null)",
                        "dropArguments"),
                row(
                        "java.lang.foreign.Linker.nativeLinker().upcallStub(java.lang.invoke.MethodHandles.catchException("
                                + "Other.handle().bindTo(instance), Throwable.class, (java.lang.invoke.MethodHandle) instance), null, null)",
                        "an exception handler that is a parameter"),
                row(
                        "java.lang.foreign.Linker.nativeLinker().upcallStub(Other.handle(), null, null)",
                        "no object bound to"),
                row(
                        STUB
                                + "java.util.function.Function<Object, Object> f = Other.handle()::bindTo; f.apply(instance)",
                        "of bindTo"),
                row(STUB + "Object lookup = find(instance)", "calls Lookup#bind"),
                row(
                        "java.lang.foreign.Linker.nativeLinker().upcallStub("
                                + "Other.handle().bindTo(java.lang.foreign.MemorySegment.NULL), null, null)",
                        "no object bound to"),
                row(
                        "java.lang.foreign.Linker.nativeLinker().upcallStub(java.lang.invoke.MethodHandles.insertArguments("
                                + "Other.handle(), 0, java.lang.foreign.MemorySegment.NULL), null, null)",
                        "no object bound to"),
                row(STUB, "no bind row of org/lwjgl/system/Upcalls$Other#extra(", "handle().bindTo(instance)"),
                row(
                        STUB,
                        "no lookup row of org/lwjgl/system/Upcalls$Other#extra(",
                        "java.lang.invoke.MethodHandles.lookup().findStatic(instance.getClass(), \"wrap\", null)"),
                row(
                        STUB,
                        "no lookup row of org/lwjgl/system/Upcalls$Other#extra(",
                        "java.lang.invoke.MethodHandles.lookup().findStatic(Upcalls.class, instance.toString(), null)"),
                row(
                        STUB,
                        "no lookup row of org/lwjgl/system/Upcalls$Other#extra(",
                        "java.lang.invoke.MethodHandles.lookup().unreflect(null)"),
                row(
                        STUB,
                        "no lookup row of org/lwjgl/system/Upcalls$Other#extra(",
                        "java.lang.invoke.MethodHandles.lookup().findConstructor(Upcalls.class, null)"),
                row(CAUGHT + "field = Other.handle()", "void store("),
                row(CAUGHT + "field = open", "Upcalls: java.lang.invoke.MethodHandle open>"),
                row(CAUGHT + "field = (java.lang.invoke.MethodHandle) instance", "void store("))) {
            final String name = "refused" + number++;
            final Path library = this.upcalls(name, """
                    package org.lwjgl.system;
                    public final class Upcalls {
                        private static java.lang.invoke.MethodHandle field;
                        static java.lang.invoke.MethodHandle open;
                        static final class Other {
                            static java.lang.invoke.MethodHandle handle() { return null; }
                            static void extra(Object instance) throws ReflectiveOperationException {
                                %s;
                            }
                        }
                        private static void store(Object instance) {
                            %s;
                        }
                        static Object find(Object instance) {
                            %s
                            return null;
                        }
                        static void wrap(Throwable thrown) { }
                        static void lookedUp() throws ReflectiveOperationException {
                            field = java.lang.invoke.MethodHandles.lookup().findStatic(Upcalls.class, "wrap", null);
                        }
                        public static long upcallCreate(Class<?> type, Object instance) {
                            %s;
                            return 1L;
                        }
                    }
                    """.formatted(
                            body.length > 2 ? body[2] : "",
                            body[0].startsWith(CAUGHT) ? body[0].substring(CAUGHT.length()) : "",
                            body[0].contains("find(")
                                    ? "try { return java.lang.invoke.MethodHandles.lookup().bind(instance, null, null); }"
                                            + " catch (ReflectiveOperationException e) { }"
                                    : "",
                            body[0].startsWith(CAUGHT) ? CAUGHT : body[0]));
            final Path client = this.classJar(name + "-client.jar", Map.of("", this.callbackClient(library)));

            assertThatThrownBy(() -> this.run(refused, client, this.classJar(name + ".jar", Map.of("", library))))
                    .hasStackTraceContaining(body[1]);
        }
        final Path covered = this.upcalls("covered", FOREIGN_UPCALLS);
        assertThat(this.run(
                        refused,
                        this.classJar("covered-client.jar", Map.of("", this.callbackClient(covered))),
                        this.classJar("covered-jar/fixture.jar", Map.of("", covered))))
                .as("a covered use in the same place runs")
                .contains("fixture/Main#invoke(J)V");
    }

    /** The virtual machine runs a lambda's implementation; its interface has no method with a body. */
    @Test
    void aBoundLambdaRunsItsImplementation() throws IOException {
        final Path library = this.upcalls("lambdas", FOREIGN_UPCALLS);
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                interface Plain { void run(long event); }
                class Value { void used() { Main.late(); } }
                final class Late extends Value { @Override void used() { } }
                class Base { void named(long event) { } }
                final class Derived extends Base { @Override void named(long event) { } }
                public final class Main {
                    static void bind(Plain plain) { org.lwjgl.system.Upcalls.upcallCreate(Plain.class, plain); }
                    static Plain with(Value value) { return event -> value.used(); }
                    static void late() { bind(with(new Late())); }
                    static void staticRan() { }
                    void receiverRan() { }
                    void captured() { bind(event -> this.receiverRan()); }
                    void both(Value value) { bind(event -> { this.receiverRan(); value.used(); }); }
                    static final class Other extends Value { @Override void used() { } }
                    static void throughLambda(Plain inner) { bind(inner::run); }
                    static void innerRan() { }
                    static void never() { }
                    public static void main(String[] args) {
                        bind(event -> staticRan());
                        new Main().captured();
                        bind(with(new Value()));
                        new Main().both(new Other());
                        final Base base = new Derived();
                        bind(base::named);
                        throughLambda(event -> innerRan());
                        final Plain unbound = event -> never();
                    }
                }
                """, List.of(library));

        final Path client = this.classJar("client.jar", Map.of("", main));
        final Path jar = this.classJar("lambdas-jar/fixture.jar", Map.of("", library));
        final List<String> names = this.run(this.root, client, jar, OPTIONS.replace("cs:ci", "cs:1-call"));
        assertThat(this.run(this.root.resolve("client-options"), client, jar, CLIENT_OPTIONS))
                .as("the methods under the client's contexts")
                .isEqualTo(names);

        assertThat(names)
                .as("a static lambda, one with a receiver, captured values, and those of a context reached later")
                .contains(
                        "fixture/Main#staticRan()V",
                        "fixture/Main#receiverRan()V",
                        "fixture/Value#used()V",
                        "fixture/Main$Other#used()V",
                        "fixture/Late#used()V")
                .as("a method reference of a captured receiver is dispatched")
                .contains("fixture/Derived#named(J)V")
                .as("a method reference of a captured lambda runs that lambda")
                .contains("fixture/Main#innerRan()V")
                .doesNotContain("fixture/Main#never()V", "fixture/Base#named(J)V");
    }

    @Test
    void aBoundConstructorReferenceMakesAnObject() throws IOException {
        final Path library = this.upcalls("constructor", FOREIGN_UPCALLS);
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                interface Maker { Made make(); }
                class Value { void used() { Main.used(); } }
                class Made {
                    static { Main.initialized(); }
                    Made(Value value) { value.used(); this.made(); }
                    void made() { }
                }
                public final class Main {
                    static void used() { }
                    static void initialized() { }
                    final class Inner extends Made { Inner() { super(new Value()); innerMade(); } }
                    static void innerMade() { }
                    void inner() { bind(Inner::new); }
                    static final class Plain extends Made {
                        static { plainInitialized(); }
                        Plain() { super(new Value()); this.plain(); }
                        void plain() { }
                    }
                    static void plainInitialized() { }
                    static void bind(Maker maker) { org.lwjgl.system.Upcalls.upcallCreate(Maker.class, maker); }
                    public static void main(String[] args) { new Main().inner(); bind(Plain::new); }
                }
                """, List.of(library));

        assertThat(this.run(
                        this.classJar("client.jar", Map.of("", main)),
                        this.classJar("constructor-jar/fixture.jar", Map.of("", library))))
                .contains(
                        "fixture/Main#innerMade()V",
                        "fixture/Main$Plain#<init>()V",
                        "fixture/Main$Plain#plain()V",
                        "fixture/Main#plainInitialized()V",
                        "fixture/Made#made()V",
                        "fixture/Main#initialized()V",
                        "fixture/Value#used()V",
                        "fixture/Main#used()V");
    }

    /** An array has the methods of {@code Object}, and goes into a parameter that takes it. */
    @Test
    void aBoundArrayIsEntered() throws IOException {
        final Path library =
                this.upcalls("array", FOREIGN_UPCALLS.replace("static void wrapOther(Throwable thrown)", """
                static void array(Object[] array) { ((Runnable) array[0]).run(); }
                    static Object found() throws ReflectiveOperationException {
                        return MethodHandles.lookup().findStatic(Upcalls.class, "array", null);
                    }
                    static void wrapOther(Throwable thrown)"""));
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                public final class Main implements Runnable {
                    @Override public void run() { ran(); }
                    static void ran() { }
                    public static void main(String[] args) {
                        org.lwjgl.system.Upcalls.upcallCreate(Main.class, new Main[] {new Main()});
                    }
                }
                """, List.of(library));

        this.run(
                this.classJar("client.jar", Map.of("", main)),
                this.classJar("array-jar/fixture.jar", Map.of("", library)));

        assertThat(this.callees(UPCALL_CREATE)).contains("org/lwjgl/system/Upcalls#array([Ljava/lang/Object;)V");
        assertThat(this.callees("org/lwjgl/system/Upcalls#array([Ljava/lang/Object;)V"))
                .contains("fixture/Main#run()V");
    }

    /** A merged array stands for an array of any reference component: it goes into a parameter of each array type. */
    @Test
    void aBoundMergedArrayIsEntered() throws IOException {
        final Path library =
                this.upcalls("merged", FOREIGN_UPCALLS.replace("static void wrapOther(Throwable thrown)", """
                static void array(Runnable[] array) { array[0].run(); }
                    static void text(String text) { text.trim(); }
                    static Object other() throws ReflectiveOperationException {
                        return MethodHandles.lookup().findStatic(Upcalls.class, "text", null);
                    }
                    static Object found() throws ReflectiveOperationException {
                        return MethodHandles.lookup().findStatic(Upcalls.class, "array", null);
                    }
                    static void wrapOther(Throwable thrown)"""));
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                public final class Main implements Runnable {
                    @Override public void run() { ran(); }
                    static void ran() { }
                    public static void main(String[] args) {
                        Object[] made = (Object[]) java.lang.reflect.Array.newInstance(Main.class, 1);
                        made[0] = new Main();
                        org.lwjgl.system.Upcalls.upcallCreate(Main.class, made);
                    }
                }
                """, List.of(library));

        this.run(
                this.root,
                this.classJar("client.jar", Map.of("", main)),
                this.classJar("merged-jar/fixture.jar", Map.of("", library)),
                "reflective-array-merge:0;" + CLIENT_OPTIONS);

        assertThat(this.callees(UPCALL_CREATE))
                .contains("org/lwjgl/system/Upcalls#array([Ljava/lang/Runnable;)V")
                .as("no array is a String")
                .doesNotContain("org/lwjgl/system/Upcalls#text(Ljava/lang/String;)V");
        assertThat(this.callees("org/lwjgl/system/Upcalls#array([Ljava/lang/Runnable;)V"))
                .contains("fixture/Main#run()V");
    }

    /** A lambda's implementation that is not there is found late: the export stays, as a refused one, and no key. */
    @Test
    void aLambdaOfAnUnknownImplementationFailsAfterTheExport(@TempDir(cleanup = CleanupMode.NEVER) final Path refused)
            throws IOException {
        final Path upcalls = this.upcalls("late", FOREIGN_UPCALLS);
        final Path client = this.compiled("late-client", "fixture/Main.java", """
                package fixture;
                public final class Main {
                    interface Plain { void run(long event); }
                    public static void main(String[] args) {
                        org.lwjgl.system.Upcalls.upcallCreate(Plain.class, (Plain) Gone::gone);
                    }
                }
                class Gone { static void gone(long event) { } }
                """, List.of(upcalls));
        this.compiled("late-client", "fixture/Gone.java", "package fixture; class Gone { }", List.of());

        assertThatThrownBy(() -> this.run(
                        refused,
                        this.classJar("late-client.jar", Map.of("", client)),
                        this.classJar("late-jar/fixture.jar", Map.of("", upcalls)),
                        OPTIONS))
                .hasStackTraceContaining("the analysis cannot enter a lambda of an unknown implementation");
        final Path out = refused.resolve("graph");
        assertThat(CallGraphRun.exportOf(out)).doesNotExist();
        assertThat(CallGraphRun.refused(CallGraphRun.exportOf(out))).isNotEmptyDirectory();
        assertThat(out.resolve(CallGraphWriter.PENDING_KEY)).doesNotExist();
        assertThat(out.resolve(CallGraphWriter.KEY)).doesNotExist();
        this.runsToItsEnd(refused, upcalls);
    }

    /** The analysis keeps the log of a failed run open until a run ends: none of a later test's may stay open. */
    private void runsToItsEnd(final Path directory, final Path upcalls) throws IOException {
        assertThat(this.run(
                        directory,
                        this.classJar("end-client.jar", Map.of("", this.callbackClient(upcalls))),
                        this.classJar("end-jar/fixture.jar", Map.of("", upcalls))))
                .contains("fixture/Main#invoke(J)V");
    }

    /** The virtual machine calls a signal's handler and runs a virtual thread: neither is in the analysis. */
    @Test
    void refusesAProgramTheVirtualMachineCallsOtherwise(@TempDir(cleanup = CleanupMode.NEVER) final Path directory)
            throws IOException {
        int number = 0;
        for (final String[] body : List.of(
                row("Thread.startVirtualThread(null)", "names startVirtualThread"),
                row("Thread.ofVirtual()", "names ofVirtual"),
                row(
                        "java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()",
                        "names newVirtualThreadPerTaskExecutor"),
                row("sun.misc.Signal.handle(null, null)", "names sun/misc/Signal"),
                row("System.getProperty(\"jdk.internal.misc.Signal\")", "names jdk.internal.misc.Signal"),
                row("System.getProperty(\"jdk.internal.vm.Continuation\")", "names jdk.internal.vm.Continuation"),
                row("System.getProperty(\"java.lang.VirtualThread\")", "names java.lang.VirtualThread"),
                row(
                        "System.getProperty(\"java.util.concurrent.StructuredTaskScope\")",
                        "names java.util.concurrent.StructuredTaskScope"),
                row("System.getProperty(\"jdk/internal/misc/ThreadFlock\")", "names jdk/internal/misc/ThreadFlock"))) {
            final String name = "virtual" + number++;
            final Path classes = this.compiled(name, "fixture/Main.java", """
                    package fixture;
                    public final class Main { public static void main(String[] args) { %s; } }
                    """.formatted(body[0]), List.of());
            final Path empty = this.compiled(name + "-empty", "fixture/Main.java", """
                    package fixture;
                    public final class Main { public static void main(String[] args) { Thread.ofPlatform(); } }
                    """, List.of());
            final Path with = this.classJar(name + ".jar", Map.of("", classes));
            assertThat(VirtualMachineCalls.refusals(
                            List.of(this.classJar(name + "-empty.jar", Map.of("", empty)), with)))
                    .singleElement()
                    .asString()
                    .contains("fixture/Main.class of " + name + ".jar", body[1]);
        }
        assertThatThrownBy(() -> this.run(
                        directory, this.root.resolve("virtual0-empty.jar"), this.root.resolve("virtual0.jar"), OPTIONS))
                .hasStackTraceContaining("names startVirtualThread");
        assertThatThrownBy(() -> this.run(
                        directory, this.root.resolve("virtual1.jar"), this.root.resolve("virtual1-empty.jar"), OPTIONS))
                .hasStackTraceContaining("names ofVirtual");
        this.runsToItsEnd(directory, this.upcalls("end", FOREIGN_UPCALLS));
    }

    /**
     * A bind row whose last column names the leading type of a {@code bindTo} call: that call binds only instances of the
     * type, so a callback object and a callback lambda are bound, another object and another lambda are not. The rows
     * without the column bind every object (the other tests).
     */
    @Test
    void aListedLeadingTypeBindsItsInstancesOnly() throws IOException {
        final Path library = this.upcalls("listed", FOREIGN_UPCALLS.replace("wrapException(1)", "wrapException(3)"));
        final Path main = this.compiled("main", "fixture/Main.java", LISTED_MAIN, List.of(library));

        assertThat(this.run(
                        this.classJar("client.jar", Map.of("", main)),
                        this.classJar("listed-jar/fixture.jar", Map.of("", library))))
                .contains("fixture/Main#invoke(J)V", "fixture/Main#lambdaRan()V")
                .doesNotContain("fixture/Main#otherRan()V", "fixture/Main$Plain#plain()V");
    }

    /**
     * The client holds a copy of the listed method whose row lists no leading type: which copy the analysis reads does
     * not matter, so no leading type holds, and the other object and the other lambda are bound too.
     */
    @Test
    void aLeadingTypeListedForOneCopyOfAMethodOnlyDoesNotHold() throws IOException {
        final Path library = this.upcalls("listed", FOREIGN_UPCALLS.replace("wrapException(1)", "wrapException(3)"));
        final Path copy = this.upcalls("copy", FOREIGN_UPCALLS.replace("wrapException(1)", "wrapException(3)"));
        this.compiled("copy", "fixture/Main.java", LISTED_MAIN, List.of(copy));

        assertThat(this.run(
                        this.classJar("client.jar", Map.of("", copy)),
                        this.classJar("listed-jar/fixture.jar", Map.of("", library))))
                .contains(
                        "fixture/Main#invoke(J)V",
                        "fixture/Main#lambdaRan()V",
                        "fixture/Main#otherRan()V",
                        "fixture/Main$Plain#plain()V");
    }

    /** A leading type that names a {@code bindTo} call the method does not have refuses the run. */
    @Test
    void refusesALeadingTypeOfACallThatIsNotThere(@TempDir(cleanup = CleanupMode.NEVER) final Path refused)
            throws IOException {
        final Path library = this.upcalls("absent", FOREIGN_UPCALLS.replace("wrapException(1)", "wrapException(4)"));

        assertThatThrownBy(() -> this.run(
                        refused,
                        this.classJar("client.jar", Map.of("", this.callbackClient(library))),
                        this.classJar("absent-jar/fixture.jar", Map.of("", library))))
                .hasStackTraceContaining("names bindTo call 2 of " + UPCALL_CREATE + ", which has 2");
        this.runsToItsEnd(refused, this.upcalls("end", FOREIGN_UPCALLS));
    }

    /** The code of a listed method changes: the row no longer counts, and the run says so before the analysis. */
    @Test
    void refusesAListedMethodWithOtherCode(@TempDir(cleanup = CleanupMode.NEVER) final Path refused)
            throws IOException {
        final Path changed = this.upcalls("changed", FOREIGN_UPCALLS.replace("wrapException(1)", "wrapException(2)"));
        final Path covered = this.upcalls("covered", FOREIGN_UPCALLS);
        final Path client = this.classJar("client.jar", Map.of("", this.callbackClient(covered)));
        final String row = "has no bind row of " + UPCALL_CREATE + " in ";

        assertThatThrownBy(
                        () -> this.run(refused, client, this.classJar("changed-jar/fixture.jar", Map.of("", changed))))
                .hasStackTraceContaining(row + "fixture.jar with the code ");
        assertThatThrownBy(() -> this.run(refused, client, this.classJar("other/fixture-2.jar", Map.of("", covered))))
                .as("another version of the library")
                .hasStackTraceContaining(row + "fixture-2.jar with the code ");
        assertThat(this.run(refused, client, this.classJar("covered-jar/fixture.jar", Map.of("", covered))))
                .contains("fixture/Main#invoke(J)V");
    }

    /** A stub of a static method of its own class runs every method of the name, as the lookup's type is not read. */
    @Test
    void aStubOfAnOwnStaticMethodWithoutObjectsRunsIt() throws IOException {
        final Path library = this.upcalls("direct", direct("Upcalls.class, \"allocate\"", "handle"));

        this.run(
                this.classJar("client.jar", Map.of("", this.callbackClient(library))),
                this.classJar("direct-jar/fixture.jar", Map.of("", library)));

        assertThat(this.callees(UPCALL_CREATE))
                .contains(
                        "org/lwjgl/system/Upcalls#allocate(I)J",
                        "org/lwjgl/system/Upcalls#allocate(J)J",
                        "org/lwjgl/system/Base#allocate(S)J")
                .doesNotContain("org/lwjgl/system/Upcalls#other(I)J");
        assertThat(this.callees("org/lwjgl/system/Upcalls#allocate(I)J"))
                .contains("org/lwjgl/system/Upcalls#allocated()V");
    }

    /** Where an object a stub gets comes from is not followed, nor another class or a name the code does not hold. */
    @Test
    void refusesAStubWithoutAnObjectItsReadingDoesNotCover(@TempDir(cleanup = CleanupMode.NEVER) final Path refused)
            throws IOException {
        int number = 0;
        final String own = "Upcalls.class, \"allocate\"";
        final String lookup = ".findStatic(";
        for (final String[] body : List.of(
                row("Upcalls.class, \"withObject\"", "handle", lookup),
                row("Upcalls.class, \"overloaded\"", "handle", lookup),
                row("Upcalls.class, \"inherited\"", "handle", lookup),
                row("Upcalls.class, \"withSegment\"", "handle", lookup),
                row("Upcalls.class, \"absent\"", "handle", lookup),
                row("Upcalls.class, \"instance\"", "handle", lookup),
                row("Upcalls.class, instance.toString()", "handle", lookup),
                row("Other.class, \"allocate\"", "handle", lookup),
                row("type, \"allocate\"", "handle", lookup),
                row(own, "handle.bindTo(instance)", lookup),
                row(own, "type == null ? handle : field", "Upcalls: java.lang.invoke.MethodHandle field>"),
                row(
                        own,
                        "java.lang.invoke.MethodHandles.catchException(handle, Throwable.class, field)",
                        "an exception handler on a stub without an object"))) {
            final String name = "direct" + number++;
            final Path library = this.upcalls(name, direct(body[0], body[1]));
            final Path client = this.classJar(name + "-client.jar", Map.of("", this.callbackClient(library)));

            assertThatThrownBy(
                            () -> this.run(refused, client, this.classJar(name + "/fixture.jar", Map.of("", library))))
                    .as(body[0] + " in " + body[1])
                    .hasStackTraceContaining("an upcall of the foreign function API is not covered: ")
                    .hasStackTraceContaining(body[2])
                    .hasStackTraceContaining(
                            " in <org.lwjgl.system.Upcalls: long upcallCreate(java.lang.Class,java.lang.Object)>");
        }
        final Path virtual =
                this.upcalls("virtual", direct(own, "handle").replace("findStatic(" + own, "findVirtual(" + own));
        final Path virtualClient = this.classJar("virtual-client.jar", Map.of("", this.callbackClient(virtual)));
        assertThatThrownBy(() ->
                        this.run(refused, virtualClient, this.classJar("virtual/fixture.jar", Map.of("", virtual))))
                .as("the lookup of an instance method")
                .hasStackTraceContaining(".findVirtual(");
        final Path absent = this.upcalls("absent", direct(own, "handle"));
        final Path absentClient = this.classJar("absent-client.jar", Map.of("", this.callbackClient(absent)));
        Files.delete(absent.resolve("org/lwjgl/system/Base.class"));
        assertThatThrownBy(
                        () -> this.run(refused, absentClient, this.classJar("absent/fixture.jar", Map.of("", absent))))
                .as("a superclass the jars do not hold")
                .hasStackTraceContaining("an upcall of the foreign function API is not covered: ")
                .hasStackTraceContaining(lookup);
        final Path covered = this.upcalls("covered", direct(own, "handle"));
        assertThat(this.run(
                        refused,
                        this.classJar("covered-client.jar", Map.of("", this.callbackClient(covered))),
                        this.classJar("covered-jar/fixture.jar", Map.of("", covered))))
                .as("a covered stub in the same place runs")
                .contains("fixture/Main#main([Ljava/lang/String;)V");
    }

    /** One case of a table of refused programs: its parts, read by position. */
    private static String[] row(final String... parts) {
        return parts;
    }

    /** A stub made of {@code stub}, where {@code handle} is what a lookup with the two arguments finds. */
    private static String direct(final String lookup, final String stub) {
        return """
                package org.lwjgl.system;
                class Base {
                    static long allocate(short size) { return 1L; }
                    static long inherited(Object object) { return 1L; }
                }
                public final class Upcalls extends Base {
                    private static java.lang.invoke.MethodHandle field;
                    static void wrap(Throwable thrown) { }
                    static void lookedUp() throws ReflectiveOperationException {
                        field = java.lang.invoke.MethodHandles.lookup().findStatic(Upcalls.class, "wrap", null);
                    }
                    static final class Other { static long allocate(int size) { return 2L; } }
                    static long allocate(int size) { allocated(); return 1L; }
                    static long allocate(long size) { return 1L; }
                    static long inherited(int size) { return 1L; }
                    static void allocated() { }
                    static long other(int size) { return 1L; }
                    static long withObject(Object object) { return 1L; }
                    static long withSegment(java.lang.foreign.MemorySegment segment) { return 1L; }
                    static long overloaded(int size) { return 1L; }
                    static long overloaded(Object object) { return 1L; }
                    long instance(int size) { return 1L; }
                    public static long upcallCreate(Class<?> type, Object instance) {
                        java.lang.invoke.MethodHandle handle = null;
                        try {
                            handle = java.lang.invoke.MethodHandles.lookup().findStatic(%s, null);
                        } catch (ReflectiveOperationException e) {
                            return 0L;
                        }
                        java.lang.foreign.Linker.nativeLinker().upcallStub(%s, null, null);
                        return 1L;
                    }
                }
                """.formatted(lookup, stub);
    }

    /** What refuses a stub whose method has one string concatenation with a text. */
    private List<String> refusals(final String text) throws IOException {
        final Path classes = this.upcalls(
                "text" + text,
                FOREIGN_UPCALLS.replace(
                        "MethodHandle handle = binder(type)",
                        "String.valueOf(type + \"" + text + "\");\n            MethodHandle handle = binder(type)"));
        final List<String> refusals = ForeignUpcalls.of(
                        List.of(),
                        List.of(this.classJar("text" + text + "-jar/fixture.jar", Map.of("", classes))),
                        World.get().getClassHierarchy())
                .refusals();
        assertThat(refusals).anyMatch(refusal -> refusal.contains("no bind row of " + UPCALL_CREATE));
        return refusals;
    }

    /** A listed method that has no use any more is reported: the list would otherwise only grow. */
    @Test
    void reportsTheRowsTheAnalysedJarsDoNotNeed() throws IOException {
        final Path inserted = this.upcalls(
                "unused",
                FOREIGN_UPCALLS.replace(
                        "binder(type).bindTo(instance)", "MethodHandles.insertArguments(binder(type), 0, instance)"));
        this.run(
                this.classJar("client.jar", Map.of("", this.callbackClient(inserted))),
                this.classJar("unused-jar/fixture.jar", Map.of("", inserted)));

        final ForeignUpcalls.Program program = ForeignUpcalls.of(
                List.of(this.root.resolve("client.jar")),
                List.of(this.root.resolve("unused-jar/fixture.jar")),
                World.get().getClassHierarchy());
        assertThat(program.refusals()).isEmpty();
        assertThat(program.unused())
                .as("the row of the fixture's other body")
                .anyMatch(row -> row.contains("library=fixture.jar") && row.contains(UPCALL_CREATE))
                .as("no client row of another release (the main list's rows name 26.x clients)")
                .noneMatch(row -> row.contains("DebugMemoryUntracker"))
                .as("no row of a jar that is not analysed")
                .allMatch(row -> row.contains("library=fixture.jar") || row.contains("library=client"))
                .as("not the client's own row of a method that has a use with other code")
                .noneMatch(row -> row.contains("library=client") && row.contains(UPCALL_CREATE))
                .as("not the row of the code that is there")
                .noneMatch(row -> row.contains(INSERTED));
        assertThat(this.refusals("x")).as("a constant of an invokedynamic").isNotEqualTo(this.refusals("y"));
        assertThat(ForeignUpcalls.of(
                                List.of(this.root.resolve("client.jar")),
                                List.of(),
                                World.get().getClassHierarchy())
                        .unused())
                .as("a client without a stub needs no row and reports none")
                .isEmpty();
    }

    /** A handle's static target gets the bound object in a parameter that takes it. */
    @Test
    void aStaticTargetOfAHandleIsEntered() throws IOException {
        final Path target = this.compiled("statics", "org/lwjgl/system/Target.java", """
                package org.lwjgl.system;
                public class Target {
                    static void found(Object object) { ((Runnable) object).run(); }
                    static void second(String text, Object object) { }
                    static void unrelated(Target target) { }
                    static void named(Object object) { }
                    static void argument(Object object) { }
                    static void indy(Object object) { }
                    static void never(Object object) { }
                    static final class Sub extends Target { }
                    static void look() throws ReflectiveOperationException {
                        final var lookup = java.lang.invoke.MethodHandles.lookup();
                        lookup.findStatic(Sub.class, "found", null);
                        lookup.findStatic(Target.class, "second", null);
                        lookup.findStatic(Target.class, "unrelated", null);
                    }
                }
                """, List.of());
        Files.write(target.resolve("org/lwjgl/system/Held.class"), held());
        this.upcalls("statics", FOREIGN_UPCALLS);
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                public final class Main implements Runnable {
                    @Override public void run() { ran(); }
                    static void ran() { }
                    static final Class<?>[] PRESENT = {org.lwjgl.system.Target.class};
                    public static void main(String[] args) {
                        org.lwjgl.system.Upcalls.upcallCreate(Main.class, new Main());
                    }
                }
                """, List.of(target));

        this.run(
                this.classJar("client.jar", Map.of("", main)),
                this.classJar("statics-jar/fixture.jar", Map.of("", target)));

        assertThat(this.callees(UPCALL_CREATE))
                .contains(
                        "org/lwjgl/system/Target#found(Ljava/lang/Object;)V",
                        "org/lwjgl/system/Target#second(Ljava/lang/String;Ljava/lang/Object;)V",
                        "org/lwjgl/system/Target#named(Ljava/lang/Object;)V",
                        "org/lwjgl/system/Target#argument(Ljava/lang/Object;)V",
                        "org/lwjgl/system/Target#indy(Ljava/lang/Object;)V")
                .doesNotContain(
                        "org/lwjgl/system/Target#unrelated(Lorg/lwjgl/system/Target;)V",
                        "org/lwjgl/system/Target#never(Ljava/lang/Object;)V");
        assertThat(this.callees("org/lwjgl/system/Target#found(Ljava/lang/Object;)V"))
                .as("the object reaches the parameter")
                .contains("fixture/Main#run()V");
    }

    /** A class with method handles as a constant, as an argument of a dynamic constant and of a dynamic call. */
    private static byte[] held() {
        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "org/lwjgl/system/Held", null, "java/lang/Object", null);
        final MethodVisitor code = writer.visitMethod(Opcodes.ACC_STATIC, "hold", "()V", null, null);
        final String lookup = "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;";
        code.visitCode();
        code.visitLdcInsn(target("named"));
        code.visitInsn(Opcodes.POP);
        code.visitLdcInsn(new ConstantDynamic(
                "constant",
                "Ljava/lang/Object;",
                new Handle(
                        Opcodes.H_INVOKESTATIC,
                        "java/lang/invoke/ConstantBootstraps",
                        "invoke",
                        lookup
                                + "Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;[Ljava/lang/Object;)Ljava/lang/Object;",
                        false),
                target("argument")));
        code.visitInsn(Opcodes.POP);
        code.visitInvokeDynamicInsn(
                "call",
                "()V",
                new Handle(
                        Opcodes.H_INVOKESTATIC,
                        "org/lwjgl/system/Held",
                        "bootstrap",
                        lookup
                                + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;)Ljava/lang/invoke/CallSite;",
                        false),
                target("indy"));
        code.visitInsn(Opcodes.RETURN);
        code.visitMaxs(0, 0);
        code.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static Handle target(final String name) {
        return new Handle(Opcodes.H_INVOKESTATIC, "org/lwjgl/system/Target", name, "(Ljava/lang/Object;)V", false);
    }

    /** The callees of a method, of the client or a library, in the last graph {@link #run} wrote under the root. */
    private Collection<String> callees(final String method) throws IOException {
        final Path out = this.root.resolve("graph");
        final List<String> key = Files.readAllLines(out.resolve(CallGraphWriter.PENDING_KEY), StandardCharsets.UTF_8);
        return SolvedExports.callees(SolvedExports.assertReadsBack(out, key), method);
    }

    /**
     * A final field written once by its constructor with a downcall handle may still be written by {@code Field#set}
     * after {@code setAccessible(true)} or by {@code Unsafe}: once the analysis sees such a write that may target the
     * field, the handle read from it binds any object again. A field no other way writes stays narrowed.
     */
    @Test
    void aReflectiveOrUnsafeWriteOfTheFinalFieldEndsItsNarrowing() throws IOException {
        final Path library = this.upcalls("written", FOREIGN_UPCALLS);
        this.compiled("written", "org/lwjgl/system/Written.java", """
                package org.lwjgl.system;
                import java.lang.foreign.FunctionDescriptor;
                import java.lang.foreign.Linker;
                import java.lang.invoke.MethodHandle;
                import java.lang.reflect.Field;
                public final class Written {
                    public static final class Reflected {
                        private final MethodHandle ffm;
                        public Reflected() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                        public MethodHandle bind(Object object) { return ffm.bindTo(object); }
                        public void overwrite(MethodHandle handle) throws ReflectiveOperationException {
                            final Field field = Reflected.class.getDeclaredField("ffm");
                            field.setAccessible(true);
                            field.set(this, handle);
                        }
                    }
                    public static final class Unsafed {
                        private static final sun.misc.Unsafe UNSAFE = sun.misc.Unsafe.getUnsafe();
                        private final MethodHandle ffm;
                        public Unsafed() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                        public MethodHandle bind(Object object) { return ffm.bindTo(object); }
                        public void overwrite(MethodHandle handle) throws ReflectiveOperationException {
                            final long offset = UNSAFE.objectFieldOffset(Unsafed.class.getDeclaredField("ffm"));
                            UNSAFE.putObject(this, offset, handle);
                        }
                    }
                    public static final class Untouched {
                        private final MethodHandle ffm;
                        public Untouched() { ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                        public MethodHandle bind(Object object) { return ffm.bindTo(object); }
                    }
                }
                """, List.of(library));
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                public final class Main {
                    static final class Dropped implements Runnable { @Override public void run() { droppedRan(); } }
                    static void droppedRan() { }
                    static Object held;
                    static <T> T share(T object) { held = object; return object; }
                    public static void main(String[] args) throws ReflectiveOperationException {
                        final org.lwjgl.system.Written.Reflected reflected = new org.lwjgl.system.Written.Reflected();
                        reflected.bind(new Dropped());
                        reflected.overwrite(null);
                        final org.lwjgl.system.Written.Unsafed unsafed = new org.lwjgl.system.Written.Unsafed();
                        unsafed.bind(new Dropped());
                        unsafed.overwrite(null);
                        share(new org.lwjgl.system.Written.Untouched()).bind(new Dropped());
                    }
                }
                """, List.of(library));

        this.runWritten(main, library, "written");

        assertThat(this.callees(
                        "org/lwjgl/system/Written$Reflected#bind(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;"))
                .as("Field#set may write the field")
                .contains("fixture/Main$Dropped#run()V");
        assertThat(this.callees(
                        "org/lwjgl/system/Written$Unsafed#bind(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;"))
                .as("Unsafe#putObject may write the field")
                .contains("fixture/Main$Dropped#run()V");
        assertThat(this.callees(
                        "org/lwjgl/system/Written$Untouched#bind(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;"))
                .as("nothing else writes the field")
                .doesNotContain("fixture/Main$Dropped#run()V");
    }

    /**
     * A {@code findVarHandle} whose name is a variable writes the fields of the names the variable may hold: the field of
     * that name is no longer narrowed, a field of another name still is.
     */
    @Test
    void aWriterNamedByAVariableEndsTheNarrowingOfTheFieldsItMayName() throws IOException {
        final Path library = this.upcalls("named", FOREIGN_UPCALLS);
        this.compiled("named", "org/lwjgl/system/Named.java", """
                package org.lwjgl.system;
                import java.lang.foreign.FunctionDescriptor;
                import java.lang.foreign.Linker;
                import java.lang.invoke.MethodHandle;
                import java.lang.invoke.MethodHandles;
                public final class Named {
                    public static final class Overwritten {
                        private final MethodHandle named;
                        public Overwritten() { named = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                        public MethodHandle bind(Object object) { return named.bindTo(object); }
                        public static Object overwrite(String name) throws ReflectiveOperationException {
                            return MethodHandles.lookup().findVarHandle(Overwritten.class, name, MethodHandle.class);
                        }
                    }
                    public static final class Kept {
                        private final MethodHandle kept;
                        public Kept() { kept = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                        public MethodHandle bind(Object object) { return kept.bindTo(object); }
                    }
                }
                """, List.of(library));
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                public final class Main {
                    static final class Dropped implements Runnable { @Override public void run() { droppedRan(); } }
                    static void droppedRan() { }
                    static Object held;
                    static <T> T share(T object) { held = object; return object; }
                    public static void main(String[] args) throws ReflectiveOperationException {
                        share(new org.lwjgl.system.Named.Overwritten()).bind(new Dropped());
                        org.lwjgl.system.Named.Overwritten.overwrite("named");
                        share(new org.lwjgl.system.Named.Kept()).bind(new Dropped());
                    }
                }
                """, List.of(library));

        this.runWritten(main, library, "named");

        assertThat(this.callees(
                        "org/lwjgl/system/Named$Overwritten#bind(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;"))
                .as("the name variable holds the field's name")
                .contains("fixture/Main$Dropped#run()V");
        assertThat(this.callees("org/lwjgl/system/Named$Kept#bind(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;"))
                .as("no name the variable holds is the field's")
                .doesNotContain("fixture/Main$Dropped#run()V");
    }

    /**
     * A name whose objects reach the name variable only after the writer call is reached (through three calls and a
     * field load, while the lookup is passed straight in) still ends the narrowing of the field of that name, and only
     * of that one.
     */
    @Test
    void aWriterNamedByAVariableEndsTheNarrowingWhenTheNameArrivesLater() throws IOException {
        final Path library = this.upcalls("late", FOREIGN_UPCALLS);
        this.compiled("late", "org/lwjgl/system/Late.java", """
                package org.lwjgl.system;
                import java.lang.foreign.FunctionDescriptor;
                import java.lang.foreign.Linker;
                import java.lang.invoke.MethodHandle;
                import java.lang.invoke.MethodHandles;
                public final class Late {
                    public static final class Overwritten {
                        private final MethodHandle late;
                        public Overwritten() { late = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                        public MethodHandle bind(Object object) { return late.bindTo(object); }
                        public static Object overwrite(MethodHandles.Lookup lookup, Chain chain)
                                throws ReflectiveOperationException {
                            return lookup.findVarHandle(
                                    Overwritten.class, chain.next().next().next().name(), MethodHandle.class);
                        }
                    }
                    public static final class Kept {
                        private final MethodHandle kept;
                        public Kept() { kept = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                        public MethodHandle bind(Object object) { return kept.bindTo(object); }
                    }
                    public static final class Chain {
                        private final Chain next;
                        private final String name;
                        public Chain(Chain next, String name) { this.next = next; this.name = name; }
                        public Chain next() { return next; }
                        public String name() { return name; }
                    }
                }
                """, List.of(library));
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                import org.lwjgl.system.Late;
                public final class Main {
                    static final class Dropped implements Runnable { @Override public void run() { droppedRan(); } }
                    static void droppedRan() { }
                    static Object held;
                    static <T> T share(T object) { held = object; return object; }
                    public static void main(String[] args) throws ReflectiveOperationException {
                        share(new Late.Overwritten()).bind(new Dropped());
                        share(new Late.Kept()).bind(new Dropped());
                        final Late.Chain chain = new Late.Chain(
                                new Late.Chain(new Late.Chain(new Late.Chain(null, "late"), "late"), "late"), "late");
                        Late.Overwritten.overwrite(java.lang.invoke.MethodHandles.lookup(), chain);
                    }
                }
                """, List.of(library));

        this.runWritten(main, library, "late");

        assertThat(this.callees(
                        "org/lwjgl/system/Late$Overwritten#bind(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;"))
                .as("the name that arrives later is the field's")
                .contains("fixture/Main$Dropped#run()V");
        assertThat(this.callees("org/lwjgl/system/Late$Kept#bind(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;"))
                .as("no name that arrives later is the field's")
                .doesNotContain("fixture/Main$Dropped#run()V");
    }

    /** A {@code findSetter} whose name is a string built at run time may write any field: the narrowing ends. */
    @Test
    void aWriterNamedByAStringBuiltAtRunTimeEndsEveryNarrowing() throws IOException {
        final Path library = this.upcalls("built", FOREIGN_UPCALLS);
        this.compiled("built", "org/lwjgl/system/Built.java", """
                package org.lwjgl.system;
                import java.lang.foreign.FunctionDescriptor;
                import java.lang.foreign.Linker;
                import java.lang.invoke.MethodHandle;
                import java.lang.invoke.MethodHandles;
                public final class Built {
                    private final MethodHandle built;
                    public Built() { built = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid()); }
                    public MethodHandle bind(Object object) { return built.bindTo(object); }
                    public static Object overwrite(String name) throws ReflectiveOperationException {
                        return MethodHandles.lookup().findSetter(Built.class, name, MethodHandle.class);
                    }
                }
                """, List.of(library));
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                public final class Main {
                    static final class Dropped implements Runnable { @Override public void run() { droppedRan(); } }
                    static void droppedRan() { }
                    static Object held;
                    static <T> T share(T object) { held = object; return object; }
                    public static void main(String[] args) throws ReflectiveOperationException {
                        share(new org.lwjgl.system.Built()).bind(new Dropped());
                        org.lwjgl.system.Built.overwrite(new String(new char[] {'o', 't', 'h', 'e', 'r'}));
                    }
                }
                """, List.of(library));

        this.runWritten(main, library, "built");

        assertThat(this.callees("org/lwjgl/system/Built#bind(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;"))
                .as("a name the analysis does not know may be the field's")
                .contains("fixture/Main$Dropped#run()V");
    }

    /**
     * A downcall handle a method reads from a final field of an object only that method and the object's constructors
     * have had binds segments only even when the analysis sees a write that may target any field: the writer would need
     * the object. Each other class of the fixture gives the object to somebody, or is called on one somebody has, and is
     * not narrowed.
     */
    @Test
    void anObjectNothingElseHasKeepsItsNarrowingInSpiteOfAWriter() throws IOException {
        final Path library = this.upcalls("confined", FOREIGN_UPCALLS);
        this.compiled("confined", "org/lwjgl/system/Confined.java", CONFINED, List.of(library));
        Files.delete(library.resolve("org/lwjgl/system/Confined$Absent.class"));
        Files.delete(library.resolve("org/lwjgl/system/Confined$Greeting.class"));
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                public final class Main {
                    static final class Dropped implements Runnable { @Override public void run() { droppedRan(); } }
                    static void droppedRan() { }
                    public static void main(String[] args) throws ReflectiveOperationException {
                        org.lwjgl.system.Confined.overwrite(new String(new char[] {'o', 't', 'h', 'e', 'r'}));
                        org.lwjgl.system.Confined.bindAll(new Dropped(), args.length);
                    }
                }
                """, List.of(library));

        this.runWritten(main, library, "confined");

        final String bind = "#bind(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;";
        assertThat(this.callees("org/lwjgl/system/Confined$Fresh" + bind))
                .as("nobody else has the object before the handle is read")
                .doesNotContain("fixture/Main$Dropped#run()V");
        for (final String given : List.of(
                "ByAbsent",
                "ByConstructor",
                "ByGreeting",
                "ByHelper",
                "BySuper",
                "ByLambda",
                "ByBind",
                "ByLoop",
                "ByHandler",
                "Finalized",
                "Kept",
                "Repeated",
                "Reflected",
                "Extended")) {
            assertThat(this.callees("org/lwjgl/system/Confined$" + given + bind))
                    .as("somebody else may have the object: %s", given)
                    .contains("fixture/Main$Dropped#run()V");
        }
        assertThat(this.callees(
                        "org/lwjgl/system/Confined$BySwitch#bind(Ljava/lang/Object;I)Ljava/lang/invoke/MethodHandle;"))
                .as("the default of a switch leads from the object's way out to the read")
                .contains("fixture/Main$Dropped#run()V");

        this.runEntries = "org/lwjgl/system/Confined$Fresh" + bind;
        this.runWritten(main, library, "confined");
        assertThat(this.callees("org/lwjgl/system/Confined$Fresh" + bind))
                .as("an entry method is called on an object from outside")
                .contains("fixture/Main$Dropped#run()V");
    }

    /** Runs the analysis of a client and a fixture library with the reflection and {@code VarHandle} models. */
    private void runWritten(final Path main, final Path library, final String name) throws IOException {
        this.run(
                this.root,
                this.classJar("client.jar", Map.of("", main)),
                this.classJar(name + "-jar/fixture.jar", Map.of("", library)),
                CLIENT_OPTIONS
                        .replace("only-app:true", "only-app:false")
                        .replace(
                                UpcallPlugin.class.getName(),
                                CallGraphEntries.class.getName() + "," + VarHandlePlugin.class.getName() + ","
                                        + UpcallPlugin.class.getName()));
    }

    /**
     * A handle read from a private final field whose single write stores {@code downcallHandle(FunctionDescriptor)}'s
     * result has a leading {@code MemorySegment} parameter, so {@code bindTo} binds memory segments only: another object
     * gets no edge, a segment still does. A field with two writes is not narrowed.
     */
    @Test
    void aDowncallHandleOfAFinalFieldBindsSegmentsOnly() throws IOException {
        final Path library = this.upcalls("down", FOREIGN_UPCALLS);
        this.compiled("down", "org/lwjgl/system/Down.java", """
                package org.lwjgl.system;
                import java.lang.foreign.FunctionDescriptor;
                import java.lang.foreign.Linker;
                import java.lang.foreign.MemorySegment;
                import java.lang.invoke.MethodHandle;
                import java.lang.invoke.MethodHandles;
                public final class Down {
                    private final MethodHandle ffm;
                    private final MethodHandle twice;
                    private final MethodHandle addressed;
                    public Down(boolean first) {
                        ffm = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid());
                        addressed = Linker.nativeLinker().downcallHandle(MemorySegment.NULL, FunctionDescriptor.ofVoid());
                        if (first) {
                            twice = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid());
                        } else {
                            twice = Linker.nativeLinker().downcallHandle(FunctionDescriptor.ofVoid());
                        }
                    }
                    public MethodHandle bind(Object object) { return ffm.bindTo(object); }
                    public MethodHandle bindTwice(Object object) { return twice.bindTo(object); }
                    public MethodHandle bindAddressed(Object object) { return addressed.bindTo(object); }
                    static void segmentRan(MemorySegment segment) { }
                    static void look() throws ReflectiveOperationException {
                        MethodHandles.lookup().findStatic(Down.class, "segmentRan", null);
                    }
                }
                """, List.of(library));
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                public final class Main {
                    static final class Dropped implements Runnable { @Override public void run() { droppedRan(); } }
                    static final class Kept implements Runnable { @Override public void run() { keptRan(); } }
                    static final class Addressed implements Runnable { @Override public void run() { addressedRan(); } }
                    static void droppedRan() { }
                    static void keptRan() { }
                    static void addressedRan() { }
                    public static void main(String[] args) {
                        final org.lwjgl.system.Down down = new org.lwjgl.system.Down(args.length > 0);
                        down.bind(new Dropped());
                        down.bind(java.lang.foreign.MemorySegment.NULL);
                        down.bindTwice(new Kept());
                        down.bindAddressed(new Addressed());
                    }
                }
                """, List.of(library));

        this.run(
                this.root,
                this.classJar("client.jar", Map.of("", main)),
                this.classJar("down-jar/fixture.jar", Map.of("", library)),
                OPTIONS.replace("only-app:true", "only-app:false"));

        assertThat(this.callees("org/lwjgl/system/Down#bind(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;"))
                .as("a segment is bound, another object is not")
                .contains("org/lwjgl/system/Down#segmentRan(Ljava/lang/foreign/MemorySegment;)V")
                .doesNotContain("fixture/Main$Dropped#run()V");
        assertThat(this.callees("org/lwjgl/system/Down#bindTwice(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;"))
                .as("the handle of a field with two writes may run on any object")
                .contains("fixture/Main$Kept#run()V");
        assertThat(this.callees(
                        "org/lwjgl/system/Down#bindAddressed(Ljava/lang/Object;)Ljava/lang/invoke/MethodHandle;"))
                .as("a downcall handle made with its address has no leading segment parameter")
                .contains("fixture/Main$Addressed#run()V");
    }

    @Test
    void insertArgumentsBindsAndAMemorySegmentIsNoCallback() throws IOException {
        final Path library = this.upcalls(
                "inserted",
                FOREIGN_UPCALLS.replace(
                        "binder(type).bindTo(instance)", "MethodHandles.insertArguments(binder(type), 0, instance)"));

        assertThat(this.run(
                        this.classJar("client.jar", Map.of("", this.callbackClient(library))),
                        this.classJar("inserted-jar/fixture.jar", Map.of("", library))))
                .contains("fixture/Main#invoke(J)V");
    }

    @Test
    void withTheJdkAnalysedASegmentIsNoCallbackAndAnObjectOfTheJdkIs() throws IOException {
        final Path library = this.upcalls("jdk", FOREIGN_UPCALLS);
        final Path main = this.compiled("main", "fixture/Main.java", """
                package fixture;
                public final class Main {
                    public static void main(String[] args) {
                        org.lwjgl.system.Upcalls.upcallCreate(Main.class, new java.util.ArrayList<String>());
                        org.lwjgl.system.Upcalls.upcallCreate(Main.class, java.lang.foreign.MemorySegment.NULL);
                    }
                }
                """, List.of(library));

        final Path client = this.classJar("client.jar", Map.of("", main));
        final Path jar = this.classJar("jdk-jar/fixture.jar", Map.of("", library));
        for (final String options : List.of(OPTIONS, CLIENT_OPTIONS)) {
            this.run(this.root, client, jar, options.replace("only-app:true", "only-app:false"));

            assertThat(this.callees(UPCALL_CREATE))
                    .contains("java/util/ArrayList#size()I")
                    .noneMatch(callee -> callee.startsWith("jdk/internal/foreign/NativeMemorySegmentImpl#dup"));
        }
    }

    @Test
    void aStubInOneOfTwoCopiesOfAClassCounts() throws IOException {
        // The client's own classes lie in the directory the client is compiled to.
        final Path stub = this.upcalls("main", FOREIGN_UPCALLS);
        final Path binding = this.upcalls(
                "binding",
                FOREIGN_UPCALLS
                        .replaceFirst(
                                "(?s)if \\(type != null\\) \\{\\s*handle = MethodHandles.catchException.*?\\}", "")
                        .replaceFirst("return Linker.nativeLinker.*?;", "return 1L;"));
        final Path main = this.callbackClient(stub);

        assertThat(this.run(
                        this.classJar("client.jar", Map.of("", main)),
                        this.classJar("binding-jar/fixture.jar", Map.of("", binding))))
                .as("the client's copy is analysed, the other jar's copy has no stub")
                .contains("fixture/Main$Failure#getMessage()Ljava/lang/String;");
    }

    /** LWJGL's shape of a callback interface: its address makes the stub, its default callback calls the method. */
    private Path upcalls(final String name, final String upcalls) throws IOException {
        this.compiled(name, "org/lwjgl/system/jni/JNINativeInterface.java", """
                package org.lwjgl.system.jni;
                public final class JNINativeInterface { public static native long NewGlobalRef(Object object); }
                """, List.of());
        final Path classes =
                this.compiled(name, "org/lwjgl/system/Upcalls.java", upcalls, List.of(this.root.resolve(name)));
        return this.compiled(name, "org/lwjgl/system/CallbackI.java", """
                package org.lwjgl.system;
                public interface CallbackI {
                    default long address() { return Upcalls.upcallCreate(this.getClass(), this); }
                    void callback(long result, long arguments);
                }
                """, List.of(classes));
    }

    private Path callbackClient(final Path library) throws IOException {
        return this.compiled("main", "fixture/Main.java", """
                package fixture;
                import org.lwjgl.system.CallbackI;
                interface EventI extends CallbackI {
                    void invoke(long event);
                    @Override default void callback(long result, long arguments) { this.invoke(arguments); }
                }
                public final class Main implements EventI {
                    static final class Failure extends RuntimeException {
                        @Override public String getMessage() { return "failed"; }
                        @Override public String toString() { return "failed"; }
                    }
                    @Override public void invoke(long event) { ran(); }
                    void named() { namedRan(); }
                    private void hidden() { hiddenRan(); }
                    static void namedRan() { }
                    static void hiddenRan() { }
                    static void lambdaRan() { }
                    static void lambda() { ((EventI) event -> lambdaRan()).address(); }
                    static void ran() { throw new Failure(); }
                    static final class Early extends RuntimeException {
                        @Override public String getMessage() { return "early"; }
                    }
                    public static void main(String[] args) {
                        new Main().address();
                        lambda();
                        throw new Early();
                    }
                }
                """, List.of(library));
    }

    /** Runs the analysis through the command's own arguments; returns the names of the graph's methods. */
    private List<String> run(final Path client, final Path library) throws IOException {
        return this.run(this.root, client, library);
    }

    private List<String> run(final Path directory, final Path client, final Path library) throws IOException {
        final List<String> names = this.run(directory, client, library, OPTIONS);
        assertThat(this.run(directory.resolve("client-options"), client, library, CLIENT_OPTIONS))
                .as("the methods under the client's contexts")
                .isEqualTo(names);
        return names;
    }

    private List<String> run(final Path directory, final Path client, final Path library, final String options)
            throws IOException {
        final Path out = directory.resolve("graph");
        final Path analysis = this.jar("analysis.jar", Map.of("a", "a"));
        final Path sources = Objects.requireNonNull(
                this.file("sources/p/A.java", "class A {}").getParent());
        CallGraphRun.main(List.of(
                        "run",
                        out.toString(),
                        directory.resolve("run-work").toString(),
                        client.toString(),
                        sources.toString(),
                        this.file(
                                        "profile.properties",
                                        "main=fixture.Main\nentries=" + this.runEntries + "\noptions=" + options + "\n")
                                .toString(),
                        "command",
                        this.file("roots.txt", "").toString(),
                        this.file("scopes.txt", "fixture/\n").toString(),
                        this.file("server-getter.txt", "").toString(),
                        this.file("client-side-getter.txt", "").toString(),
                        RELEASE,
                        "lib|g:lib:1|" + library,
                        "taie|g:analysis:1|" + analysis)
                .toArray(new String[0]));
        return Files.readAllLines(out.resolve(CallGraphWriter.NAMES), StandardCharsets.UTF_8);
    }

    private Map<String, String> multiReleaseEntries() {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("META-INF/MANIFEST.MF", MULTI_RELEASE);
        entries.put("META-INF/SIGNER.SF", "signature file");
        entries.put("META-INF/SIGNER.RSA", "signature");
        entries.put("META-INF/services/p.S", "root service");
        entries.put("module-info.class", "root module");
        entries.put("p/Kept.class", "root kept");
        entries.put("p/Replaced.class", "root replaced");
        entries.put("META-INF/versions/9/module-info.class", "9 module");
        entries.put("META-INF/versions/9/p/Replaced.class", "9 replaced");
        entries.put("META-INF/versions/9/p/New.class", "9 new");
        entries.put("META-INF/versions/25/p/Replaced.class", "25 replaced");
        entries.put("META-INF/versions/27/p/Replaced.class", "27 replaced");
        return entries;
    }

    private Path multiRelease() throws IOException {
        return this.jar("multi.jar", this.multiReleaseEntries());
    }

    private Path jar(final String name, final Map<String, String> entries) throws IOException {
        final Map<String, byte[]> bytes = new LinkedHashMap<>();
        entries.forEach((entry, text) -> bytes.put(entry, text.getBytes(StandardCharsets.UTF_8)));
        return this.write(name, bytes);
    }

    /** A jar of compiled classes, each directory's under its prefix; a multi-release jar if a prefix names a version. */
    private Path classJar(final String name, final Map<String, Path> directories) throws IOException {
        final Map<String, byte[]> entries = new TreeMap<>();
        entries.put("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        for (final Map.Entry<String, Path> directory : directories.entrySet()) {
            final String prefix = directory.getKey();
            if (!prefix.isEmpty()) {
                entries.put("META-INF/MANIFEST.MF", MULTI_RELEASE.getBytes(StandardCharsets.UTF_8));
            }
            try (Stream<Path> files = Files.walk(directory.getValue())) {
                for (final Path file : files.filter(Files::isRegularFile).toList()) {
                    final String path =
                            directory.getValue().relativize(file).toString().replace('\\', '/');
                    entries.put(prefix + path, Files.readAllBytes(file));
                }
            }
        }
        return this.write(name, entries);
    }

    private Path write(final String name, final Map<String, byte[]> entries) throws IOException {
        final Path jar = this.root.resolve(name);
        Files.createDirectories(Objects.requireNonNull(jar.getParent()));
        try (OutputStream file = Files.newOutputStream(jar);
                ZipOutputStream out = new ZipOutputStream(file)) {
            for (final Map.Entry<String, byte[]> entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return jar;
    }

    private Map<String, String> read(final Path jar) throws IOException {
        final Map<String, String> entries = new TreeMap<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (final ZipEntry entry : zip.stream().toList()) {
                entries.put(
                        entry.getName(), new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return entries;
    }

    private Path file(final String name, final String text) throws IOException {
        final Path file = this.root.resolve(name);
        Files.createDirectories(Objects.requireNonNull(file.getParent()));
        return Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    /** Compiles one source into the directory of a name; returns the directory. */
    private Path compiled(final String name, final String path, final String source, final List<Path> classPath)
            throws IOException {
        final Path classes = Files.createDirectories(this.root.resolve(name));
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(
                        null,
                        null,
                        null,
                        "-g",
                        "-cp",
                        String.join(
                                File.pathSeparator,
                                classPath.stream().map(Path::toString).toList()),
                        "-d",
                        classes.toString(),
                        this.file("src/" + name + "/" + path, source).toString()))
                .isZero();
        return classes;
    }
}
