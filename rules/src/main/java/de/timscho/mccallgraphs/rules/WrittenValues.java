package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The classes of the values the program hands to Gson. Each value is followed back to where its class is known: a new
 * object, a cast, a field, the result of a call, or a parameter that is declared with more than Object.
 */
final class WrittenValues {
    private final RawResult raw;
    private final GsonCalls gson;
    private final Graph graph;
    private final ClassTable classes;
    private final Set<String> starts;
    private final Set<Place> asked = new HashSet<>();

    /** Each class with the place where it was found. */
    private final Map<WrittenTypes.Seed, String> seeds = new TreeMap<>();

    private Map<String, Set<Given>> wanted = new LinkedHashMap<>();

    /** An argument to look at: of the call at a statement, which runs a method directly or as a function. */
    private record Given(int statement, int argument, String callee, boolean isFunction) {}

    private WrittenValues(final RawResult raw, final GsonCalls gson) throws IOException {
        this.raw = raw;
        this.gson = gson;
        this.graph = raw.graph();
        this.classes = raw.classes();
        this.starts = raw.starts();
    }

    static Map<WrittenTypes.Seed, String> find(final RawResult raw, final GsonCalls gson)
            throws IOException, StandsDownException {
        final WrittenValues values = new WrittenValues(raw, gson);
        for (final Map.Entry<Integer, Set<GsonCalls.Entry>> one : gson.entries().entrySet()) {
            final String callee = values.graph.key(one.getKey());
            for (final int argument : gson.values(callee)) {
                for (final GsonCalls.Entry entry : one.getValue()) {
                    values.want(callee, argument, entry);
                }
            }
        }
        while (!values.wanted.isEmpty()) {
            final Map<String, Set<Given>> now = values.wanted;
            values.wanted = new LinkedHashMap<>();
            for (final Map.Entry<String, Set<Given>> one : now.entrySet()) {
                final Body body = raw.code().find(one.getKey());
                if (body == null) {
                    throw new StandsDownException("no code of " + one.getKey());
                }
                for (final Given given : one.getValue()) {
                    values.follow(body, values.argument(body, given));
                }
            }
        }
        if (values.seeds.isEmpty()) {
            throw new StandsDownException("no value at all is written by reflection; is this the right Gson?");
        }
        return values.seeds;
    }

    private void want(final String callee, final int argument, final GsonCalls.Entry entry) throws StandsDownException {
        final boolean isFunction = entry.kind().equals(GsonCalls.LAMBDA);
        final String caller = this.graph.key(entry.caller());
        if (!entry.isRegular() && !isFunction) {
            throw new StandsDownException(caller + " calls " + callee + " by " + entry.kind());
        }
        this.want(caller, new Given(entry.statement(), argument, callee, isFunction));
    }

    private void want(final String caller, final Given given) throws StandsDownException {
        if (given.statement < 0) {
            throw new StandsDownException(caller + " calls " + given.callee + " at no statement of its own");
        }
        this.wanted.computeIfAbsent(caller, _ -> new LinkedHashSet<>()).add(given);
    }

    private void askCallers(final String method, final int argument) throws StandsDownException {
        if (this.starts.contains(method)) {
            throw new StandsDownException(
                    method + " is also started without a call, so its callers do not tell argument " + argument);
        }
        final int number = this.graph.find(method);
        boolean isCalled = false;
        for (final int caller : this.graph.callers()) {
            for (final long call : this.graph.calls(caller)) {
                final boolean[] has = {false};
                this.graph.targets(Graph.setOf(call), target -> has[0] |= target == number);
                if (has[0]) {
                    isCalled = true;
                    this.want(this.graph.key(caller), new Given(Graph.statement(call), argument, method, false));
                }
            }
        }
        if (!isCalled) {
            throw new StandsDownException("nobody calls " + method);
        }
    }

