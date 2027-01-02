package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.WindowsLibrary;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.graph.callgraph.CallGraph;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.JMethod;

/** The replay resolves a fixture solve's exported method and site ids back to the methods and calls the solve saw. */
@WindowsLibrary
final class CallGraphReplayTest {

    private static final String MAIN_SOURCE = """
            package fixture;

            public class Main {
                interface Shape { int area(); }
                static final class Square implements Shape { public int area() { return 4; } }
                static final class Circle implements Shape { public int area() { return 3; } }

                public static void main(String[] args) {
                    Shape shape = args.length > 0 ? new Square() : new Circle();
                    keep(shape.area());
                    keep("text");
                    Runnable task = () -> keep(args.length);
                    task.run();
                }

                static void keep(int value) { }

                static void keep(String value) { keep(value.length()); }
            }
            """;

    private static final String MAIN = "fixture/Main#main([Ljava/lang/String;)V";

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;"
            + "plugins:[" + CallGraphEntries.class.getName()
            + ",pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis," + CallGraphDump.class.getName() + "]";

    private static final List<String> KEY = List.of("client fixture", "format x");

    @TempDir
    static Path root;

    private static SolvedGraph solved;

    private static CallGraph<Invoke, JMethod> solve;

    @BeforeAll
    static void analyse() throws IOException {
        final Path out = root.resolve("graph");
        CallGraphRun.analyse(
                out,
                root.resolve("work"),
                fixtureJar(),
                List.of(),
                "fixture.Main",
                List.of(),
                List.of(),
                List.of(),
                OPTIONS,
                KEY);
        solved = SolvedGraphFile.read(SolvedExports.of(out), KEY);
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        solve = result.getCallGraph();
    }

    @Test
    void everyMethodTheSolveReachedResolvesToTheSameMethod() {
        final CallGraphReplay replay =
                CallGraphReplay.resolve(solved, World.get().getClassHierarchy());
        final Map<String, Integer> ids = ids();
        final List<JMethod> reached = solve.reachableMethods().toList();
        assertThat(reached)
                .as("the fixture solve reaches main, both keep overloads and an area")
                .hasSizeGreaterThan(3);
        for (final JMethod method : reached) {
            final Integer id = ids.get(CallGraphDump.key(method));
            assertThat(id).as("the export's id of " + method).isNotNull();
            assertThat(replay.method(id)).as("the method of id " + id).isSameAs(method);
        }
        for (int id = 0; id < ids.size(); id++) {
            assertThat(CallGraphDump.key(replay.method(id)))
                    .as("every exported id resolves to the method of its key")
                    .isEqualTo(solved.program().methodKeys()[id]);
        }
    }

