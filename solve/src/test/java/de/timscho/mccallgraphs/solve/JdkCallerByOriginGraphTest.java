package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JClass;

/**
 * Option {@code jdk-caller-by-origin} of {@link VarHandlePlugin}: a class is a JDK caller of {@code setAccessible} only
 * when its package is a package of the analysed JDK image ({@link JdkImagePackages}), never by a package prefix. The
 * fixture is a library in a {@code com.sun.} package (as jna is) that opens every method of two JDK classes of handle
 * accessors with {@code setAccessible} and calls each reflectively. Without the option the prefix counts it as the
 * JDK's, so the phase end opens the accessors and their coarse {@code Unsafe} accesses turn on; with the option it is a
 * class of the unnamed module, which the JVM refuses, and the accessors stay off.
 */
@SlowTest
class JdkCallerByOriginGraphTest {

    private static final String FIXTURE = """
            package com.sun.fixture;

            import java.lang.reflect.Method;

            final class Crate { Runnable c; }
            final class Leaked implements Runnable { public void run() { } }

            public final class Driver {
                public static void main(String[] args) throws Throwable {
                    Crate crate = new Crate();
                    invokeAll(Class.forName("java.lang.invoke.DirectMethodHandle$Holder"), crate);
                    invokeAll(Class.forName("java.lang.invoke.VarHandleReferences$FieldInstanceReadWrite"), crate);
                    readC(crate);
                    server();
                }

                static void invokeAll(Class<?> type, Crate crate) throws Throwable {
                    for (Method method : type.getDeclaredMethods()) {
                        method.setAccessible(true);
                        method.invoke(null, new Object[] {crate, new Leaked()});
                        method.invoke(null, new Object[] {crate, crate, new Leaked()});
                    }
                }

                static void readC(Crate crate) { crate.c.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String OPTIONS = "cs:1-scopeHybrid;implicit-entries:false;only-app:false;"
            + "handle-invokedynamic:false;reflection-inference:string-constant;reflection-members:true;";
    private static final String BY_ORIGIN = CallGraphRun.JDK_CALLER_BY_ORIGIN_OPTION + ":true;";
    private static final String DRIVER = "com.sun.fixture.Driver";
    private static final String HOLDER = "<java.lang.invoke.DirectMethodHandle$Holder:";
    private static final String FIELD_ACCESSOR = "<java.lang.invoke.VarHandleReferences$FieldInstanceReadWrite:";
    private static final List<String> KEY = List.of("client fixture", "format 1");

    @TempDir
    static Path root;

    private static Run byPrefix = Run.EMPTY;
    private static Run byOrigin = Run.EMPTY;

    /** What one run left, as texts and flags, so no run's analysed world stays reachable after the next run starts. */
    private record Run(
            List<String> unresolved,
            boolean prefixJdkCall,
            boolean originJdkCall,
            boolean fixtureInImage,
            boolean reflectMethodInImage) {

        static final Run EMPTY = new Run(List.of(), false, false, false, false);
    }

    @BeforeAll
    static void analyse() throws IOException {
        final Path jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        byPrefix = run(jar, "prefix", "");
        byOrigin = run(jar, "origin", BY_ORIGIN);
    }

    /** Without the option the prefix {@code com.sun.} makes the fixture a JDK caller, which opens the accessors. */
    @Test
    void withoutTheOptionTheComSunLibraryOpensTheAccessors() {
        assertThat(byPrefix.prefixJdkCall()).isTrue();
        assertThat(byPrefix.unresolved()).anyMatch(site -> site.startsWith(HOLDER));
    }

    /** With the option the fixture is no JDK caller: no accessor of either class turns on. */
    @Test
    void withTheOptionTheComSunLibraryOpensNothing() {
        assertThat(byOrigin.originJdkCall()).isFalse();
        assertThat(byOrigin.unresolved())
                .noneMatch(site -> site.startsWith(HOLDER))
                .noneMatch(site -> site.startsWith(FIELD_ACCESSOR));
    }

    /** The image holds the classes of the JDK, among them a {@code java.} class, and not the fixture's. */
    @Test
    void theImageHoldsJdkClassesAndNotTheLibrary() {
        assertThat(byOrigin.reflectMethodInImage()).isTrue();
        assertThat(byOrigin.fixtureInImage()).isFalse();
    }

    /**
     * By name: classes of JDK modules, those of {@code com.sun.} and {@code jdk.internal.} packages included, are the
     * image's; library classes in {@code com.sun.} or {@code sun.} packages and the unnamed package are not.
     */
    @Test
    void theImageDecidesByPackageNotByPrefix() {
        final JdkImagePackages image = JdkImagePackages.read();
        assertThat(image.holds("java.io.ObjectStreamClass")).isTrue();
        assertThat(image.holds("jdk.internal.misc.Unsafe")).isTrue();
        assertThat(image.holds("com.sun.crypto.provider.SunJCE")).isTrue();
        assertThat(image.holds("sun.misc.Unsafe")).isTrue();
        assertThat(image.holds("java.lang.invoke.VarHandleReferences$FieldInstanceReadWrite"))
                .isTrue();
        assertThat(image.holds("com.sun.jna.CallbackReference$DefaultCallbackProxy"))
                .isFalse();
        assertThat(image.holds("com.sun.jna.Native")).isFalse();
        assertThat(image.holds("sun.fixture.Driver")).isFalse();
        assertThat(image.holds("com.sun")).isFalse();
        assertThat(image.holds("Driver")).isFalse();
    }

    @Test
    void theOptionIsTakenOutOfTheAnalysisOptions() {
        assertThat(CallGraphRun.taieOptions("cs:ci;jdk-caller-by-origin:true")).isEqualTo("cs:ci");
        assertThat(CallGraphRun.unsafeRulesOption("cs:ci;jdk-caller-by-origin:true"))
                .containsExactly(CallGraphRun.JDK_CALLER_BY_ORIGIN_OPTION);
    }

    private static Run run(final Path jar, final String name, final String option) throws IOException {
        CallGraphRun.analyse(
                root.resolve(name),
                root.resolve(name + "-work"),
                jar,
                List.of(),
                DRIVER,
                List.of(),
                List.of(),
                List.of("com/sun/fixture/Driver"),
                option + OPTIONS + ObjectMethodsGraphTest.modulePlugins(),
                "com/sun/fixture/Driver#server()Lcom/sun/fixture/Driver$Server;",
                KEY);
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final VarHandleSites sites = result.getResult(VarHandleSites.KEY);
        final Invoke setAccessible = setAccessibleSite();
        final JdkImagePackages image = JdkImagePackages.read();
        return new Run(
                sites.unresolved().stream()
                        .map(invoke -> invoke.getContainer().getSignature() + "[" + invoke.getIndex() + "]")
                        .sorted()
                        .toList(),
                VarHandlePlugin.isJdkAccessibleCall(setAccessible, setAccessible.getContainer()),
                VarHandlePlugin.isJdkAccessibleCall(setAccessible, setAccessible.getContainer(), image),
                image.holds(type(DRIVER)),
                image.holds(type("java.lang.reflect.Method")));
    }

    private static Invoke setAccessibleSite() {
        return type(DRIVER).getDeclaredMethods().stream()
                .filter(method -> method.getName().equals("invokeAll"))
                .flatMap(method -> method.getIR().invokes(false))
                .filter(invoke -> invoke.getMethodRef().getName().equals("setAccessible"))
                .findFirst()
                .orElseThrow();
    }

    private static JClass type(final String name) {
        return Objects.requireNonNull(World.get().getClassHierarchy().getClass(name), name);
    }
}
