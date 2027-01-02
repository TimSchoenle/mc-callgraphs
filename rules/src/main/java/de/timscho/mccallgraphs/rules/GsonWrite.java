package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Which accessors Gson's reflective write really runs. The solve lets it run the accessors of every record, as it does
 * not follow the class of the value through Gson. Here the classes that can be written are found from the values the
 * program hands over, and the other accessors are marked. Rows:
 *
 * <ul>
 *   <li>{@code limit}, what this rule did not ask, {@code -}, {@code gson-write}: first
 *   <li>{@code ruled-out-call}, the place of the call, the method that does not run there, {@code gson-write}: in all
 *       contexts of the caller, and also for each call of a method that is ruled out
 *   <li>{@code ruled-out-method}, the method, {@code gson-write}: what only such calls reach
 * </ul>
 *
 * <p>Nothing is taken away; a reader decides by the mark.
 */
final class GsonWrite {
    static final String NAME = "gson-write";

    private final RawResult raw;
    private final GsonCalls gson;
    private final Graph graph;
    private final Set<String> limits = new LinkedHashSet<>();
    private final List<String> notes = new ArrayList<>();

    private GsonWrite(final RawResult raw, final GsonCalls gson) throws IOException {
        this.raw = raw;
        this.gson = gson;
        this.graph = raw.graph();
    }

    static RuleAnswer answer(final RawResult raw, final ProgramFiles files) throws IOException {
        final GsonCalls gson = new GsonCalls(raw);
        if (gson.write() < 0) {
            return new RuleAnswer(
                    NAME, RuleAnswer.DONE, List.of(), List.of("the program has no Gson that writes by reflection"));
        }
        final GsonWrite rule = new GsonWrite(raw, gson);
        try {
            final List<String> named = ReflectiveUses.named(raw, gson);
            final List<String> rows = new ArrayList<>(rule.marks(rule.records(files)));
            rows.addAll(
                    0,
                    rule.limits.stream()
                            .map(one -> "limit\t" + one + "\t-\t" + NAME)
                            .toList());
            rule.notes.add(named.size() + " named");
            rule.notes.addAll(named);
            return new RuleAnswer(NAME, named.isEmpty() ? RuleAnswer.DONE : RuleAnswer.NAMED, rows, rule.notes);
        } catch (final StandsDownException e) {
            return new RuleAnswer(
                    NAME, RuleAnswer.STANDS_DOWN, List.of(NAME + "\t-\tstands down: " + e.reason()), rule.notes);
        }
    }

    /** The records that can be written. A collection can hold more than it declares; then its classes count as well. */
    private Set<String> records(final ProgramFiles files) throws IOException, StandsDownException {
        final Map<WrittenTypes.Seed, String> seeds = WrittenValues.find(this.raw, this.gson);
        seeds.forEach((seed, source) -> this.notes.add("start " + seed.text() + " from " + source));
        final ClassFiles classFiles = ClassFiles.of(files, this.raw.classes());
        final WrittenTypes.Finder finder = new WrittenTypes.Finder(this.raw.classes(), classFiles);
        final Set<WrittenTypes.Seed> all = new TreeSet<>(seeds.keySet());
        final Map<String, Boolean> settled = new HashMap<>();
        while (true) {
            final WrittenTypes types = finder.from(all);
            final Map<HeldElements.Element, Set<String>> foreign = HeldElements.foreign(this.raw, types.containers());
            final Map<String, Set<String>> open = new TreeMap<>();
            foreign.values()
                    .forEach(fields -> fields.stream()
                            .filter(field -> !settled.containsKey(field))
                            .forEach(field -> open.put(field, types.containers().getOrDefault(field, Set.of()))));
            if (!open.isEmpty()) {
                final CollectionFields.Answer answer = CollectionFields.ask(this.raw, classFiles, open);
                settled.putAll(answer.settled());
                this.limits.addAll(answer.limits());
                this.notes.addAll(answer.notes());
            }
            final Set<WrittenTypes.Seed> more = new HashSet<>();
            foreign.forEach((element, fields) -> {
                if (fields.stream().anyMatch(field -> !settled.getOrDefault(field, false))) {
                    more.add(new WrittenTypes.Seed(
                            HeldElements.EXACT.contains(element.kind())
                                    ? WrittenTypes.Seed.Kind.EXACT
                                    : WrittenTypes.Seed.Kind.OR_BELOW,
                            element.type()));
                }
            });
            if (more.stream().anyMatch(one -> one.name().equals("java/lang/Object") && !all.contains(one))) {
                throw new StandsDownException("a collection holds an Object of no known class");
            }
            if (!all.addAll(more)) {
                this.notes.addAll(types.rows());
                this.notes.add(types.size() + " classes, " + types.records().size() + " records");
                return types.records();
            }
        }
    }