    @Test
    void everyExportedSiteOfAnIrResolvesToTheCallTheSolveSawWithItsEdges() {
        final CallGraphReplay replay =
                CallGraphReplay.resolve(solved, World.get().getClassHierarchy());
        final Set<Invoke> expected = Collections.newSetFromMap(new IdentityHashMap<>());
        solve.reachableMethods()
                .forEach(method -> solve.getCallSitesIn(method).forEach(site -> {
                    if (inIr(site) && !solve.getCalleesOf(site).isEmpty()) {
                        expected.add(site);
                    }
                }));
        final Set<Invoke> resolved = Collections.newSetFromMap(new IdentityHashMap<>());
        final SolvedGraph.Rows sites = solved.graph().edges().sites();
        for (int node = 0; node < sites.size(); node++) {
            final int method = solved.graph().nodeMethods()[node];
            for (int entry = sites.start(node); entry < sites.end(node); entry++) {
                final int ref = sites.value(entry);
                if (SolvedGraph.isSynthetic(ref)) {
                    continue;
                }
                final Invoke invoke = replay.invoke(method, ref);
                assertThat(invoke.getContainer())
                        .as("the container of " + invoke)
                        .isSameAs(replay.method(method));
                assertThat(invoke.getIndex()).isEqualTo(SolvedGraph.siteIndex(ref));
                resolved.add(invoke);
            }
        }
        assertThat(expected).as("the fixture solve's calls with an edge").hasSizeGreaterThan(3);
        assertThat(resolved)
                .as("the resolved sites are the solve's own calls with an edge, no other")
                .containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void aSyntheticSiteReferenceIsRefusedAsACallOfNoIr() {
        final CallGraphReplay replay =
                CallGraphReplay.resolve(solved, World.get().getClassHierarchy());
        assertThatThrownBy(() -> replay.invoke(mainId(), SolvedGraph.siteRef(0, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("synthetic call 0")
                .hasMessageContaining(MAIN);
    }

    @Test
    void aMethodWhoseFingerprintDiffersFromTheWorldsIrIsRefusedByItsKey() {
        final int main = mainId();
        final int[] prints = solved.program().fingerprints().clone();
        prints[main * SolvedGraph.FINGERPRINT_WIDTH + SolvedGraph.FINGERPRINT_WIDTH - 1] ^= 1;
        final SolvedGraph mutated = new SolvedGraph(
                solved.header(),
                new SolvedGraph.Program(
                        solved.program().methodKeys(),
                        solved.program().methodFlags(),
                        prints,
                        solved.program().phantoms()),
                solved.graph(),
                solved.objects(),
                solved.unresolved(),
                solved.synthetic(),
                solved.plugins());

        assertThatThrownBy(() -> CallGraphReplay.resolve(mutated, World.get().getClassHierarchy()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("the IR of " + MAIN + " differs");
    }

    @Test
    void aCallOfAContainerTheSolveDidNotReachIsRefusedAsNeverChecked() {
        final int main = mainId();
        final int[] flags = solved.program().methodFlags().clone();
        flags[main] &= ~SolvedGraph.REACHED;
        final int[] prints = solved.program().fingerprints().clone();
        Arrays.fill(prints, main * SolvedGraph.FINGERPRINT_WIDTH, (main + 1) * SolvedGraph.FINGERPRINT_WIDTH, 0);
        final SolvedGraph unreached = new SolvedGraph(
                solved.header(),
                new SolvedGraph.Program(
                        solved.program().methodKeys(),
                        flags,
                        prints,
                        solved.program().phantoms()),
                solved.graph(),
                solved.objects(),
                solved.unresolved(),
                solved.synthetic(),
                solved.plugins());
        final CallGraphReplay replay =
                CallGraphReplay.resolve(unreached, World.get().getClassHierarchy());
        final int index = replay.method(main)
                .getIR()
                .invokes(true)
                .findFirst()
                .orElseThrow()
                .getIndex();

        assertThatThrownBy(() -> replay.invoke(main, SolvedGraph.siteRef(index, false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(MAIN)
                .hasMessageContaining("did not reach");
    }

    private static boolean inIr(final Invoke site) {
        final List<Stmt> statements = site.getContainer().getIR().getStmts();
        return site.getIndex() >= 0
                && site.getIndex() < statements.size()
                && statements.get(site.getIndex()).equals(site);
    }

    private static int mainId() {
        return Objects.requireNonNull(ids().get(MAIN), "the export's id of main");
    }

    private static Map<String, Integer> ids() {
        final Map<String, Integer> ids = new HashMap<>();
        final String[] keys = solved.program().methodKeys();
        for (int id = 0; id < keys.length; id++) {
            ids.put(keys[id], id);
        }
        return ids;
    }

    private static Path fixtureJar() throws IOException {
        final Path sources = root.resolve("src/fixture");
        Files.createDirectories(sources);
        final Path main = Files.writeString(sources.resolve("Main.java"), MAIN_SOURCE, StandardCharsets.UTF_8);
        final Path classes = root.resolve("classes");
        Files.createDirectories(classes);
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", classes.toString(), main.toString()))
                .isZero();
        final Path jar = root.resolve("fixture.jar");
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classes)) {
            walk.filter(Files::isRegularFile).sorted().forEach(files::add);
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
