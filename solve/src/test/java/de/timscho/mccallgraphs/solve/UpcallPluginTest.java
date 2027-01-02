package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.WindowsLibrary;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JClassBuilder;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.IntType;
import pascal.taie.language.type.LongType;
import pascal.taie.language.type.TypeSystem;

/**
 * Tai-e with {@link UpcallPlugin} on a fixture that registers callback objects with code the analysis has no body of:
 * through a native method whose parameter is an interface (the rule), and through a native method of the registration
 * list whose parameter is {@code Object} (the fixture declares the listed library classes, so that an application-only
 * run reaches them). The registered objects' callback methods are reached from the registering call site; an object
 * handed to the listed native whose class does not implement the callback stays unreached.
 */
class UpcallPluginTest {

    private static final Map<String, String> SOURCES =
            Map.of("Main.java", """
            package fixture;

            import org.lwjgl.system.CallbackI;
            import org.lwjgl.system.jni.JNINativeInterface;

            public final class Main {
                public interface Listener { void onEvent(int code); }

                static final class Printer implements Listener {
                    @Override public void onEvent(int code) { printed(); }
                }

                static final class Idle implements Listener {
                    @Override public void onEvent(int code) { idled(); }
                }

                static final class Sink implements CallbackI {
                    @Override public void callback(long result, long arguments) { sunk(); }
                }

                static native void register(Listener listener);

                static void printed() { }

                static void idled() { }

                static void sunk() { }

                static void lambdaRan() { }

                static void viaLambda() { register(code -> lambdaRan()); }

                static void viaNothing() { register(null); }

                public static void main(String[] args) {
                    register(new Printer());
                    JNINativeInterface.NewGlobalRef(new Idle());
                    JNINativeInterface.NewGlobalRef(new Sink());
                    viaLambda();
                    viaNothing();
                }
            }
            """, "CallbackI.java", """
            package org.lwjgl.system;

            public interface CallbackI { void callback(long result, long arguments); }
            """, "JNINativeInterface.java", """
            package org.lwjgl.system.jni;

            public final class JNINativeInterface { public static native long NewGlobalRef(Object object); }
            """);

    private static final String MAIN = "fixture/Main#main([Ljava/lang/String;)V";
    private static final String PRINTER = "fixture/Main$Printer#onEvent(I)V";
    private static final String IDLE = "fixture/Main$Idle#onEvent(I)V";
    private static final String SINK = "fixture/Main$Sink#callback(JJ)V";
    private static final String LISTENER = "fixture/Main$Listener#onEvent(I)V";
    private static final String CALLBACK = "org/lwjgl/system/CallbackI#callback(JJ)V";
    private static final String VIA_LAMBDA = "fixture/Main#viaLambda()V";
    private static final String VIA_NOTHING = "fixture/Main#viaNothing()V";
    private static final String BASE = "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;";
    private static final String WITHOUT = BASE + "plugins:[" + CallGraphDump.class.getName() + "]";
    private static final String WITH =
            BASE + "plugins:[" + UpcallPlugin.class.getName() + "," + CallGraphDump.class.getName() + "]";
    /** With the lambda model, as the profiles run it, so the lambda argument is a real lambda object. */
    private static final String WITH_LAMBDAS = BASE + "plugins:[pascal.taie.analysis.pta.plugin.invokedynamic"
            + ".LambdaAnalysis," + UpcallPlugin.class.getName() + "," + CallGraphDump.class.getName() + "]";

    private static final String LAMBDA_RAN = "fixture/Main#lambdaRan()V";
    private static final List<String> KEY = List.of("client fixture", "format x");

    @TempDir
    static Path fixture;

    /** The compiled fixture; no test writes it. */
    private static Path jar = Path.of("");

    @TempDir
    Path root;

    @BeforeAll
    static void compileFixture() throws IOException {
        jar = fixtureJar();
    }