    private List<String> marks(final Set<String> records) throws IOException, StandsDownException {
        final int site = this.site();
        final Set<Integer> targets = new HashSet<>();
        for (final long call : this.graph.calls(this.gson.write())) {
            if (Graph.statement(call) == site) {
                this.graph.targets(Graph.setOf(call), targets::add);
            }
        }
        final Set<String> names = new HashSet<>();
        targets.forEach(target -> names.add(this.graph.key(target)));
        final Set<String> staying = Accessors.staying(names, records);
        final Set<Integer> stay = new HashSet<>(targets);
        stay.removeIf(target -> !staying.contains(this.graph.key(target)));
        final Set<String> starts = this.raw.starts();
        final Set<Integer> gone = this.reached(starts, site, targets);
        gone.removeAll(this.reached(starts, site, stay));
        final Set<String> rows = new TreeSet<>();
        final Body write = this.raw.code().find(GsonCalls.WRITE);
        if (write == null) {
            throw new IOException("the write of a field has no code");
        }
        for (final int target : targets) {
            if (!stay.contains(target)) {
                rows.add(this.ruledOut(GsonCalls.WRITE, place(write, site), target));
            }
        }
        for (final int method : gone) {
            rows.add("ruled-out-method\t" + this.graph.key(method) + "\t" + NAME);
            this.callsOf(method, rows);
        }
        this.notes.add("targets " + targets.size() + ", stay " + stay.size() + ", methods marked " + gone.size());
        return List.copyOf(rows);
    }

    /** The one statement of the write that runs the accessor. */
    private int site() throws IOException {
        final ClassTable classes = this.raw.classes();
        final Set<Integer> sites = new HashSet<>();
        for (final long call : this.graph.calls(this.gson.write())) {
            this.graph.edges(Graph.setOf(call), (target, kind) -> {
                final String method = this.graph.key(target);
                if ((kind.equals("ReflectiveCallEdge") && method.startsWith(GsonCalls.GSON))
                        || classes.isRecord(method.substring(0, method.indexOf('#')))) {
                    sites.add(Graph.statement(call));
                }
            });
        }
        if (sites.size() != 1) {
            throw new IOException("the write of a field has " + sites.size() + " calls of an accessor");
        }
        return sites.iterator().next();
    }

    /** All that runs if the call of the accessor runs these methods only. */
    private Set<Integer> reached(final Set<String> starts, final int site, final Set<Integer> targets) {
        final Set<Integer> seen = new HashSet<>();
        final Deque<Integer> todo = new ArrayDeque<>();
        for (final int caller : this.graph.callers()) {
            if (starts.contains(this.graph.key(caller))) {
                seen.add(caller);
                todo.push(caller);
            }
        }
        while (!todo.isEmpty()) {
            final int one = todo.pop();
            final boolean isWrite = one == this.gson.write();
            for (final long call : this.graph.calls(one)) {
                if (!isWrite || Graph.statement(call) != site) {
                    this.graph.targets(Graph.setOf(call), target -> enter(target, seen, todo));
                }
            }
            if (isWrite) {
                targets.forEach(target -> enter(target, seen, todo));
            }
        }
        return seen;
    }

    private static void enter(final int method, final Set<Integer> seen, final Deque<Integer> todo) {
        if (seen.add(method)) {
            todo.push(method);
        }
    }

    /** Where a method does not run, its calls do not happen either. */
    private void callsOf(final int method, final Set<String> rows) throws IOException {
        if (this.graph.calls(method).length == 0) {
            return;
        }
        final String key = this.graph.key(method);
        final Body body = this.raw.code().find(key);
        if (body == null) {
            throw new IOException("a method with calls and without code");
        }
        for (final long call : this.graph.calls(method)) {
            final String place = place(body, Graph.statement(call));
            this.graph.targets(Graph.setOf(call), target -> rows.add(this.ruledOut(key, place, target)));
        }
    }

    private String ruledOut(final String caller, final String place, final int target) {
        return "ruled-out-call\t" + caller + "[" + place + "]\t" + this.graph.key(target) + "\t" + NAME;
    }

    private static String place(final Body body, final int statement) throws IOException {
        for (final Row call : body.calls()) {
            if (call.statement() == statement) {
                return call.place();
            }
        }
        throw new IOException("a call at no statement of its own, which no mark can name");
    }
}
