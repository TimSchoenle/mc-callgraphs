package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.core.heap.MergedArrayObjs;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ClassType;

/**
 * The fallback of {@link LambdaInterfaceCasts} in a solve: a lambda object whose marker interface was compiled against
 * and is not in the analysed jar. The marker is then a phantom class, no interface to the subtype check, so the
 * lambda's class keeps it without being a subtype of it and the analysis drops the object at a store into an array of
 * the marker; the store watch of {@link SerializationHooksPlugin} stores it. The lambda is typed by the bounds of a
 * type variable: an intersection cast would also cast the object to the phantom, which the model does not cover.
 */
@SlowTest
class PhantomMarkerLambdaGraphTest {

    private static final String MARKER = """
            package ghost;

            public interface Ghost { }
            """;

    private static final String FIXTURE = """
            package fixture;

            import ghost.Ghost;

            public final class Driver {
                public static void main(String[] args) {
                    Ghost[] ghosts = new Ghost[1];
                    putFirst(ghosts, marked(() -> haunted()));
                    Object[] stored = ghosts;
                    ((Runnable) stored[0]).run();
                    Ghost[] empty = new Ghost[1];
                    putSecond(empty, (Runnable) () -> unmarked());
                    Object[] refused = empty;
                    ((Runnable) refused[0]).run();
                    Object[] late = lateArray();
                    putThird(late, markedEarly(() -> delayed()));
                    ((Runnable) late[0]).run();
                    server();
                }

                static <T extends Runnable & Ghost> Object marked(T lambda) {
                    return lambda;
                }

                static <T extends Runnable & Ghost> Object markedEarly(T lambda) {
                    return lambda;
                }

                static Object[] lateArray() { return hop1(); }
                static Object[] hop1() { return hop2(); }
                static Object[] hop2() { return hop3(); }
                static Object[] hop3() { return hop4(); }
                static Object[] hop4() { return hop5(); }
                static Object[] hop5() { return hop6(); }
                static Object[] hop6() { return hop7(); }
                static Object[] hop7() { return hop8(); }
                static Object[] hop8() { return new Ghost[1]; }

                static void putThird(Object[] array, Object value) {
                    array[0] = value;
                }

                static void delayed() { }

                static void putFirst(Object[] array, Object value) {
                    array[0] = value;
                }

                static void putSecond(Object[] array, Object value) {
                    array[0] = value;
                }

                static void haunted() { }

                static void unmarked() { }

                static Server server() { return null; }
                static final class Server { }
            }
            """;

    /**
     * Reflective arrays of the marker, each loaded through a variable of the marker. The load of {@code early} has its
     * array before any creation that adds the marker, as each {@code Step} takes the solver a step; {@code other}
     * reaches a load that is watched before it has an array.
     */
    private static final String REFLECTIVE = """
            package fixture;

            import ghost.Ghost;
            import java.lang.reflect.Array;
            import java.util.function.Supplier;

            public final class Driver {
                public static void main(String[] args) {
                    Ghost[] early = (Ghost[]) Array.newInstance(Ghost.class, 1);
                    load(early);
                    fill(early);
                    server();
                }

                static void load(Ghost[] ghosts) {
                    Ghost loaded = ghosts[0];
                    Object object = loaded;
                    ((Runnable) object).run();
                }

                interface Step { void go(Ghost[] ghosts); }
                static final class S1 implements Step { public void go(Ghost[] ghosts) { new S2().go(ghosts); } }
                static final class S2 implements Step { public void go(Ghost[] ghosts) { new S3().go(ghosts); } }
                static final class S3 implements Step { public void go(Ghost[] ghosts) { new S4().go(ghosts); } }
                static final class S4 implements Step { public void go(Ghost[] ghosts) { new S5().go(ghosts); } }
                static final class S5 implements Step { public void go(Ghost[] ghosts) { new S6().go(ghosts); } }
                static final class S6 implements Step { public void go(Ghost[] ghosts) { new S7().go(ghosts); } }
                static final class S7 implements Step { public void go(Ghost[] ghosts) { new S8().go(ghosts); } }
                static final class S8 implements Step { public void go(Ghost[] ghosts) { new S9().go(ghosts); } }
                static final class S9 implements Step { public void go(Ghost[] ghosts) { new S10().go(ghosts); } }
                static final class S10 implements Step { public void go(Ghost[] ghosts) { new S11().go(ghosts); } }
                static final class S11 implements Step { public void go(Ghost[] ghosts) { new S12().go(ghosts); } }
                static final class S12 implements Step { public void go(Ghost[] ghosts) { create(ghosts); } }

                static void fill(Ghost[] ghosts) { new S1().go(ghosts); }
                static void create(Ghost[] ghosts) {
                    put(ghosts, marked(() -> haunted()));
                    put(ghosts, (Runnable) () -> unmarked());
                    Ghost[] other = (Ghost[]) Array.newInstance(Ghost.class, 1);
                    put(other, supplied(() -> { also(); return null; }));
                    loadLate(other);
                }

                static void loadLate(Ghost[] ghosts) {
                    Ghost loaded = ghosts[0];
                    Object object = loaded;
                    ((Supplier<?>) object).get();
                }

                static <T extends Runnable & Ghost> Object marked(T lambda) {
                    return lambda;
                }

                static <T extends Supplier<Object> & Ghost> Object supplied(T lambda) {
                    return lambda;
                }

                static void put(Object[] array, Object value) {
                    array[0] = value;
                }

                static void haunted() { }

                static void also() { }

                static void unmarked() { }

                static Server server() { return null; }
                static final class Server { }
            }
            """;