    /** The variable that is handed over. */
    private String argument(final Body body, final Given given) throws StandsDownException {
        final String place = body.key() + "[" + given.statement + "]";
        final List<Row> calls = body.calls().stream()
                .filter(row -> row.statement() == given.statement)
                .toList();
        if (calls.size() != 1 || calls.getFirst().cell(6).indexOf('#') < 0) {
            throw new StandsDownException(place + " is no plain call");
        }
        final Row call = calls.getFirst();
        final List<String> variables = call.arguments();
        int argument = given.argument;
        if (given.isFunction) { // what the function object holds comes first, what this call gives last
            argument += variables.size() - Types.parameters(given.callee).size();
        } else if (!call.cell(7).equals(given.callee.substring(given.callee.indexOf('(')))) {
            argument = -1;
        }
        if (argument < 0 || argument >= variables.size()) {
            throw new StandsDownException(place + " does not call " + given.callee + " with its own arguments");
        }
        return variables.get(argument);
    }

    private void follow(final Body body, final String first) throws IOException, StandsDownException {
        final Deque<String> todo = new ArrayDeque<>(List.of(first));
        final Set<String> seen = new HashSet<>();
        while (!todo.isEmpty()) {
            final String variable = todo.pop();
            if (!seen.add(variable)) {
                continue;
            }
            final String source = body.key() + " v" + variable;
            final boolean isSelf = variable.equals(body.self());
            final int parameter = body.parameters().indexOf(variable);
            if (isSelf) {
                this.take(body.owner(), false, source);
            }
            if (parameter >= 0) {
                this.parameter(body, parameter, source);
            }
            final List<Row> made = body.made(variable);
            if (parameter < 0 && !isSelf && made.isEmpty()) {
                throw new StandsDownException("nothing defines " + source);
            }
            for (final Row row : made) {
                if (row.kind() == '=') {
                    todo.push(row.cell(4));
                } else {
                    this.made(row, source);
                }
            }
        }
    }

    private void parameter(final Body body, final int parameter, final String source) throws StandsDownException {
        final String name = Types.plain(Types.parameters(body.key()).get(parameter));
        if (!name.equals("java/lang/Object")) {
            this.take(name, false, source);
        } else if (this.asked.add(new Place(body.key(), parameter))) {
            this.askCallers(body.key(), parameter);
        }
    }

    private void made(final Row row, final String source) throws IOException, StandsDownException {
        if (row.kind() == 'N') {
            this.take(row.cell(4).replace('.', '/'), true, source);
        } else if (row.kind() == 'K') {
            this.take(row.cell(5).replace('.', '/'), false, source);
        } else if (row.kind() == 'L') {
            final String field = this.raw.fields().get(row.number(3));
            final String name = Types.plain(field.substring(field.indexOf(':') + 1));
            if (this.classes.isCollection(name)) {
                this.seeds.putIfAbsent(new WrittenTypes.Seed(WrittenTypes.Seed.Kind.FIELD, field), source);
            } else {
                this.take(name, false, source);
            }
        } else if (row.isCall() && !row.isDynamic()) {
            this.take(Types.plainResult(row.cell(7)), false, source);
        } else if (row.isText()) {
            this.take("java/lang/String", true, source);
        } else {
            throw new StandsDownException("the class of " + source + " is not read from a row " + row.kind());
        }
    }

    private void take(final String name, final boolean isExact, final String source) throws StandsDownException {
        if (name.startsWith("[") || name.endsWith("]")) {
            throw new StandsDownException("an array is written: " + name + " at " + source);
        }
        if (name.equals("java/lang/Object")) {
            throw new StandsDownException("a value of the type Object at " + source);
        }
        if (this.classes.isCollection(name)) {
            throw new StandsDownException("a collection whose elements no field declares: " + name + " at " + source);
        }
        if (!this.gson.isTree(name)) {
            this.seeds.putIfAbsent(
                    new WrittenTypes.Seed(
                            isExact ? WrittenTypes.Seed.Kind.EXACT : WrittenTypes.Seed.Kind.OR_BELOW, name),
                    source);
        }
    }
}