    @Test
    @WindowsLibrary
    void reachesTheCallbacksOfRegisteredObjectsFromTheRegisteringSite() throws IOException {
        final Path plain = this.analyse("without", WITHOUT);
        assertThat(SolvedCalls.read(plain, KEY).reached())
                .as("without the plugin no Java code calls the callbacks")
                .doesNotContain(PRINTER, SINK, IDLE);

        final SolvedCalls with = SolvedCalls.read(this.analyse("with", WITH), KEY);
        assertThat(with.callees(MAIN))
                .as("main's registering calls reach the registered objects' callbacks (rule and list)")
                .contains(PRINTER, SINK);
        assertThat(with.callees(PRINTER))
                .as("the callback is analysed with its receiver")
                .isNotEmpty();
    }

    @Test
    @WindowsLibrary
    void marksEachRegisteringSiteAsAnUpcallSiteNamingTheCallback() throws IOException {
        final Path with = this.analyse("with", WITH);

        assertThat(Files.readAllLines(with.resolve(CallGraphWriter.UNRESOLVED), StandardCharsets.UTF_8))
                .as("the callbacks' reference parameters receive nothing, so the reader falls back at the site")
                .anySatisfy(row ->
                        assertThat(row).matches(Pattern.quote(MAIN) + "\t\\d+\tupcall\t" + Pattern.quote(LISTENER)))
                .anySatisfy(row ->
                        assertThat(row).matches(Pattern.quote(MAIN) + "\t\\d+\tupcall\t" + Pattern.quote(CALLBACK)))
                .noneSatisfy(row -> assertThat(row).contains(IDLE));
    }

    @Test
    @WindowsLibrary
    void marksAReachedRegisteringSiteWhoseArgumentGivesNoEdge() throws IOException {
        final Path with = this.analyse("with", WITH_LAMBDAS);

        assertThat(Files.readAllLines(with.resolve(CallGraphWriter.UNRESOLVED), StandardCharsets.UTF_8))
                .as("a lambda or an empty argument adds no edge; the site's row is the mark the reader falls back on")
                .anySatisfy(row -> assertThat(row)
                        .matches(Pattern.quote(VIA_LAMBDA) + "\t\\d+\tupcall\t" + Pattern.quote(LISTENER)))
                .anySatisfy(row -> assertThat(row)
                        .matches(Pattern.quote(VIA_NOTHING) + "\t\\d+\tupcall\t" + Pattern.quote(LISTENER)));
        assertThat(SolvedCalls.read(with, KEY).reached())
                .as("the lambda model gives the argument a lambda object of the interface type, on which the callback"
                        + " dispatches to nothing, so the lambda body stays unreached")
                .contains(VIA_LAMBDA)
                .doesNotContain(LAMBDA_RAN);
    }

    @Test
    @WindowsLibrary
    void theCensusCountsTheParametersWhoseObjectsMayStillBeCalledBack() throws IOException {
        this.analyse("with", WITH);
        final TypeSystem types = World.get().getTypeSystem();
        final ClassType object = types.getClassType("java.lang.Object");
        final ClassType string = types.getClassType("java.lang.String");
        final ClassType listener = types.getClassType("fixture.Main$Listener");

        assertThat(UpcallPlugin.mayCallBack(object))
                .as("a client class may extend Object")
                .isTrue();
        assertThat(UpcallPlugin.mayCallBack(string))
                .as("a final class has no client subclass")
                .isFalse();
        assertThat(UpcallPlugin.mayCallBack(types.getArrayType(object, 1)))
                .as("an array hands native code its elements")
                .isTrue();
        assertThat(UpcallPlugin.mayCallBack(types.getArrayType(listener, 2)))
                .as("an array of an interface, which the rule does not cover")
                .isTrue();
        assertThat(UpcallPlugin.mayCallBack(types.getArrayType(string, 1))).isFalse();
        assertThat(UpcallPlugin.mayCallBack(types.getArrayType(IntType.INT, 1)))
                .as("an array of primitives holds no object")
                .isFalse();
        assertThat(UpcallPlugin.mayCallBack(LongType.LONG)).isFalse();
    }

