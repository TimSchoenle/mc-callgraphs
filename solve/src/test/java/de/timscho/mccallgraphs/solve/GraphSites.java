package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/**
 * Decodes the caller rows of a written call graph for tests: format 5, whose sites name a line of {@code passages.txt}
 * ({@code bci~set}), and format 4, whose sites list their passage nodes ({@code bci~node,node}).
 */
final class GraphSites {

    private final List<String> names;

    /** The lines of {@code passages.txt}; null for a graph of format 4. */
    private final @Nullable List<String> passageSets;

    private GraphSites(final List<String> names, final @Nullable List<String> passageSets) {
        this.names = names;
        this.passageSets = passageSets;
    }

    /**
     * Reads the names and the passage sets of a graph directory; a directory without {@code passages.txt} is read as
     * format 4.
     *
     * @param directory the graph's directory
     * @return the decoder
     * @throws IOException if a file cannot be read
     */
    static GraphSites read(final Path directory) throws IOException {
        final Path passages = directory.resolve(CallGraphWriter.PASSAGES);
        return new GraphSites(
                Files.readAllLines(directory.resolve(CallGraphWriter.NAMES), StandardCharsets.UTF_8),
                Files.isRegularFile(passages) ? Files.readAllLines(passages, StandardCharsets.UTF_8) : null);
    }

    /**
     * Returns the passage nodes of a site entry's text after its {@code ~}, each {@code id} or {@code id@context}.
     *
     * @param text the text after the mark
     * @return the node texts
     */
    List<String> passageNodes(final String text) {
        final String nodes = this.passageSets == null ? text : this.passageSets.get(Integer.parseInt(text));
        return List.of(nodes.split(",", -1));
    }

    /**
     * Returns the method key of a node text.
     *
     * @param node {@code id} or {@code id@context}
     * @return the key
     */
    String name(final String node) {
        final int at = node.indexOf('@');
        return this.names.get(Integer.parseInt(at < 0 ? node : node.substring(0, at)));
    }

    /**
     * Returns the callees of every site of the graph, direct targets and passages merged, keyed {@code caller bci}
     * with the caller and each callee by method key followed by its context id when it has one.
     *
     * @param directory the graph's directory
     * @return the callees per site, sorted
     * @throws IOException if a file cannot be read
     */
    static Map<String, Set<String>> sites(final Path directory) throws IOException {
        final GraphSites graph = read(directory);
        final Map<String, Set<String>> sites = new TreeMap<>();
        for (int shard = 0; shard < CallGraphWriter.SHARDS; shard++) {
            final Path file = directory.resolve(Integer.toHexString(shard) + ".txt");
            for (final String row : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                final String[] columns = row.split("\t", -1);
                for (final String site : columns[1].split(";", -1)) {
                    final int mark = Math.max(site.indexOf(':'), site.indexOf('~'));
                    final List<String> nodes = site.charAt(mark) == '~'
                            ? graph.passageNodes(site.substring(mark + 1))
                            : List.of(site.substring(mark + 1).split(",", -1));
                    final Set<String> callees = sites.computeIfAbsent(
                            graph.node(columns[0]) + " " + site.substring(0, mark), key -> new TreeSet<>());
                    nodes.forEach(node -> callees.add(graph.node(node)));
                }
            }
        }
        return sites;
    }

    /** A node text with its method id replaced by the method key. */
    private String node(final String node) {
        final int at = node.indexOf('@');
        return at < 0 ? this.name(node) : this.name(node) + node.substring(at);
    }
}
