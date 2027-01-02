package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The call site fan-out census on a fixture with one megamorphic interface call site, reached from two call sites
 * under one level of call-site context, and one monomorphic one, the JDK analysed: the run with the plugin writes the
 * same call graph as the run without it, the run without it writes no census, and the census ranks the megamorphic
 * site first with its context-sensitive edges, distinct callees and contexts, the monomorphic site below it, and the
 * megamorphic site's receiver variable with its points-to sets.
 */
@SlowTest
class CallSiteFanoutCensusTest {

    /** The number of task classes, the megamorphic site's distinct callees. */
    private static final int TASKS = 8;

    private static final String FIXTURE = """
            package fixture;

            interface Task { void run(); }

            final class T0 implements Task { public void run() { } }
            final class T1 implements Task { public void run() { } }
            final class T2 implements Task { public void run() { } }
            final class T3 implements Task { public void run() { } }
            final class T4 implements Task { public void run() { } }
            final class T5 implements Task { public void run() { } }
            final class T6 implements Task { public void run() { } }
            final class T7 implements Task { public void run() { } }
            final class Lone implements Task { public void run() { } }

            public final class Driver {
                public static void main(String[] args) {
                    Task[] all = { new T0(), new T1(), new T2(), new T3(), new T4(), new T5(), new T6(), new T7() };
                    dispatch(all[0]);
                    dispatch(all[1]);
                    once(new Lone());
                }

                static void dispatch(Task task) {
                    task.run();
                }

                static void once(Task task) {
                    task.run();
                }
            }
            """;

    private static final String DISPATCH = "fixture/Driver#dispatch(Lfixture/Task;)V@";
    private static final String ONCE = "fixture/Driver#once(Lfixture/Task;)V@";
    private static final List<String> KEY = List.of("client fixture", "format x");
    private static final String OPTIONS =
            "cs:1-call;implicit-entries:false;only-app:false;handle-invokedynamic:false;plugins:[";

    @TempDir
    Path root;

    @Test
    void ranksTheMegamorphicSiteAndChangesNoResult() throws IOException {
        final Path jar = VarHandleGraphTest.compile(this.root.resolve("fixture"), "fixture", FIXTURE);

        final Path plain = this.analyse(jar, "plain", CallGraphDump.class.getName() + "]");
        final Path measured = this.analyse(
                jar, "measured", CallSiteFanoutCensus.class.getName() + "," + CallGraphDump.class.getName() + "]");

        final List<Path> plainFiles = files(plain);
        assertThat(plainFiles).isNotEmpty();
        assertThat(files(measured))
                .as("the plugin writes nothing into the graph's directory")
                .isEqualTo(plainFiles);
        for (final Path file : plainFiles) {
            assertThat(Files.readAllBytes(measured.resolve(file)))
                    .as(file.toString())
                    .isEqualTo(Files.readAllBytes(plain.resolve(file)));
        }
        assertThat(Files.exists(this.root.resolve("plain" + CallSiteFanoutCensus.DIRECTORY_SUFFIX)))
                .as("without the plugin no census")
                .isFalse();

        final List<String> lines = Files.readAllLines(
                this.root
                        .resolve("measured" + CallSiteFanoutCensus.DIRECTORY_SUFFIX)
                        .resolve(CallSiteFanoutCensus.FILE),
                StandardCharsets.UTF_8);
        assertThat(lines.stream().filter(line -> line.startsWith("# ")))
                .as("one report, the finish's, with the default interval")
                .singleElement()
                .asString()
                .contains(" finish call site fan-out census: ");

        final List<String[]> byEdges = rows(lines, "edges");
        final List<String[]> fixtureRows =
                byEdges.stream().filter(row -> row[6].startsWith("fixture/")).toList();
        assertThat(fixtureRows).as("the fixture's sites by edges").hasSizeGreaterThanOrEqualTo(2);
        final String[] dispatch = fixtureRows.get(0);
        assertThat(dispatch[6]).as("the megamorphic site first").startsWith(DISPATCH);
        assertThat(List.of(dispatch[2], dispatch[3], dispatch[4], dispatch[5]))
                .as("edges, distinct callees, contexts and kinds: every task in each of the two call contexts")
                .containsExactly(Integer.toString(2 * TASKS), Integer.toString(TASKS), "2", "interface:INTERFACE");
        assertThat(dispatch[7]).isEqualTo("<fixture.Task: void run()>");
        assertThat(dispatch[8].split(","))
                .hasSize(CallSiteFanoutCensus.SAMPLES)
                .allMatch(callee -> callee.matches("fixture/T[0-7]#run\\(\\)V"));
        assertThat(Integer.parseInt(byEdges.get(0)[2]))
                .as("the table is ranked by edges")
                .isGreaterThanOrEqualTo(Integer.parseInt(byEdges.get(byEdges.size() - 1)[2]));
        final String[] once = fixtureRows.stream()
                .filter(row -> row[6].startsWith(ONCE))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no row of the monomorphic site: " + lines));
        assertThat(List.of(once[2], once[3], once[4], once[8]))
                .as("the monomorphic site: one edge to its one callee in its one context")
                .containsExactly("1", "1", "1", "fixture/Lone#run()V");

        assertThat(rows(lines, "distinct").stream()
                        .filter(row -> row[6].startsWith("fixture/"))
                        .findFirst()
                        .orElseThrow()[6])
                .as("the megamorphic site first among the fixture's sites by distinct callees")
                .startsWith(DISPATCH);

        final String[] receiver = rows(lines, "receiver").stream()
                .filter(row -> row[6].startsWith(DISPATCH))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no receiver row of the megamorphic site: " + lines));
        assertThat(List.of(receiver[2], receiver[3], receiver[4], receiver[8]))
                .as("the receiver task: the whole array's tasks in each of its two contexts")
                .containsExactly(Integer.toString(2 * TASKS), Integer.toString(TASKS), "2", "task");
    }

    private static List<String[]> rows(final List<String> lines, final String table) {
        return lines.stream()
                .filter(line -> line.startsWith(table + "\t"))
                .map(line -> line.split("\t", -1))
                .toList();
    }

    private static List<Path> files(final Path directory) throws IOException {
        try (Stream<Path> walk = Files.walk(directory)) {
            return walk.filter(Files::isRegularFile)
                    .map(directory::relativize)
                    .sorted()
                    .toList();
        }
    }

    private Path analyse(final Path jar, final String name, final String plugins) throws IOException {
        final Path out = this.root.resolve(name);
        CallGraphRun.analyse(
                out,
                this.root.resolve(name + "-work"),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                OPTIONS + plugins,
                KEY);
        return out;
    }
}
