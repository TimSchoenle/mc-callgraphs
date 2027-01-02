package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.ir.stmt.Invoke;

/**
 * Every call edge of the solve, inside libraries too, with the contexts of both ends and its kind ({@code calls.bin.gz}), and
 * every method the solve starts without a call ({@code starts.txt.gz}).
 */
final class RawCalls {
    private RawCalls() {}

    /** The digest of a set of targets: two sets of one digest are taken for the same, as the sets of objects are. */
    private record Content(long high, long low) {
        static Content of(final long[] targets) {
            final java.nio.ByteBuffer bytes = java.nio.ByteBuffer.allocate(targets.length * Long.BYTES);
            bytes.asLongBuffer().put(targets);
            try {
                final java.nio.ByteBuffer digest = java.nio.ByteBuffer.wrap(
                        java.security.MessageDigest.getInstance("SHA-256").digest(bytes.array()));
                return new Content(digest.getLong(), digest.getLong());
            } catch (final java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** The reached methods that are no method of the program's classes. */
    private static Set<String> outside(final RawPlaces places, final Map<String, String> program) {
        final Set<String> outside = new TreeSet<>(CallGraphText.BYTE_ORDER);
        places.methods().keySet().stream()
                .filter(key -> !program.containsKey(key))
                .forEach(outside::add);
        return outside;
    }

    /** The number of a method: its row in methods.txt, then the methods outside in byte order. */
    static Map<String, Integer> numbers(final RawPlaces places, final Map<String, String> program) {
        final Map<String, Integer> numbers = new HashMap<>();
        program.keySet().forEach(key -> numbers.put(key, numbers.size()));
        outside(places, program).forEach(key -> numbers.put(key, numbers.size()));
        return numbers;
    }

    /** The calls written so far, with the sets of targets that have a number. */
    private static final class Written {
        private final RawFacts2.Sink out;
        private final RawPlaces places;
        private final Map<CSMethod, Integer> numbers;
        private final List<String> kindIds;
        private final Map<Content, Integer> sets = new HashMap<>();
        private long edges;
        private long sites;

        Written(
                final RawFacts2.Sink out,
                final RawPlaces places,
                final Map<CSMethod, Integer> numbers,
                final List<String> kindIds) {
            this.out = out;
            this.places = places;
            this.numbers = numbers;
            this.kindIds = kindIds;
        }

        /** A method under one context with its calls. */
        void node(final RawPlaces.Node node) throws IOException {
            this.out.varint(node.context());
            final Map<Invoke, Collection<Edge<CSCallSite, CSMethod>>> edgesOf = this.places.calls(node);
            // by statement, then by the text of an added call; added calls of one text cannot be told apart and
            // are one entry
            final Map<Integer, List<Edge<CSCallSite, CSMethod>>> own = new TreeMap<>();
            final Map<String, List<Edge<CSCallSite, CSMethod>>> added = new TreeMap<>(CallGraphText.BYTE_ORDER);
            edgesOf.forEach((call, some) -> (RawFacts2.inIr(call)
                            ? own.computeIfAbsent(call.getIndex(), _ -> new ArrayList<>())
                            : added.computeIfAbsent(this.places.added(call), _ -> new ArrayList<>()))
                    .addAll(some));
            this.out.varint((long) own.size() + added.size());
            final List<Map.Entry<?, List<Edge<CSCallSite, CSMethod>>>> calls = new ArrayList<>(own.entrySet());
            calls.addAll(added.entrySet());
            for (final Map.Entry<?, List<Edge<CSCallSite, CSMethod>>> call : calls) {
                this.call(call);
            }
        }

        private void call(final Map.Entry<?, List<Edge<CSCallSite, CSMethod>>> call) throws IOException {
            if (call.getKey() instanceof Integer statement) {
                this.out.varint(statement + 1L);
            } else {
                this.out.varint(0);
                this.out.text((String) call.getKey());
            }
            final long[] targets = new long[call.getValue().size()];
            int used = 0;
            for (final Edge<CSCallSite, CSMethod> edge : call.getValue()) {
                targets[used++] = ((long) Objects.requireNonNull(this.numbers.get(edge.getCallee())) << 32
                                        | Objects.requireNonNull(
                                                        this.places.nodes().get(edge.getCallee()))
                                                .context())
                                * this.kindIds.size()
                        + this.kindIds.indexOf(this.places.kind(edge));
            }
            Arrays.sort(targets);
            final long[] distinct = Arrays.stream(targets).distinct().toArray();
            final Content set = Content.of(distinct);
            final Integer known = this.sets.putIfAbsent(set, this.sets.size());
            this.out.varint(known == null ? this.sets.size() - 1L : known);
            if (known == null) { // a new set follows its number at once
                this.targets(distinct);
            }
            this.edges += distinct.length;
            this.sites++;
        }

        /** A set of targets: the differences of the methods, then the contexts and the kinds. */
        private void targets(final long[] distinct) throws IOException {
            this.out.varint(distinct.length);
            long before = 0;
            for (final long target : distinct) {
                final long to = target / this.kindIds.size();
                this.out.varint((to >>> 32) - before);
                before = to >>> 32;
                this.out.varint(to & 0xFFFF_FFFFL);
                this.out.varint(target % this.kindIds.size());
            }
        }
    }

    static void write(
            final Path directory,
            final RawPlaces places,
            final Map<String, String> program,
            final Map<String, Long> counts)
            throws IOException {
        final WriterStep step = WriterStep.begin("calls");
        final Map<String, Integer> methods = numbers(places, program);
        final Set<String> kinds = new TreeSet<>();
        final Set<String> outside = outside(places, program);
        places.solver()
                .getCallGraph()
                .edges()
                .forEach((Edge<CSCallSite, CSMethod> edge) -> kinds.add(places.kind(edge)));
        final List<String> kindIds = List.copyOf(kinds);
        final Map<CSMethod, Integer> numbers = new HashMap<>();
        places.nodes().keySet().forEach(node -> numbers.put(node, methods.get(CallGraphDump.key(node.getMethod()))));
        final Written written;
        try (RawFacts2.Sink out = new RawFacts2.Sink(directory, "calls")) {
            written = new Written(out, places, numbers, kindIds);
            out.varint(program.size());
            out.varint(outside.size());
            for (final String key : outside) {
                out.text(key);
            }
            out.varint(kindIds.size());
            for (final String kind : kindIds) {
                out.text(kind);
            }
            out.varint(places.methods().size());
            for (final Map.Entry<String, List<RawPlaces.Node>> method :
                    places.methods().entrySet()) {
                out.varint(Objects.requireNonNull(methods.get(method.getKey())));
                out.varint(method.getValue().size());
                for (final RawPlaces.Node node : method.getValue()) {
                    written.node(node);
                }
            }
            out.end();
        }
        counts.put("call-edges", written.edges);
        counts.put("call-sites", written.sites);
        counts.put("call-sets", (long) written.sets.size());
        starts(directory, places, counts);
        step.end();
    }

    private static void starts(final Path directory, final RawPlaces places, final Map<String, Long> counts)
            throws IOException {
        final Set<CSMethod> entries = new HashSet<>();
        places.solver().getCallGraph().entryMethods().forEach(entries::add);
        final List<String> rows = new ArrayList<>();
        places.methods().forEach((key, nodes) -> {
            for (final RawPlaces.Node node : nodes) {
                final boolean isCalled = node.method().getEdgeCount() > 0;
                final String why = node.method().getMethod().isStaticInitializer()
                        ? "class-start"
                        : entries.contains(node.method()) ? "entry" : isCalled ? null : "unknown";
                if (why != null) {
                    // for a class start every plugin that asked for it: ClassInitializer for a statement or an entry of
                    // the code
                    final String starters = !why.equals("class-start")
                            ? ""
                            : Objects.requireNonNull(places.solver().getPluginFlows())
                                    .startersOf(node.method().getMethod().getDeclaringClass())
                                    .stream()
                                    .map(Class::getSimpleName)
                                    .collect(Collectors.joining(","));
                    rows.add(key + "\t" + node.context() + "\t" + why + "\t" + (isCalled ? "called" : "-") + "\t"
                            + (starters.isEmpty() ? "-" : starters));
                }
            }
        });
        RawFacts2.lines(directory, "starts", rows);
        counts.put("starts", (long) rows.size());
    }
}
