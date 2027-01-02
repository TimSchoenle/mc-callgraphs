package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.plugin.reflection.UnresolvedReflection;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JClass;

/**
 * Reflective calls on classes the analysis does not know, as the call graph lists them: a fixture compiled in the test,
 * with the production options' contexts and reflection, the JDK analysed.
 */
@SlowTest
class UnknownClassGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.lang.reflect.Method;
            import java.util.Map;

            public final class Driver {

                public static void main(String[] args) throws Exception {
                    unknown(args);
                    named(args);
                    known();
                    dynamic().run();
                    server();
                }

                static void unknown(String[] args) throws Exception {
                    Class<?> c = Class.forName(args[0].trim());
                    for (Method m : c.getDeclaredMethods()) {
                        Task t = (Task) m.invoke(null);
                        t.run();
                    }
                }

                static void named(String[] args) throws Exception {
                    Known.class.getMethod(args[0].trim()).invoke(null);
                }

                static void known() throws Exception {
                    Known.class.getDeclaredMethods();
                    Known.class.getSuperclass();
                }

                static Task dynamic() { return () -> { }; }

                static Server server() { return null; }

                static final class Server { }
            }

            interface Task { void run(); }

            final class Known {
                static void k() { }
            }
            """;

    private static final String DRIVER = "fixture/Driver#";

    @TempDir
    static Path root;

    private static List<String> rows = List.of();

    @BeforeAll
    static void analyse() throws IOException {
        final Path out = root.resolve("graph");
        CallGraphRun.analyse(
                out,
                root.resolve("work"),
                VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE),
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of("fixture/"),
                "cs:1-scopeHybrid;implicit-entries:true;only-app:false;handle-invokedynamic:false;"
                        + "reflection-inference:string-constant;reflection-members:true;reflection-members-unify:true;"
                        + "collect-throw-results:false;log-statistics:false;release-solver-state:true;"
                        + "share-points-to-sets:true;release-pointer-flow-graph:true;"
                        + ObjectMethodsGraphTest.modulePlugins()
                                .replace("plugins:[", "plugins:[" + MarkDynamic.class.getName() + ","),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        rows = Files.readAllLines(out.resolve("unresolved.txt"), StandardCharsets.UTF_8).stream()
                .filter(row -> row.startsWith(DRIVER))
                .toList();
    }

    @Test
    void aMemberCallOnAnUnknownClassIsARow() {
        assertThat(reflect("unknown"))
                .containsExactlyInAnyOrder("java/lang/Class#forName", "java/lang/Class#getDeclaredMethods");
    }

    @Test
    void aLookupByAnUnknownNameIsARow() {
        assertThat(reflect("named")).containsExactly("java/lang/Class#getMethod");
    }

    @Test
    void callsOnAKnownClassAreNone() {
        assertThat(reflect("known")).isEmpty();
    }

    @Test
    void aMarkedInvokeDynamicSiteIsARowOfItsBootstrapMethod() {
        assertThat(reflect("dynamic")).containsExactly("java/lang/invoke/LambdaMetafactory#metafactory");
    }

    /** Marks the invokedynamic site of the fixture, as {@code UnresolvedReflection} may mark any. */
    public static final class MarkDynamic implements Plugin {

        private @Nullable Solver solver;

        @Override
        public void setSolver(final Solver solver) {
            this.solver = solver;
        }

        @Override
        public void onFinish() {
            final Solver current = Objects.requireNonNull(this.solver, "the analysis sets the solver first");
            final Set<Invoke> calls =
                    new HashSet<>(current.getResult().<Set<Invoke>>getResult(UnresolvedReflection.KEY));
            final JClass driver = Objects.requireNonNull(current.getHierarchy().getClass("fixture.Driver"));
            Objects.requireNonNull(driver.getDeclaredMethod("dynamic"))
                    .getIR()
                    .invokes(true)
                    .filter(Invoke::isDynamic)
                    .forEach(calls::add);
            current.getResult().storeResult(UnresolvedReflection.KEY, calls);
        }
    }

    private static Set<String> reflect(final String method) {
        final Set<String> details = new TreeSet<>();
        for (final String row : rows) {
            final String[] columns = row.split("\t", -1);
            if (columns[0].startsWith(DRIVER + method + "(") && columns[2].equals("reflect")) {
                details.add(columns[3]);
            }
        }
        return details;
    }
}
