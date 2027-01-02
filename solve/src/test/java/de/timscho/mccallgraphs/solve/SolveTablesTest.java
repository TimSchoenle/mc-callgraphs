package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.pts.PointsToSet;

/**
 * {@link SolveTables} against a plain count that reads every arriving object: the same pools, with the same number of
 * functions and variables, the same last arrival and the same first variable, at the end of a solve and in its middle.
 * The solve is that of {@link CycleCollapseExportTest} with its groups of variables that share one set.
 */
@SlowTest
class SolveTablesTest {

    @TempDir
    Path root;

    @ParameterizedTest
    @ValueSource(longs = {Long.MAX_VALUE, 3000})
    void thePoolsAreThoseOfAPlainCount(final long stopAt) throws IOException {
        final Path jar =
                VarHandleGraphTest.compile(this.root.resolve("fixture"), "fixture", CycleCollapseExportTest.FIXTURE);
        final Path folder = this.root.resolve("diagnosis");
        final List<List<String>> groups;
        PlainCount.last = null;
        PlainCount.stopAt = stopAt;
        System.setProperty(SolveTables.FOLDER, folder.toString());
        try {
            groups = CycleCollapseExportTest.run(
                    this.root,
                    jar,
                    "solve",
                    CycleCollapseExportTest.RUN12.replace("plugins:[", "plugins:[" + PlainCount.class.getName() + ","),
                    true);
        } finally {
            System.clearProperty(SolveTables.FOLDER);
        }
        final PlainCount plain = Objects.requireNonNull(PlainCount.last, "the plain count did not end");

        assertThat(folder.resolve(SolveTables.DONE)).exists();
        assertThat(rows(folder.resolve("pools.tsv"))).containsExactlyElementsOf(plain.pools);
        assertThat(rows(folder.resolve("largest.tsv")).stream()
                        .map(row -> row.split("\t", -1))
                        .filter(cells -> cells[2].equals("CSVar"))
                        .toList())
                .isNotEmpty()
                .allSatisfy(cells -> assertThat(cells[1])
                        .as(cells[3])
                        .isEqualTo(Integer.toString(plain.sizes.getOrDefault(cells[3], 0))));

        assertThat(groups).as("groups of variables that share one set").isNotEmpty();
        assertThat(plain.pools).as("pools").hasSizeGreaterThan(10);
        assertThat(plain.steps)
                .as("arrivals at a variable that had functions already")
                .isPositive();
        assertThat(plain.large).as("large arriving sets with functions").isPositive();
        assertThat(plain.late)
                .as("functions first seen after the first such set")
                .isPositive();
    }

    /** The first four columns of each row of a table. */
    private static List<String> rows(final Path file) throws IOException {
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                .skip(2)
                .map(row -> String.join("\t", List.of(row.split("\t", -1)).subList(0, 4)))
                .toList();
    }

    /**
     * Hands every event to the tables and counts the functions itself, object by object. Both are written at the given
     * arrival of functions, or else at the end of the solve.
     */
    public static final class PlainCount implements Plugin {

        /** The size up to which the solver keeps a set as a list; a larger one is a bit set. */
        private static final int SMALL = 8;

        private static @Nullable PlainCount last;
        private static long stopAt;

        private final SolveTables tables = new SolveTables();
        private final Map<CSVar, Held> held = new HashMap<>();
        private final Set<Integer> functions = new HashSet<>();
        private final List<String> pools = new ArrayList<>();
        private final Map<String, Integer> sizes = new HashMap<>();
        private long arrival;
        private int steps;
        private int large;
        private int late;

        /** The functions of a variable and the arrival that brought the last. */
        private static final class Held {
            private final CSVar variable;
            private final Set<Integer> functions = new HashSet<>();
            private long arrival;

            private Held(final CSVar variable) {
                this.variable = variable;
            }

            private long arrival() {
                return this.arrival;
            }
        }

        @Override
        public void setSolver(final Solver solver) {
            this.tables.setSolver(solver);
        }

        @Override
        public void onStart() {
            this.tables.onStart();
        }

        @Override
        public void onNewPointsToSet(final CSVar pointer, final PointsToSet added) {
            this.tables.onNewPointsToSet(pointer, added);
            final Set<Integer> more = functionsOf(added);
            if (more.isEmpty() || last != null) {
                return;
            }
            if (this.functions.addAll(more) && this.large > 0) {
                this.late++;
            }
            if (added.size() > SMALL) {
                this.large++;
            }
            final Held one = this.held.computeIfAbsent(pointer, Held::new);
            if (!one.functions.isEmpty()) {
                this.steps++;
            }
            one.functions.addAll(more);
            one.arrival = ++this.arrival;
            if (this.arrival == stopAt) {
                this.end();
            }
        }

        private static Set<Integer> functionsOf(final PointsToSet added) {
            final Set<Integer> more = new HashSet<>();
            for (final CSObj object : added) {
                if (object.getObject() instanceof MockObj mock
                        && mock.getDescriptor().string().equals("LambdaObj")) {
                    more.add(object.getIndex());
                }
            }
            return more;
        }

        @Override
        public void onNewCallEdge(final Edge<CSCallSite, CSMethod> edge) {
            this.tables.onNewCallEdge(edge);
        }

        @Override
        public void onNewCSMethod(final CSMethod method) {
            this.tables.onNewCSMethod(method);
        }

        @Override
        public void onFinish() {
            if (last == null) {
                this.end();
            }
        }

        private void end() {
            last = this;
            this.tables.onFinish();
            final Map<Set<Integer>, List<Held>> byContent = new HashMap<>();
            for (final Held one : this.held.values()) {
                this.sizes.put(one.variable.toString(), one.functions.size());
                if (one.functions.size() >= SolveTables.LEAST) {
                    byContent
                            .computeIfAbsent(one.functions, _ -> new ArrayList<>())
                            .add(one);
                }
            }
            byContent.values().forEach(pool -> pool.sort(Comparator.comparingLong(Held::arrival)));
            byContent.values().stream()
                    .sorted(Comparator.comparingLong(pool -> pool.getFirst().arrival))
                    .forEach(pool -> {
                        final Held first = pool.getFirst();
                        this.pools.add(first.functions.size() + "\t" + pool.size() + "\t" + first.arrival + "\t"
                                + first.variable);
                    });
        }
    }
}
