package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.IntConsumer;

/**
 * The calls a fixture's solve found, read from its export and asked by method key. A call's callees are its direct
 * targets, library methods among them, and the client methods library code runs from it: every path through library
 * code ends at its first client method. All of it is followed context by context.
 */
final class SolvedCalls {

    private final SolvedGraph solved;
    private final Map<String, Integer> ids = new HashMap<>();

    private SolvedCalls(final SolvedGraph solved) {
        this.solved = solved;
        final String[] keys = solved.program().methodKeys();
        for (int method = 0; method < keys.length; method++) {
            this.ids.put(keys[method], method);
        }
    }

    /**
     * Reads the export an analysis wrote beside its call graph.
     *
     * @param graphDirectory the analysis's call graph directory
     * @param key the solve key lines
     * @return the calls
     * @throws IOException if a file cannot be read
     */
    static SolvedCalls read(final Path graphDirectory, final List<String> key) throws IOException {
        return new SolvedCalls(SolvedGraphFile.read(SolvedExports.of(graphDirectory), key));
    }

    /** Returns the methods the solve reached. */
    NavigableSet<String> reached() {
        return this.methods(SolvedGraph.REACHED);
    }

    /** Returns the client's methods the solve reached. */
    NavigableSet<String> reachedClient() {
        return this.methods(SolvedGraph.REACHED | SolvedGraph.CLIENT);
    }

    private NavigableSet<String> methods(final int wanted) {
        final int[] flags = this.solved.program().methodFlags();
        final NavigableSet<String> methods = new TreeSet<>();
        for (int method = 0; method < flags.length; method++) {
            if ((flags[method] & wanted) == wanted) {
                methods.add(this.solved.program().methodKeys()[method]);
            }
        }
        return methods;
    }

    /** Returns the texts of the contexts, the empty one first. */
    List<String> contexts() {
        return List.of(this.solved.graph().contexts());
    }

    /** Returns the number of methods in their contexts. */
    int nodeCount() {
        return this.solved.graph().nodeMethods().length;
    }

    /** Returns the callees of a method over all its calls and contexts. */
    NavigableSet<String> callees(final String caller) {
        final NavigableSet<String> callees = new TreeSet<>();
        this.calls(caller).values().forEach(callees::addAll);
        return callees;
    }

    /** Returns the callees of each call of a method over its contexts, by the call's site reference. */
    NavigableMap<Integer, NavigableSet<String>> calls(final String caller) {
        final NavigableMap<Integer, NavigableSet<String>> calls = new TreeMap<>();
        this.eachCall(
                caller,
                (ref, targets) ->
                        this.add(this.withPassages(targets), calls.computeIfAbsent(ref, _ -> new TreeSet<>())));
        return calls;
    }

    /** Returns the client methods library code runs from the calls of a method. */
    NavigableSet<String> passages(final String caller) {
        final NavigableSet<String> passages = new TreeSet<>();
        this.eachCall(caller, (_, targets) -> this.add(this.behindLibrary(targets), passages));
        return passages;
    }

    /** Returns the methods a method reaches in any of its contexts, itself included. */
    NavigableSet<String> reach(final String root) {
        final BitSet seen = this.nodes(root);
        final Deque<Integer> queue = new ArrayDeque<>();
        seen.stream().forEach(queue::add);
        while (!queue.isEmpty()) {
            this.eachCallee(queue.remove(), callee -> {
                if (!seen.get(callee)) {
                    seen.set(callee);
                    queue.add(callee);
                }
            });
        }
        final NavigableSet<String> reached = new TreeSet<>();
        this.add(seen, reached);
        return reached;
    }

    /** Returns the number of edges from a method in any context to another in any context. */
    int contextEdges(final String caller, final String callee) {
        final BitSet callees = this.nodes(callee);
        final int[] edges = new int[1];
        this.eachCall(caller, (_, targets) -> {
            targets.and(callees);
            edges[0] += targets.cardinality();
        });
        return edges[0];
    }

    /** Takes a call of a method in one context. */
    @FunctionalInterface
    private interface Call {

        /**
         * Takes a call.
         *
         * @param ref the call's site reference
         * @param targets its direct targets, as nodes
         */
        void accept(int ref, BitSet targets);
    }

    private void eachCall(final String caller, final Call action) {
        final SolvedGraph.Edges edges = this.solved.graph().edges();
        this.nodes(caller).stream().forEach(node -> {
            for (int site = edges.sites().start(node); site < edges.sites().end(node); site++) {
                final BitSet targets = new BitSet();
                for (int edge = edges.callees().start(site);
                        edge < edges.callees().end(site);
                        edge++) {
                    targets.set(edges.callees().value(edge));
                }
                action.accept(edges.sites().value(site), targets);
            }
        });
    }

    private void eachCallee(final int node, final IntConsumer action) {
        final SolvedGraph.Edges edges = this.solved.graph().edges();
        for (int site = edges.sites().start(node); site < edges.sites().end(node); site++) {
            for (int edge = edges.callees().start(site); edge < edges.callees().end(site); edge++) {
                action.accept(edges.callees().value(edge));
            }
        }
    }

    private BitSet withPassages(final BitSet targets) {
        final BitSet all = this.behindLibrary(targets);
        all.or(targets);
        return all;
    }

    /** Returns the first client nodes on every path through the library nodes among some targets. */
    private BitSet behindLibrary(final BitSet targets) {
        final BitSet passages = new BitSet();
        final BitSet seen = new BitSet();
        final Deque<Integer> queue = new ArrayDeque<>();
        targets.stream().filter(node -> !this.isClient(node)).forEach(queue::add);
        while (!queue.isEmpty()) {
            final int node = queue.remove();
            if (seen.get(node)) {
                continue;
            }
            seen.set(node);
            this.eachCallee(node, callee -> {
                if (this.isClient(callee)) {
                    passages.set(callee);
                } else {
                    queue.add(callee);
                }
            });
        }
        return passages;
    }

    private boolean isClient(final int node) {
        return (this.solved.program().methodFlags()[this.solved.graph().nodeMethods()[node]] & SolvedGraph.CLIENT) != 0;
    }

    /** Returns the nodes of a method the solve reached. */
    private BitSet nodes(final String method) {
        final Integer id = this.ids.get(method);
        final BitSet nodes = new BitSet();
        if (id != null) {
            final int[] methods = this.solved.graph().nodeMethods();
            for (int node = 0; node < methods.length; node++) {
                if (methods[node] == id) {
                    nodes.set(node);
                }
            }
        }
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("the solve reached no " + method + "; it reached "
                    + Arrays.stream(this.solved.graph().nodeMethods())
                            .distinct()
                            .count() + " methods");
        }
        return nodes;
    }

    private void add(final BitSet nodes, final NavigableSet<String> names) {
        nodes.stream()
                .forEach(node -> names.add(
                        this.solved.program().methodKeys()[this.solved.graph().nodeMethods()[node]]));
    }
}
