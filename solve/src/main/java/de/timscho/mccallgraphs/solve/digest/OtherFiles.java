package de.timscho.mccallgraphs.solve.digest;

import de.timscho.mccallgraphs.solve.digest.FlowRows.Assignment;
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
import org.jspecify.annotations.Nullable;

/** What the other files of a solve say about the calls that have a hub. */
final class OtherFiles {

    private static final Set<String> ORDINARY = Set.of("virtual", "interface", "special", "static");
    private static final Pattern SPACE = Pattern.compile("[ \\t\\n\\r\\f\\x0B]+");
    private static final Pattern PARAMETERS = Pattern.compile(" params=\\[([-\\d,]*)\\]");
    private static final Pattern RETURNS = Pattern.compile(" returns=\\[([-\\d,]*)\\]");
    private static final Pattern END_OF_PART = Pattern.compile("# end \\d+ \\d+ (next|last)");
    private static final Signature NOTHING = new Signature(List.of(), List.of());

    private final Path folder;
    private final Map<Call, Longs> edges = new HashMap<>();
    private final BitSet callers = new BitSet();
    private final List<long[]> targets = new ArrayList<>();
    private final Map<String, Integer> methods = new HashMap<>();
    private final Map<Integer, Signature> signatures = new HashMap<>();
    private final Map<Call, Place> places = new HashMap<>();
    private final Set<Assignment> assigned = new HashSet<>();

    /**
     * The variables of a method that take its arguments and hold its results.
     *
     * @param parameters the numbers of the ones
     * @param returned the numbers of the others
     */
    record Signature(List<Integer> parameters, List<Integer> returned) {}

    /**
     * What the code has at a call.
     *
     * @param result the variable for the result, -1 if there is none
     * @param base the object it is called on, -1 if there is none
     * @param arguments the variables passed
     */
    record Place(int result, int base, List<Integer> arguments) {}

    OtherFiles(final Path folder, final List<Relay> relays) {
        this.folder = folder;
        for (final Relay relay : relays) {
            this.edges.computeIfAbsent(relay.hub().call(), call -> new Longs());
            this.callers.set(relay.hub().call().caller());
        }
    }

    /** Reads the call edges of the calls that have a hub. */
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
            final int method = in.next();
            for (int contexts = in.next(); contexts > 0; contexts--) {
                final int context = in.next();
                for (int calls = in.next(); calls > 0; calls--) {
                    final int statement = in.next() - 1;
                    final String added =
                            statement < 0 ? SPACE.matcher(in.text()).replaceAll("_") : "";
                    final int list = in.next();
                    if (list == this.targets.size()) {
                        this.targets.add(readTargets(in, isOrdinary));
                    }
                    final @Nullable Longs found = this.callers.get(method)
                            ? this.edges.get(new Call(method, Math.max(statement, 0), added))
                            : null;
                    if (found != null) {
                        found.add((long) context << Integer.SIZE | list);
                    }
                }
            }
        }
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

    /** Reads the arguments and results of the calls with a hub, and the signatures of all methods. */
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

    Map<String, Integer> methods() {
        return this.methods;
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
