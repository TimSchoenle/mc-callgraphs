package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.SolvedFormat.Family;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Checks of the solved-fact export a fixture analysis writes beside its call graph. */
final class SolvedExports {

    private SolvedExports() {}

    /** The export directory beside a call graph directory. */
    static Path of(final Path graph) {
        return graph.resolveSibling(graph.getFileName() + SolvedFormat.DIRECTORY_SUFFIX);
    }

    /**
     * Checks that two analyses of the same fixture wrote byte-identical exports that read back under the key and
     * re-encode to the same bytes, and that the graph directories hold no export family.
     *
     * @param first the first analysis's call graph directory
     * @param second the second analysis's call graph directory
     * @param key the solve key lines
     * @return the first export, read
     * @throws IOException if a file cannot be read
     */
    static SolvedGraph assertAlike(final Path first, final Path second, final List<String> key) throws IOException {
        final SolvedGraph graph = assertReadsBack(first, key);
        assertReadsBack(second, key);
        for (final Family family : Family.values()) {
            assertThat(Files.readAllBytes(of(second).resolve(family.file())))
                    .as("the second export's " + family.file())
                    .isEqualTo(Files.readAllBytes(of(first).resolve(family.file())));
        }
        return graph;
    }

    /**
     * Checks that an analysis's export reads back under the key, re-encodes to the bytes on disk and names as reached
     * exactly the methods of its context methods, and that the graph directory holds no export family.
     *
     * @param graphDirectory the analysis's call graph directory
     * @param key the solve key lines
     * @return the export, read
     * @throws IOException if a file cannot be read
     */
    static SolvedGraph assertReadsBack(final Path graphDirectory, final List<String> key) throws IOException {
        final SolvedGraph graph = SolvedGraphFile.read(of(graphDirectory), key);
        final Map<Family, byte[]> encoded = SolvedGraphFile.encode(graph);
        for (final Family family : Family.values()) {
            assertThat(encoded.get(family))
                    .as(family.file() + " re-encoded")
                    .isEqualTo(Files.readAllBytes(of(graphDirectory).resolve(family.file())));
            assertThat(graphDirectory.resolve(family.file()))
                    .as("the export stays out of the graph directory")
                    .doesNotExist();
        }
        final int[] flags = graph.program().methodFlags();
        final boolean[] noded = new boolean[flags.length];
        Arrays.stream(graph.graph().nodeMethods()).forEach(method -> noded[method] = true);
        int reached = 0;
        for (int method = 0; method < flags.length; method++) {
            assertThat((flags[method] & SolvedGraph.REACHED) != 0)
                    .as("reached flag of " + graph.program().methodKeys()[method])
                    .isEqualTo(noded[method]);
            if ((flags[method] & SolvedGraph.PROCESSED) != 0) {
                assertThat(noded[method])
                        .as("a processed method is reached: " + graph.program().methodKeys()[method])
                        .isTrue();
            }
            reached += noded[method] ? 1 : 0;
        }
        assertThat(graph.header().reachedMethods()).isEqualTo(reached);
        return graph;
    }

    /** The id of a method key in an export. */
    static int method(final SolvedGraph graph, final String key) {
        final int id = Arrays.asList(graph.program().methodKeys()).indexOf(key);
        assertThat(id).as("export method " + key).isNotNegative();
        return id;
    }

    /** The method keys of the callees of every context method of a method, over all its sites. */
    static List<String> callees(final SolvedGraph graph, final String caller) {
        final int method = method(graph, caller);
        final SolvedGraph.Graph calls = graph.graph();
        final SolvedGraph.Edges edges = calls.edges();
        final List<String> callees = new java.util.ArrayList<>();
        for (int node = 0; node < calls.nodeMethods().length; node++) {
            if (calls.nodeMethods()[node] != method) {
                continue;
            }
            for (int site = edges.sites().start(node); site < edges.sites().end(node); site++) {
                for (int edge = edges.callees().start(site);
                        edge < edges.callees().end(site);
                        edge++) {
                    callees.add(graph.program()
                            .methodKeys()[calls.nodeMethods()[edges.callees().value(edge)]]);
                }
            }
        }
        return callees;
    }
}
