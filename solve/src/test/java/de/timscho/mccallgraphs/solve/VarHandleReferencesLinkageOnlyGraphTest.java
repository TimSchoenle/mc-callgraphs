package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.ir.stmt.Invoke;

/**
 * Option {@code varhandle-references-linkage-only} ({@link CallGraphRun#VARHANDLE_REFERENCES_LINKAGE_ONLY_OPTION},
 * premise varhandle-linkage-only, {@link VarHandleReferencesDoor}). The fixtures lie in a package of the JDK's ({@code sun.}), so
 * their {@code setAccessible} is a JDK call that may open an encapsulated JDK member; each opens every declared method
 * of {@code java.lang.invoke.DirectMethodHandle$Holder} and of the class of a field {@code VarHandle}
 * ({@code VarHandleReferences$FieldInstanceReadWrite}) and calls each reflectively. The first fixture reaches the handle's
 * class by {@code getClass()} and names no {@code VarHandleReferences}: unset, the reflective calls after the JDK
 * {@code setAccessible} turn the coarse accesses inside the handle class's access methods on; set, they stay off while
 * the holder's turn on as before. The second fixture names the class in a string, so the option stands down and the
 * run is the run without it.
 */
@SlowTest
class VarHandleReferencesLinkageOnlyGraphTest {

