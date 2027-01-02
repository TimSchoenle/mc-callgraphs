package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** The methods of Gson from which its own code reaches the write of a field, and who calls them from outside. */
final class GsonCalls {
    static final String GSON = "com/google/gson/";

    /** The method that asks a field or an accessor for its value and writes it. */
    static final String WRITE = GSON
            + "internal/bind/ReflectiveTypeAdapterFactory$2#write(Lcom/google/gson/stream/JsonWriter;Ljava/lang/Object;)V";

    static final String LAMBDA = "LambdaCallEdge";

    private static final String JSON_ELEMENT = GSON + "JsonElement";
    private static final Set<String> REGULAR = Set.of("virtual", "interface", "special", "static");

    /**
     * A parameter of these types says where to or as what is written; it is never the value itself (read in Gson
     * 2.14.0).
     */
    private static final Set<String> NO_VALUE = Set.of(
            "com/google/gson/stream/JsonWriter",
            "java/lang/Appendable",
            "java/io/Writer",
            "java/lang/reflect/Type",
            "java/lang/Class",
            "com/google/gson/reflect/TypeToken");

    private final ClassTable classes;
    private final Graph graph;
    private final int write;
    private final Set<Integer> writers = new HashSet<>();
    private final Map<Integer, Set<Entry>> entries = new TreeMap<>();

    /**
     * A call into a method of Gson that writes.
     *
     * @param caller who calls
     * @param statement where
     * @param kind the kind of the edge
     */
    record Entry(int caller, int statement, String kind) {

        boolean isRegular() {
            return REGULAR.contains(this.kind);
        }
    }

    GsonCalls(final RawResult raw) throws IOException {
        this.classes = raw.classes();
        this.graph = raw.graph();
        this.write = this.graph.find(WRITE);
        if (this.write >= 0) {
            this.findWriters();
            this.findEntries();
        }
    }

    private boolean isGson(final int method) {
        return this.graph.key(method).startsWith(GSON);
    }

    private void findWriters() {
        final Map<Integer, Set<Integer>> callers = new HashMap<>();
        for (final int caller : this.graph.callers()) {
            if (this.isGson(caller)) {
                for (final long call : this.graph.calls(caller)) {
                    this.graph.targets(
                            Graph.setOf(call),
                            target -> callers.computeIfAbsent(target, _ -> new HashSet<>())
                                    .add(caller));
                }
            }
        }
        final Deque<Integer> todo = new ArrayDeque<>(List.of(this.write));
        while (!todo.isEmpty()) {
            final int one = todo.pop();
            if (this.writers.add(one)) {
                todo.addAll(callers.getOrDefault(one, Set.of()));
            }
        }
    }

    private void findEntries() {
        for (final int caller : this.graph.callers()) {
            if (!this.isGson(caller)) {
                for (final long call : this.graph.calls(caller)) {
                    this.graph.edges(Graph.setOf(call), (target, kind) -> {
                        if (this.writers.contains(target)) {
                            this.entries
                                    .computeIfAbsent(target, _ -> new HashSet<>())
                                    .add(new Entry(caller, Graph.statement(call), kind));
                        }
                    });
                }
            }
        }
    }

    /** The number of {@link #WRITE}; negative if the program has no such method. */
    int write() {
        return this.write;
    }

    Set<Integer> writers() {
        return this.writers;
    }

    /** For each method of Gson that writes, the calls from outside. */
    Map<Integer, Set<Entry>> entries() {
        return this.entries;
    }

    /** The names of the methods that write a value which is no finished tree. */
    Set<String> names() {
        final Set<String> names = new TreeSet<>();
        for (final String method : this.ofValues()) {
            names.add(method.substring(method.indexOf('#') + 1, method.indexOf('(')));
        }
        return names;
    }

    /** The methods that write a value which is no finished tree. */
    List<String> ofValues() {
        return this.writers.stream()
                .map(this.graph::key)
                .filter(method -> !this.values(method).isEmpty())
                .toList();
    }

    /** The places of the arguments that can be a value. Of a tree the elements are known, nothing is asked for them. */
    List<Integer> values(final String method) {
        final List<Integer> places = new ArrayList<>();
        final List<String> types = Types.parameters(method);
        for (int i = 0; i < types.size(); i++) {
            final String name = Types.plain(types.get(i));
            if (types.get(i).length() > 1 && !NO_VALUE.contains(name) && !this.isTree(name)) {
                places.add(i);
            }
        }
        return places;
    }

    boolean isTree(final String name) {
        return this.classes.supers(name).contains(JSON_ELEMENT);
    }
}