    /**
     * A merged array keeps what the arrays it stands for give: the analysis filters the load from it by the type of the
     * loaded variable, the marker, which the lambda's class does not reach.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "reflective-array-merge:0;"})
    void aLambdaObjectOfAPhantomMarkerIsLoadedFromAReflectiveArray(final String merge, @TempDir final Path root)
            throws IOException {
        final Path marker = compileMarker(root.resolve("marker"));
        final Path jar =
                VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", REFLECTIVE, "-cp", marker.toString());

        analyse(root, jar, merge);

        assertThat(reflectiveArrays())
                .as("the arrays are merged with the option only")
                .isNotEmpty()
                .allMatch(array -> MergedArrayObjs.isMerged(array) == !merge.isEmpty());
        assertThat(reached())
                .contains("<fixture.Driver: void haunted()>", "<fixture.Driver: void also()>")
                .doesNotContain("<fixture.Driver: void unmarked()>");
    }

    /** A parameter, not a field: the assertions of the test are the check, so no golden graph is recorded for it. */
    @Test
    void aLambdaObjectOfAPhantomMarkerIsStoredIntoAnArrayOfTheMarker(@TempDir final Path root) throws IOException {
        final Path fixture = root.resolve("fixture");
        final Path marker = compileMarker(root.resolve("marker"));
        final Path jar = VarHandleGraphTest.compile(fixture, "fixture", FIXTURE, "-cp", marker.toString());

        analyse(root, jar, "");

        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final JClass ghost =
                Objects.requireNonNull(World.get().getClassHierarchy().getClass("ghost.Ghost"), "ghost.Ghost");
        assertThat(ghost.isPhantom()).as("the marker is not in the jar").isTrue();
        final List<Obj> marked = result.getObjects().stream()
                .filter(LambdaAnalysis::isLambdaObj)
                .filter(lambda -> lambda.getType() instanceof ClassType type
                        && type.getJClass().getInterfaces().contains(ghost))
                .toList();
        final LambdaInterfaceCasts casts = new LambdaInterfaceCasts(World.get().getTypeSystem());
        assertThat(marked)
                .as("the lambda classes keep the phantom marker")
                .hasSize(2)
                .allMatch(casts::mayPassBeyondType)
                .allMatch(lambda -> casts.passes(lambda, ghost.getType()));

        assertThat(reached())
                .as("also the lambda that reaches its store before the array, which takes many hops")
                .contains("<fixture.Driver: void haunted()>", "<fixture.Driver: void delayed()>")
                .doesNotContain("<fixture.Driver: void unmarked()>");
    }

    /** Analyses the fixture jar with the module's plugins and the options given. */
    private static void analyse(final Path root, final Path jar, final String options) throws IOException {
        CallGraphRun.analyse(
                root.resolve("graph"),
                root.resolve("work"),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;" + options
                        + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
    }

    /** The arrays the last analysis has at the reflective creation in the fixture's entry method. */
    private static Set<Obj> reflectiveArrays() {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final JMethod main = Objects.requireNonNull(
                World.get().getClassHierarchy().getMethod("<fixture.Driver: void main(java.lang.String[])>"), "main");
        return main.getIR()
                .invokes(false)
                .filter(call -> call.getMethodRef().getName().equals("newInstance"))
                .map(call -> Objects.requireNonNull(call.getResult(), "the array"))
                .flatMap(array -> result.getPointsToSet(array).stream())
                .collect(Collectors.toSet());
    }

    /** The fixture's methods the last analysis reached. */
    private static Set<String> reached() {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        return result.getCallGraph()
                .reachableMethods()
                .map(JMethod::getSignature)
                .filter(signature -> signature.startsWith("<fixture."))
                .collect(Collectors.toSet());
    }

    private static Path compileMarker(final Path directory) throws IOException {
        final Path sources = Files.createDirectories(directory.resolve("src").resolve("ghost"));
        final Path file = Files.writeString(sources.resolve("Ghost.java"), MARKER, StandardCharsets.UTF_8);
        final Path classes = Files.createDirectories(directory.resolve("classes"));
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", classes.toString(), file.toString()))
                .isZero();
        return classes;
    }
}