    private static final String UNNAMED = """
            package sun.fixture;

            import java.lang.invoke.MethodHandles;
            import java.lang.invoke.VarHandle;
            import java.lang.reflect.Method;

            final class Crate { Runnable c; }
            final class Leaked implements Runnable { public void run() { } }

            public final class Driver {
                public static void main(String[] args) throws Throwable {
                    Crate crate = new Crate();
                    VarHandle handle = MethodHandles.lookup().findVarHandle(Crate.class, "c", Runnable.class);
                    invokeAll(Class.forName("java.lang.invoke.DirectMethodHandle$Holder"), crate, handle);
                    invokeAll(handle.getClass(), crate, handle);
                    readC(crate);
                    server();
                }

                static void invokeAll(Class<?> type, Crate crate, VarHandle handle) throws Throwable {
                    for (Method method : type.getDeclaredMethods()) {
                        method.setAccessible(true);
                        method.invoke(null, new Object[] {crate, new Leaked()});
                        method.invoke(null, new Object[] {handle, crate, new Leaked()});
                    }
                }

                static void readC(Crate crate) { crate.c.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String NAMED = UNNAMED.replace(
            "invokeAll(handle.getClass(), crate, handle);",
            "invokeAll(Class.forName(\"java.lang.invoke.VarHandleReferences$FieldInstanceReadWrite\"), crate, handle);");

    private static final String OPTIONS = "cs:1-scopeHybrid;implicit-entries:false;only-app:false;"
            + "handle-invokedynamic:false;reflection-inference:string-constant;reflection-members:true;";
    private static final String OPTION = CallGraphRun.VARHANDLE_REFERENCES_LINKAGE_ONLY_OPTION + ":true;";
    private static final String DRIVER = "sun.fixture.Driver";
    private static final List<String> SCOPES = List.of("sun/fixture/Driver");
    private static final List<String> KEY = List.of("client fixture", "format 1");
    private static final String HOLDER = "<java.lang.invoke.DirectMethodHandle$Holder:";
    private static final String READ_WRITE = "<java.lang.invoke.VarHandleReferences$FieldInstanceReadWrite:";

    @TempDir
    static Path root;

    private static Run unnamedOff = Run.EMPTY;
    private static Run unnamedOn = Run.EMPTY;
    private static Run namedOff = Run.EMPTY;
    private static Run namedOn = Run.EMPTY;
    private static Map<String, List<String>> told = Map.of();

    /** What one run left, as texts: its coarse access sites, its diagnostics and its modifier pin's verdict. */
    private record Run(List<String> unresolved, List<String> lines, String modifiers) {

        static final Run EMPTY = new Run(List.of(), List.of(), "");
    }

    @BeforeAll
    static void analyse() throws IOException {
        final Path unnamed = VarHandleGraphTest.compile(root.resolve("unnamed"), "fixture", UNNAMED);
        final Path named = VarHandleGraphTest.compile(root.resolve("named"), "fixture", NAMED);
        unnamedOff = run(unnamed, "unnamed-off", "");
        unnamedOn = run(unnamed, "unnamed-on", OPTION);
        told = PremiseRowsTest.told("varhandle-references-linkage-only");
        namedOff = run(named, "named-off", "");
        namedOn = run(named, "named-on", OPTION);
    }

    /**
     * Unset, the reflective calls after the fixture's JDK {@code setAccessible} turn on the coarse accesses of both
     * classes' members, the handle class's among them: the door the option closes is open without it.
     */
    @Test
    void withoutTheOptionTheOpenedAccessMethodsTurnOn() {
        assertThat(unnamedOff.unresolved()).anyMatch(site -> site.startsWith(HOLDER));
        assertThat(unnamedOff.unresolved()).anyMatch(site -> site.startsWith(READ_WRITE));
    }

    /**
     * Set, with its pins holding, the handle class's access methods turn on no access, and the holder's turn on as
     * without the option. No site turns on that does not without it; some other sites may stay off, reached only by
     * what the handle class's coarse accesses moved.
     */
    @Test
    void withTheOptionOnlyTheAccessMethodsStayOff() {
        assertThat(told).isNotEmpty();
        assertThat(told.values())
                .allSatisfy(names -> assertThat(names).allMatch(VarHandleReferencesLinkageOnlyGraphTest::inReferences));
        assertThat(unnamedOn.lines())
                .anyMatch(line -> line.startsWith("varhandle-references-linkage-only on: pins hold"));
        assertThat(unnamedOn.unresolved()).noneMatch(VarHandleReferencesLinkageOnlyGraphTest::inReferences);
        assertThat(unnamedOff.unresolved()).containsAll(unnamedOn.unresolved());
        assertThat(unnamedOn.unresolved())
                .containsAll(unnamedOff.unresolved().stream()
                        .filter(site -> site.startsWith(HOLDER))
                        .toList());
        assertThat(unnamedOn.lines())
                .anyMatch(
                        line -> line.matches(
                                "varhandle-references-linkage-only: [1-9]\\d* reflective edges into"
                                        + " VarHandleReferences access methods activated nothing; [1-9]\\d* access methods left waiting"));
    }

    /**
     * The jar scan finds a class file holding the text and names it, passes a jar without it, and a class path entry
     * that cannot be read makes the option stand down instead of failing the run.
     */
    @Test
    void theJarScanNamesTheClassAndUnreadableEntriesStandDown() throws IOException {
        final Path naming = jar(root.resolve("scan-naming.jar"), "a/B.class", "xVarHandleReferencesx");
        final Path clean = jar(root.resolve("scan-clean.jar"), "a/C.class", "VarHandles");
        assertThat(VarHandleReferencesDoor.namingClassIn(naming)).isEqualTo(naming + "!/a/B.class");
        assertThat(VarHandleReferencesDoor.namingClassIn(clean)).isNull();
        assertThat(VarHandleReferencesDoor.standDownReason(
                        World.get().getClassHierarchy(),
                        List.of(root.resolve("missing.jar").toString())))
                .hasValueSatisfying(reason -> assertThat(reason).startsWith("the class files cannot be read: "));
    }

    private static Path jar(final Path file, final String entry, final String content) throws IOException {
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file))) {
            out.putNextEntry(new JarEntry(entry));
            out.write(bytes(content));
            out.closeEntry();
        }
        return file;
    }

    /** The modifier pin holds on the analysed JDK: the five classes and their access methods are package-private. */
    @Test
    void theModifierPinHolds() {
        assertThat(unnamedOn.modifiers()).isEmpty();
    }

    /** A fixture class naming {@code VarHandleReferences} makes the option stand down: the run is the run without it. */
    @Test
    void aClassNamingTheClassesMakesTheOptionStandDown() {
        assertThat(namedOn.lines())
                .anyMatch(line -> line.startsWith("varhandle-references-linkage-only stands down: the class file ")
                        && line.contains("sun/fixture/Driver.class"));
        assertThat(namedOff.unresolved()).anyMatch(site -> site.startsWith(READ_WRITE));
        assertThat(namedOn.unresolved()).isEqualTo(namedOff.unresolved());
    }

    /** The analysed JDK's {@code java.base} opens nothing; an open module or one with an {@code opens} fails the pin. */
    @Test
    void theOpensPinReadsTheDescriptor() {
        assertThat(VarHandleReferencesDoor.openMismatch(
                        ModuleFinder.ofSystem().find("java.base").orElseThrow().descriptor()))
                .isNull();
        assertThat(VarHandleReferencesDoor.openMismatch(
                        ModuleDescriptor.newOpenModule("m").build()))
                .isEqualTo("the module m is open");
        assertThat(VarHandleReferencesDoor.openMismatch(
                        ModuleDescriptor.newModule("m").opens("p").build()))
                .startsWith("the module m opens ");
    }

    /** The name scan finds the text anywhere in the bytes, also at both ends, and nothing in other bytes. */
    @Test
    void theNameScanFindsTheText() {
        assertThat(VarHandleReferencesDoor.names(bytes("VarHandleReferences"))).isTrue();
        assertThat(VarHandleReferencesDoor.names(bytes("Ljava/lang/invoke/VarHandleReferences$Array;")))
                .isTrue();
        assertThat(VarHandleReferencesDoor.names(bytes("xxVarHandleReferences")))
                .isTrue();
        assertThat(VarHandleReferencesDoor.names(bytes("VarHandleReference"))).isFalse();
        assertThat(VarHandleReferencesDoor.names(bytes("VarHandles"))).isFalse();
        assertThat(VarHandleReferencesDoor.names(new byte[0])).isFalse();
    }

    private static byte[] bytes(final String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static boolean inReferences(final String site) {
        for (final String type : VarHandleReferencesDoor.CLASSES) {
            if (site.startsWith("<" + type + ":")) {
                return true;
            }
        }
        return false;
    }

    private static Run run(final Path jar, final String name, final String option) throws IOException {
        final List<String> lines = new ArrayList<>();
        final Consumer<String> previous = VarHandlePlugin.divertDiagnostics(lines::add);
        try {
            CallGraphRun.analyse(
                    root.resolve(name),
                    root.resolve(name + "-work"),
                    jar,
                    List.of(),
                    DRIVER,
                    List.of(),
                    List.of(),
                    SCOPES,
                    option + OPTIONS + ObjectMethodsGraphTest.modulePlugins(),
                    "sun/fixture/Driver#server()Lsun/fixture/Driver$Server;",
                    KEY);
        } finally {
            VarHandlePlugin.divertDiagnostics(previous);
        }
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final VarHandleSites sites = result.getResult(VarHandleSites.KEY);
        final String modifiers =
                VarHandleReferencesDoor.modifierMismatch(World.get().getClassHierarchy());
        return new Run(
                sites.unresolved().stream()
                        .map(VarHandleReferencesLinkageOnlyGraphTest::site)
                        .sorted()
                        .toList(),
                List.copyOf(lines),
                modifiers == null ? "" : modifiers);
    }

    private static String site(final Invoke invoke) {
        return invoke.getContainer().getSignature() + "[" + invoke.getIndex() + "]";
    }

    /** The five classes are distinct and all nested in {@code VarHandleReferences}. */
    @Test
    void theClassesAreTheFiveNamedByThePremise() {
        assertThat(Set.copyOf(VarHandleReferencesDoor.CLASSES)).hasSize(5);
        assertThat(VarHandleReferencesDoor.CLASSES)
                .allMatch(type -> type.startsWith("java.lang.invoke.VarHandleReferences$"));
    }
}
