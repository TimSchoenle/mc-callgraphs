package de.timscho.mccallgraphs.solve.digest;

import de.timscho.mccallgraphs.solve.digest.FlowRows.Assignment;
import de.timscho.mccallgraphs.solve.digest.NamedFlows.Flow;
import de.timscho.mccallgraphs.solve.digest.Relay.Call;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** What the other files of a solve say about the calls that have a hub or may give a flow with a name. */
final class OtherFiles {

    private static final Set<String> ORDINARY = Set.of("virtual", "interface", "special", "static");
    private static final Pattern SPACE = Pattern.compile("[ \\t\\n\\r\\f\\x0B]+");
    private static final Pattern PARAMETERS = Pattern.compile(" params=\\[([-\\d,]*)\\]");
    private static final Pattern RETURNS = Pattern.compile(" returns=\\[([-\\d,]*)\\]");
    private static final Pattern END_OF_PART = Pattern.compile("# end \\d+ \\d+ (next|last)");
    private static final Signature NOTHING = new Signature(List.of(), List.of());

    private final Path folder;
    private final NamedFlows named;
    private final Map<Call, Longs> edges = new HashMap<>();
    private final BitSet callers = new BitSet();
    private final List<long[]> targets = new ArrayList<>();
    private final Map<String, Integer> methods = new HashMap<>();
    private final Map<Integer, Signature> signatures = new HashMap<>();
    private final Map<Call, Place> places = new HashMap<>();
    private final Set<Assignment> assigned = new HashSet<>();
    private final Map<Variable, Set<String>> casts = new HashMap<>();

    /**
     * The variables of a method that take its arguments and hold its results.
     *
     * @param parameters the numbers of the ones
     * @param returned the numbers of the others
     */
    record Signature(List<Integer> parameters, List<Integer> returned) {}

    /**
     * A variable of a method, in whatever context.
     *
     * @param method the number of the method
     * @param number the number of the variable
     */
    record Variable(int method, int number) {}

    /**
     * What the code has at a call.
     *
     * @param result the variable for the result, -1 if there is none
     * @param base the object it is called on, -1 if there is none
     * @param arguments the variables passed
     */
    record Place(int result, int base, List<Integer> arguments) {}

    OtherFiles(final Path folder, final List<Relay> relays, final NamedFlows named) {
        this.folder = folder;
        this.named = named;
        named.callers().forEach(this.callers::set);
        for (final Relay relay : relays) {
            this.edges.computeIfAbsent(relay.hub().call(), call -> new Longs());
            this.callers.set(relay.hub().call().caller());
        }
    }

    /** Reads the call edges of the calls that have a hub or join the ends of a flow with a name. */
    void readCalls() throws IOException {
        final Numbers in = new Numbers(this.folder.resolve("calls.bin.gz"));
        in.next();
        for (int left = in.next(); left > 0; left--) {
            in.text();
        }
        final boolean[] isOrdinary = new boolean[in.next()];
        for (int kind = 0; kind < isOrdinary.length; kind++) {
            isOrdinary[kind] = ORDINARY.contains(in.text());
        }
        for (int left = in.next(); left > 0; left--) {
            this.readCaller(in, isOrdinary);
        }
    }

    private void readCaller(final Numbers in, final boolean[] isOrdinary) throws IOException {
        final int method = in.next();
        final Set<Integer> callees = this.named.callees(method);
        final Map<Integer, Boolean> joining = new HashMap<>();
        for (int contexts = in.next(); contexts > 0; contexts--) {
            final int context = in.next();
            for (int calls = in.next(); calls > 0; calls--) {
                final int statement = in.next() - 1;
                final String added = statement < 0 ? SPACE.matcher(in.text()).replaceAll("_") : "";
                final int list = in.next();
                if (list == this.targets.size()) {
                    this.targets.add(readTargets(in, isOrdinary));
                }
                if (this.callers.get(method)) {
                    final boolean isJoining =
                            statement >= 0 && joining.computeIfAbsent(list, one -> this.joins(one, callees));
                    this.edge(
                            new Call(method, Math.max(statement, 0), added),
                            isJoining,
                            (long) context << Integer.SIZE | list);
                }
            }
        }
    }

    /** Keeps the edge if the call has a hub or joins the ends of a flow with a name. */
    private void edge(final Call call, final boolean isJoining, final long contextAndList) {
        if (isJoining) {
            this.edges.computeIfAbsent(call, one -> new Longs());
        }
        final @Nullable Longs found = this.edges.get(call);
        if (found != null) {
            found.add(contextAndList);
        }
    }

    private boolean joins(final int list, final Set<Integer> callees) {
        return !callees.isEmpty()
                && Arrays.stream(this.targets.get(list)).anyMatch(node -> callees.contains(Spot.method(node)));
    }

    private static long[] readTargets(final Numbers in, final boolean[] isOrdinary) throws IOException {
        final Longs found = new Longs();
        int callee = 0;
        for (int left = in.next(); left > 0; left--) {
            callee += in.next();
            final int context = in.next();
            if (isOrdinary[in.next()]) {
                found.add(Spot.of(callee, 0, context));
            }
        }
        return found.distinct();
    }

    /** Reads the arguments and results of the same calls, and the signatures of all methods. */
    void readCode() throws IOException {
        try (Rows rows = new Rows(this.folder.resolve("methods.txt.gz"))) {
            rows.next();
            for (String row = rows.next(); row != null; row = rows.next()) {
                this.methods.put(row.split("\t", 2)[0], this.methods.size());
            }
        }
        boolean hasNext = this.readCode("code.txt.gz");
        for (int part = 2; hasNext; part++) {
            hasNext = this.readCode("code-" + part + ".txt.gz");
        }
    }