    @Test
    @WindowsLibrary
    void leavesAnObjectWhoseClassDoesNotImplementTheCallbackUnreached() throws IOException {
        final Path with = this.analyse("with", WITH);

        assertThat(SolvedCalls.read(with, KEY).reached())
                .as("the listed native's parameter is Object, so only callback implementers are dispatched on")
                .doesNotContain(IDLE);
    }

    @Test
    @WindowsLibrary
    void keepsACallbackOnlyAnUpcallEdgeEntersOutOfTheMainReach() throws IOException {
        final Path with = this.analyse("with", WITH);

        final List<String> names = Files.readAllLines(with.resolve(CallGraphWriter.NAMES), StandardCharsets.UTF_8);
        assertThat(names)
                .as("the upcall edge reaches the callback in the graph")
                .contains(PRINTER, SINK);
        final List<String> mainReached = new ArrayList<>();
        for (final String range :
                Files.readAllLines(with.resolve(CallGraphWriter.MAIN_REACH), StandardCharsets.UTF_8)) {
            final int dash = range.indexOf('-');
            for (int id = Integer.parseInt(range.substring(0, dash));
                    id <= Integer.parseInt(range.substring(dash + 1));
                    id++) {
                mainReached.add(names.get(id));
            }
        }
        assertThat(mainReached)
                .as("its reference parameters receive no objects, so main reach never follows an upcall edge")
                .contains(MAIN)
                .doesNotContain(PRINTER, SINK);
    }

    @Test
    void everyListRowNamesItsSitesAndMechanism() {
        assertThat(UpcallPlugin.rows()).isNotEmpty().allSatisfy(row -> {
            assertThat(row.register()).contains("#");
            assertThat(row.callback()).contains("#");
            assertThat(row.at()).isNotBlank();
            assertThat(row.about()).isNotBlank();
        });
    }

    @Test
    @WindowsLibrary
    void refusesAListRowThatNoLongerMatchesAnAnalysedClass() throws IOException {
        this.analyse("with", WITH);
        final ClassHierarchy hierarchy = World.get().getClassHierarchy();
        final String register = "org/lwjgl/system/jni/JNINativeInterface#NewGlobalRef(Ljava/lang/Object;)J";

        assertThat(UpcallPlugin.listed(hierarchy, List.of(row(register, 0)), Set.of(register)))
                .as("a row whose methods the analysis holds registers its callback")
                .hasSize(1);
        assertThat(UpcallPlugin.listed(
                        hierarchy,
                        List.of(row("absent/Lib#on(Ljava/lang/Object;)V", 0)),
                        Set.of("absent/Lib#on(Ljava/lang/Object;)V")))
                .as("a row whose class the analysis does not hold is left out")
                .isEmpty();
        final String moved = "org/lwjgl/system/jni/JNINativeInterface#NewGlobalRefMoved(Ljava/lang/Object;)J";
        assertThatThrownBy(() -> UpcallPlugin.listed(hierarchy, List.of(row(moved, 0)), Set.of(moved)))
                .as("a method its analysed class no longer declares would drop the upcall row silently")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("NewGlobalRefMoved");
        assertThatThrownBy(() -> UpcallPlugin.listed(hierarchy, List.of(row(register, 1)), Set.of(register)))
                .as("an argument the registering method lacks would skip every site")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("argument 1");
    }

