package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Handles that native code runs later: every reached call of {@code Linker#upcallStub} that has neither an edge of the
 * solver's plug-in for it nor a mark. That plug-in reads the jars of the program only, not the runtime's own classes. No
 * class is named here, so a new use in another release gets its row by itself.
 *
 * <p>Rows: {@code M <method>}, then {@code <place> call by-function * <functions native code may run, or ?>}. The
 * functions are found by the texts that go into the handle, followed back through the method's own calls, and through a
 * parameter to all callers. A name counts if the class that looks it up has a method with it, so a row can name too
 * many, but it has {@code ?} if no text is found.
 */
final class NativeHandles {
    static final String NAME = "native-handles";

    private static final String STUB = "#upcallStub";
    private static final String BY_PLUGIN = "Edge:UpcallPlugin";

    private final RawResult raw;
    private final Map<String, Body> bodies = new TreeMap<>();

    /** For each class its methods, by their name alone. */
    private final Map<String, Map<String, Set<String>>> methods = new HashMap<>();

    private record Found(Set<String> texts, Set<String> classes) {}

    private NativeHandles(final RawResult raw) {
        this.raw = raw;
    }

    static RuleAnswer answer(final RawResult raw) throws IOException {
        return new NativeHandles(raw).answer();
    }

    private RuleAnswer answer() throws IOException {
        this.keep(Set.of());
        final Map<String, List<Row>> stubs = new TreeMap<>();
        final Set<String> makers = new HashSet<>();
        for (final Body body : this.bodies.values()) {
            stubs.put(
                    body.key(),
                    body.calls().stream().filter(NativeHandles::isStub).toList());
            makers.add(body.name().replace('/', '.'));
        }
        this.keep(makers);
        for (final String method : this.raw.methods().keySet()) {
            final int end = method.indexOf('#');
            this.methods
                    .computeIfAbsent(method.substring(0, end), _ -> new HashMap<>())
                    .computeIfAbsent(method.substring(end + 1, method.indexOf('(')), _ -> new TreeSet<>())
                    .add(method);
        }
        final List<String> rows = new ArrayList<>();
        int entered = 0;
        int unnamed = 0;
        for (final Map.Entry<String, List<Row>> one : stubs.entrySet()) {
            final List<String> ofMethod = new ArrayList<>();
            for (final Row stub : one.getValue()) {
                if (this.isAnswered(one.getKey(), stub.statement())) {
                    entered++;
                    continue;
                }
                final Set<String> runs = this.functions(one.getKey(), stub);
                unnamed += runs.isEmpty() ? 1 : 0;
                ofMethod.add(stub.place() + " call by-function * " + (runs.isEmpty() ? "?" : String.join(",", runs)));
            }
            if (!ofMethod.isEmpty()) {
                rows.add("M " + one.getKey());
                rows.addAll(ofMethod);
            }
        }
        return new RuleAnswer(
                NAME,
                unnamed == 0 ? RuleAnswer.DONE : RuleAnswer.NAMED,
                rows,
                List.of("answered by the solve " + entered + ", without a name " + unnamed));
    }

    private static boolean isStub(final Row row) {
        return row.isCall() && row.cell(6).endsWith(STUB);
    }

    /** Keeps the bodies with a stub, and those that call one of these methods. */
    private void keep(final Set<String> called) throws IOException {
        final Code code = this.raw.code();
        for (int i = 0; i < code.size(); i++) {
            final int number = i;
            if (code.has(i, STUB) || called.stream().anyMatch(one -> code.has(number, " " + one + " "))) {
                final Body body = code.body(i);
                if (body.calls().stream().anyMatch(row -> isStub(row) || called.contains(row.cell(6)))) {
                    this.bodies.put(body.key(), body);
                }
            }
        }
    }

    /** Whether the solve follows the call, or marks it itself. */
    private boolean isAnswered(final String method, final int statement) throws IOException {
        for (final List<String> mark : this.raw.marks().of(method).calls()) {
            if (Marks.statement(mark) == statement) {
                return true;
            }
        }
        final Graph graph = this.raw.graph();
        final Set<String> kinds = new HashSet<>();
        for (final long call : graph.calls(graph.find(method))) {
            if (Graph.statement(call) == statement) {
                graph.edges(Graph.setOf(call), (_, kind) -> kinds.add(kind));
            }
        }
        return kinds.contains(BY_PLUGIN);
    }

    private Set<String> functions(final String method, final Row stub) {
        final Found found = new Found(new HashSet<>(), new HashSet<>());
        this.follow(method, stub.arguments().getFirst(), found, new HashSet<>());
        found.classes.add(method.substring(0, method.indexOf('#')));
        final Set<String> runs = new TreeSet<>();
        for (final String owner : found.classes) {
            for (final String text : found.texts) {
                runs.addAll(this.methods.getOrDefault(owner, Map.of()).getOrDefault(text, Set.of()));
            }
        }
        return runs;
    }

    /** Collects the texts and classes that go into a value. */
    private void follow(final String method, final String variable, final Found found, final Set<Place> seen) {
        final Body body = this.bodies.get(method);
        if (body == null || !seen.add(Place.of(method, variable))) {
            return;
        }
        final int parameter = body.parameters().indexOf(variable);
        if (parameter >= 0) {
            this.followCallers(body, parameter, found, seen);
        }
        for (final Row row : body.rows()) {
            if (row.is("=KVYI") && row.cell(3).equals(variable)) {
                this.followRow(method, row, found, seen);
            }
        }
    }

    private void followCallers(final Body body, final int parameter, final Found found, final Set<Place> seen) {
        final String called = body.name().replace('/', '.');
        for (final Body caller : this.bodies.values()) {
            for (final Row call : caller.calls()) {
                if (call.cell(6).equals(called) && call.cell(7).equals(body.descriptor())) {
                    this.follow(caller.key(), call.arguments().get(parameter), found, seen);
                }
            }
        }
    }

    private void followRow(final String method, final Row row, final Found found, final Set<Place> seen) {
        if (row.isText()) {
            found.texts.add(String.join(" ", row.from(4)).replaceAll("^\"+|\"+$", ""));
        } else if (row.kind() == 'Y') {
            found.classes.add(row.cell(4).replace('.', '/'));
        } else if (row.kind() != 'V') {
            final List<String> from = new ArrayList<>(List.of(row.cell(4)));
            if (row.isCall()) {
                from.addAll(row.arguments());
            }
            from.removeIf(one -> one.equals(Row.NONE) || one.equals("null"));
            from.forEach(one -> this.follow(method, one, found, seen));
        }
    }
}