    /**
     * Reads one part of the code.
     *
     * @return whether another part follows; the last line of each part says so
     */
    private boolean readCode(final String name) throws IOException {
        String last = "";
        try (Rows rows = new Rows(this.folder.resolve(name))) {
            int method = -1;
            for (String row = rows.next(); row != null; row = rows.next()) {
                last = row;
                if (row.startsWith("M ")) {
                    method = this.methods.getOrDefault(row.split(" ", 3)[1], -1);
                    if (method >= 0) {
                        this.signatures.put(method, new Signature(variables(PARAMETERS, row), variables(RETURNS, row)));
                    }
                } else if (method >= 0 && this.callers.get(method)) {
                    this.statement(method, row);
                }
            }
        }
        final Matcher end = END_OF_PART.matcher(last);
        if (!end.matches()) {
            throw new IOException("the last line is missing in " + name);
        }
        return end.group(1).equals("next");
    }

    private static List<Integer> variables(final Pattern pattern, final String row) throws IOException {
        final Matcher matcher = pattern.matcher(row);
        if (!matcher.find()) {
            throw new IOException("a method without its variables");
        }
        return Rows.numbers(matcher.group(1)).boxed().toList();
    }

    private void statement(final int method, final String row) {
        if (row.startsWith("I ")) {
            final String[] cells = row.split(" ", 7);
            final Call call = new Call(method, Integer.parseInt(cells[1].split("@", 2)[0]), "");
            if (this.edges.containsKey(call)) {
                this.places.put(
                        call,
                        new Place(
                                Integer.parseInt(cells[3]),
                                Integer.parseInt(cells[4]),
                                Rows.numbers(cells[5].substring(1, cells[5].length() - 1))
                                        .boxed()
                                        .toList()));
            }
        } else if (row.startsWith("= ")) {
            final String[] cells = row.split(" ", -1);
            this.assigned.add(new Assignment(method, Integer.parseInt(cells[4]), Integer.parseInt(cells[3])));
        } else if (row.startsWith("K ")) {
            final String[] cells = row.split(" ", -1);
            this.casts
                    .computeIfAbsent(new Variable(method, Integer.parseInt(cells[4])), one -> new HashSet<>())
                    .add("type:" + cells[5]);
        }
    }

    @Nullable
    Place place(final Call call) {
        return this.places.get(call);
    }

    Signature signature(final int method) {
        return this.signatures.getOrDefault(method, NOTHING);
    }

    boolean isAssigned(final Assignment assignment) {
        return this.assigned.contains(assignment);
    }

    /** The types a variable is cast to, each as the filter of a flow names it. */
    Map<Variable, Set<String>> casts() {
        return this.casts;
    }

    Map<String, Integer> methods() {
        return this.methods;
    }

    /** The flows with a name that an ordinary call edge gives as well, with the same variables and contexts. */
    Set<Flow> given() throws IOException {
        final Set<Flow> asked = new HashSet<>();
        this.named.rows().forEach(row -> asked.add(row.flow()));
        final Set<Flow> found = new HashSet<>();
        for (final Map.Entry<Call, Longs> edge : this.edges.entrySet()) {
            final Call call = edge.getKey();
            final @Nullable Place place = this.places.get(call);
            final Set<Integer> callees = this.named.callees(call.caller());
            if (place == null || callees.isEmpty()) {
                continue;
            }
            for (int index = 0; index < edge.getValue().size(); index++) {
                final long one = edge.getValue().get(index);
                final long caller = Spot.of(call.caller(), 0, (int) (one >>> Integer.SIZE));
                for (final long node : this.targets.get((int) one)) {
                    if (callees.contains(Spot.method(node))) {
                        this.flows(caller, place, node).filter(asked::contains).forEach(found::add);
                    }
                }
            }
        }
        return found;
    }

    /** All flows of a call edge: its arguments into the parameters, and what the target returns into the result. */
    private Stream<Flow> flows(final long caller, final Place place, final long node) {
        final Signature signature = this.signature(Spot.method(node));
        final Stream<Flow> results = place.result() < 0
                ? Stream.empty()
                : signature.returned().stream()
                        .map(variable -> new Flow(Spot.at(node, variable), Spot.at(caller, place.result())));
        final Stream<Flow> passed =
                signature.parameters().size() == place.arguments().size()
                        ? IntStream.range(0, place.arguments().size())
                                .mapToObj(index -> new Flow(
                                        Spot.at(caller, place.arguments().get(index)),
                                        Spot.at(node, signature.parameters().get(index))))
                        : Stream.empty();
        return Stream.concat(results, passed);
    }

    /** In how many of the contexts the call has no ordinary call edge to each of the targets. */
    long notLinked(final Call call, final Set<Integer> contexts, final long[] wanted) {
        final Longs found = this.edges.getOrDefault(call, new Longs());
        final Map<Integer, Set<Integer>> reached = new HashMap<>();
        for (int index = 0; index < found.size(); index++) {
            final int context = (int) (found.get(index) >>> Integer.SIZE);
            if (contexts.contains(context)) {
                reached.computeIfAbsent(context, one -> new HashSet<>()).add((int) found.get(index));
            }
        }
        final Map<Set<Integer>, Boolean> judged = new HashMap<>();
        return contexts.stream()
                .filter(context -> !judged.computeIfAbsent(
                        reached.getOrDefault(context, Set.of()), lists -> this.holdsAll(lists, wanted)))
                .count();
    }

    private boolean holdsAll(final Set<Integer> lists, final long[] wanted) {
        return Arrays.stream(wanted)
                .allMatch(target ->
                        lists.stream().anyMatch(list -> Arrays.binarySearch(this.targets.get(list), target) >= 0));
    }
}