    /**
     * A registering method the list names for other jars only, which the analysed program declares, fails the run: a
     * new version of the jar is not analysed without its upcalls. One the program does not declare, or does not hold
     * the class of, is no reason to fail.
     */
    @Test
    @WindowsLibrary
    void refusesARegisteringMethodTheProgramDeclaresWithoutARowOfItsJars() throws IOException {
        this.analyse("with", WITH);
        final ClassHierarchy hierarchy = World.get().getClassHierarchy();
        final String register = "org/lwjgl/system/jni/JNINativeInterface#NewGlobalRef(Ljava/lang/Object;)J";

        assertThatThrownBy(() -> UpcallPlugin.listed(hierarchy, List.of(), Set.of(register)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no row of the analysed program's jars")
                .hasMessageContaining(register);
        assertThat(UpcallPlugin.listed(
                        hierarchy,
                        List.of(),
                        Set.of(
                                "org/lwjgl/system/jni/JNINativeInterface#NewGlobalRefMoved(Ljava/lang/Object;)J",
                                "absent/Lib#on(Ljava/lang/Object;)V")))
                .isEmpty();
    }

    /** The rows of the list that apply to a program are those of its jars, after every row's form is checked. */
    @Test
    void theRowsOfAProgramAreThoseOfItsJars() {
        assertThat(UpcallPlugin.rows(HandReadTables.jarNames("26.3", List.of(Path.of("lwjgl-3.4.3.jar")))))
                .extracting(UpcallPlugin.Row::jar)
                .contains("jdk", "lwjgl-3.4.3.jar")
                .doesNotContain("lwjgl-3.4.1.jar", "lwjgl-3.4.3-mojang.jar");
        assertThat(UpcallPlugin.registers())
                .contains("org/lwjgl/system/jni/JNINativeInterface#NewGlobalRef(Ljava/lang/Object;)J");
    }

    private static UpcallPlugin.Row row(final String register, final int argument) {
        return new UpcallPlugin.Row("client@fixture", register, argument, CALLBACK, "at", "about");
    }

    private Path analyse(final String name, final String options) throws IOException {
        final Path out = this.root.resolve(name);
        CallGraphRun.analyse(
                out,
                this.root.resolve(name + "-work"),
                jar,
                List.of(),
                "fixture.Main",
                List.of(),
                List.of(),
                List.of(),
                options,
                "",
                KEY);
        return out;
    }

    private static Path fixtureJar() throws IOException {
        final Path sources = fixture.resolve("src");
        Files.createDirectories(sources);
        final List<String> arguments =
                new ArrayList<>(List.of("-g", "-d", fixture.resolve("classes").toString()));
        for (final Map.Entry<String, String> source : SOURCES.entrySet()) {
            arguments.add(Files.writeString(sources.resolve(source.getKey()), source.getValue(), StandardCharsets.UTF_8)
                    .toString());
        }
        final Path classes = Files.createDirectories(fixture.resolve("classes"));
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, arguments.toArray(new String[0])))
                .isZero();
        final Path packed = fixture.resolve("fixture.jar");
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classes)) {
            walk.filter(Files::isRegularFile).sorted().forEach(files::add);
        }
        try (OutputStream out = Files.newOutputStream(packed);
                JarOutputStream archive = new JarOutputStream(out)) {
            for (final Path file : files) {
                archive.putNextEntry(
                        new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                archive.write(Files.readAllBytes(file));
                archive.closeEntry();
            }
        }
        return packed;
    }

    @Test
    void aTypeWithoutOneOfItsInterfacesHasTheOthers() {
        final JClass kept = type("p.Kept", List.of());

        assertThat(UpcallPlugin.types(type("p.A", Arrays.asList(null, kept))))
                .extracting(JClass::getName)
                .containsExactly("p.A", "p.Kept");
        assertThat(UpcallPlugin.types(null)).isEmpty();
    }

    /** A class of which the analysis knows the name and the interfaces. */
    private static JClass type(final String name, final List<@Nullable JClass> interfaces) {
        final JClass type = new JClass(null, name, (String) null);
        type.build((JClassBuilder) Proxy.newProxyInstance(
                JClassBuilder.class.getClassLoader(),
                new Class<?>[] {JClassBuilder.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getInterfaces" -> interfaces;
                    case "getDeclaredFields", "getDeclaredMethods" -> List.of();
                    case "isApplication", "isPhantom" -> false;
                    default -> null;
                }));
        return type;
    }
}
