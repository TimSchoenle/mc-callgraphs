package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * Who calls whom. A method is named by its place in the list of methods; those the list does not have follow behind it.
 * The contexts of a caller are put together: what is left of a call is its statement and the sets of targets it has in
 * some context. A call at no statement has the statement -1.
 */
final class Graph {
    private static final long[] NO_CALLS = {};

    private final List<String> keys;
    private final List<String> kinds = new ArrayList<>();
    private final List<int[]> sets = new ArrayList<>();
    private final Map<Integer, long[]> calls = new HashMap<>();
    private final Map<String, Integer> numbers = new HashMap<>();

    private Graph(final List<String> methods) {
        this.keys = new ArrayList<>(methods);
    }

    static Graph read(final Numbers in, final List<String> methods) throws IOException {
        final Graph graph = new Graph(methods);
        if (in.number() != methods.size()) {
            throw new IOException("the calls count other methods than the list of methods");
        }
        texts(in, graph.keys);
        texts(in, graph.kinds);
        for (int left = in.number(); left > 0; left--) {
            graph.caller(in);
        }
        in.requireEnd();
        for (int i = 0; i < graph.keys.size(); i++) {
            graph.numbers.put(graph.keys.get(i), i);
        }
        return graph;
    }

    private static void texts(final Numbers in, final List<String> texts) throws IOException {
        for (int left = in.number(); left > 0; left--) {
            texts.add(in.text());
        }
    }

    private void caller(final Numbers in) throws IOException {
        final int caller = in.number();
        long[] found = new long[8];
        int size = 0;
        for (int contexts = in.number(); contexts > 0; contexts--) {
            in.number();
            for (int left = in.number(); left > 0; left--) {
                final int statement = in.number();
                if (statement == 0) {
                    in.text();
                }
                final int set = in.number();
                if (set == this.sets.size()) {
                    this.sets.add(this.set(in));
                } else if (set > this.sets.size()) {
                    throw new IOException("the calls name a set before it is there");
                }
                if (size == found.length) {
                    found = Arrays.copyOf(found, size * 2);
                }
                found[size] = ((long) statement << Integer.SIZE) | set;
                size++;
            }
        }
        this.calls.put(caller, Arrays.stream(found, 0, size).sorted().distinct().toArray());
    }

    /** The targets of a set, each with the kind of the edge. The context of a target is left out. */
    private int[] set(final Numbers in) throws IOException {
        final int[] edges = new int[in.number()];
        int callee = 0;
        for (int i = 0; i < edges.length; i++) {
            callee += in.number();
            in.number();
            edges[i] = Math.addExact(Math.multiplyExact(callee, this.kinds.size()), in.number());
        }
        return Arrays.stream(edges).sorted().distinct().toArray();
    }

    int size() {
        return this.keys.size();
    }

    String key(final int method) {
        return this.keys.get(method);
    }

    /** The number of a method, or -1. */
    int find(final String key) {
        return this.numbers.getOrDefault(key, -1);
    }

    /** The methods that call something, in the order of their numbers. */
    int[] callers() {
        return this.calls.keySet().stream().mapToInt(Integer::intValue).sorted().toArray();
    }

    /** Whether the solve looked into the method. */
    boolean isCaller(final int method) {
        return this.calls.containsKey(method);
    }

    /** The calls of a method, sorted; {@link #statement} and {@link #setOf} take one apart. */
    long[] calls(final int method) {
        return this.calls.getOrDefault(method, NO_CALLS);
    }

    static int statement(final long call) {
        return (int) (call >>> Integer.SIZE) - 1;
    }

    static int setOf(final long call) {
        return (int) call;
    }

    /** How many sets of targets there are. */
    int sets() {
        return this.sets.size();
    }

    /** The targets of a set, each once. */
    void targets(final int set, final IntConsumer take) {
        int last = -1;
        for (final int edge : this.sets.get(set)) {
            final int target = edge / this.kinds.size();
            if (target != last) {
                take.accept(target);
                last = target;
            }
        }
    }

    /** The targets of a set with the kinds of edge that lead to each. */
    void edges(final int set, final EdgeConsumer take) {
        for (final int edge : this.sets.get(set)) {
            take.accept(edge / this.kinds.size(), this.kinds.get(edge % this.kinds.size()));
        }
    }

    /** Takes a target and the kind of the edge. */
    @FunctionalInterface
    interface EdgeConsumer {
        void accept(int target, String kind);
    }
}
