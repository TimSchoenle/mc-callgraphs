package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis;
import pascal.taie.analysis.pta.plugin.reflection.UnresolvedReflection;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.ArrayAccess;
import pascal.taie.ir.exp.InstanceFieldAccess;
import pascal.taie.ir.exp.InvokeDynamic;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.NullLiteral;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.AssignLiteral;
import pascal.taie.ir.stmt.AssignStmt;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadArray;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.ir.stmt.StoreField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ReferenceType;
import pascal.taie.language.type.Type;

/**
 * Every place where the solve has no answer, or not all of it, with the reason ({@code open.txt.gz}). An answer that is empty
 * and has no row here does not exist: the reader refuses it. No row says that nothing happens there, but the reason {@code null}.
 */
final class RawOpen {
    private final RawPlaces places;
    /** The calls the model of a record's methods makes, by the place they stand for. */
    private final java.util.IdentityHashMap<Invoke, List<Invoke>> modelled = new java.util.IdentityHashMap<>();
    /** The calls of the node read last that have a target; one node is kept. */
    private final Map<RawPlaces.Node, Set<Invoke>> generated = new java.util.LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<RawPlaces.Node, Set<Invoke>> eldest) {
            return this.size() > 1;
        }
    };

    private final Set<Invoke> handles;
    private final Set<Invoke> reflective;
    private final IdentityHashMap<PointsToSet, Types> types = new IdentityHashMap<>();
    private final Map<MethodRef, Map<Type, JMethod>> targets = new HashMap<>();
    private final List<String> rows = new ArrayList<>();
    private final Map<String, Long> counts;
    private final Map<String, String> program;

    /** The types of the objects of a set: of those a call runs a method of the class, and whether a function is among them. */
    private record Types(Set<Type> plain, Set<Type> functions) {}

    /** A place in a body and why it is open; the contexts are collected while the body is read. */
    private final Map<String, List<Integer>> marks = new HashMap<>();
    /** The state of each method met: one is asked for with every edge that leads to it. */
    private final IdentityHashMap<JMethod, String> states = new IdentityHashMap<>();

    private RawOpen(
            final RawPlaces places,
            final ObjectMethodsSites records,
            final Map<String, String> program,
            final Map<String, Long> counts) {
        this.places = places;
        this.program = program;
        this.counts = counts;
        records.generatedCalls()
                .forEach(call -> this.modelled
                        .computeIfAbsent(records.origin(call), _ -> new ArrayList<>())
                        .add(call));
        final var result = places.solver().getResult();
        this.handles =
                result.getResult(VarHandleSites.KEY, new VarHandleSites()).unresolved();
        this.reflective = result.getResult(UnresolvedReflection.KEY, Set.of());
    }

    static void write(
            final Path directory,
            final RawPlaces places,
            final ObjectMethodsSites records,
            final Map<String, String> program,
            final Map<String, Long> counts)
            throws IOException {
        final WriterStep step = WriterStep.begin("open places");
        final RawOpen open = new RawOpen(places, records, program, counts);
        places.methods().forEach(open::method);
        RawFacts2.lines(directory, "open", open.rows);
        counts.put("open-rows", (long) open.rows.size());
        step.end();
    }

    private void method(final String key, final List<RawPlaces.Node> nodes) {
        final JMethod method = nodes.getFirst().method().getMethod();
        final String state = this.stateOf(method);
        this.marks.clear();
        if (state.equals("body") || state.equals("native-modelled")) {
            this.body(method.getIR(), nodes);
        }
        if (state.equals("body") && this.marks.isEmpty()) {
            return;
        }
        this.rows.add("M " + key + " " + state + " " + nodes.size());
        final Map<String, List<Integer>> sorted = new TreeMap<>(CallGraphText.BYTE_ORDER);
        sorted.putAll(this.marks);
        sorted.forEach((mark, contexts) -> {
            final String[] part = mark.split(" ", 2);
            this.rows.add(part[1] + " " + RawPlaces.contexts(contexts, nodes.size()));
            this.counts.merge("open-" + part[1].split(" ", 2)[1].replace(' ', '-'), (long) contexts.size(), Long::sum);
        });
    }

    /** What the solve did with the body of a reached method. */
    private String stateOf(final JMethod method) {
        return this.states.computeIfAbsent(method, one -> this.state(CallGraphDump.key(one), one));
    }

    private String state(final String key, final JMethod method) {
        if (method.isAbstract()) {
            return "abstract";
        }
        if (method.getDeclaringClass().isPhantom()) {
            return "phantom";
        }
        final String why = this.program.get(key);
        if ("reached-model".equals(why)) {
            return "model";
        }
        if (method.isNative()) {
            return method.getIR().getStmts().stream().allMatch(stmt -> stmt instanceof pascal.taie.ir.stmt.Return)
                    ? "native"
                    : "native-modelled";
        }
        return "body";
    }

    /** Sorts the rows by statement and is cut off again. */
    private static String number(final Stmt stmt) {
        return String.format(Locale.ROOT, "%07d ", stmt.getIndex() + 1);
    }

    private void mark(final Stmt stmt, final JMethod method, final String why, final int context) {
        this.mark(number(stmt) + RawFacts2.place(method, stmt) + " " + why, context);
    }

    private void mark(final String mark, final int context) {
        this.marks.computeIfAbsent(mark, _ -> new ArrayList<>()).add(context);
    }

    private void body(final IR ir, final List<RawPlaces.Node> nodes) {
        final JMethod method = ir.getMethod();
        final IdentityHashMap<Var, Map<Integer, CSVar>> held = new IdentityHashMap<>();
        final Set<Var> nulls = nulls(ir);
        final List<Var> given = new ArrayList<>();
        if (ir.getThis() != null) {
            given.add(ir.getThis());
        }
        given.addAll(ir.getParams());
        this.given(nodes, given, held);
        this.undefined(ir, nodes, given, held);
        this.narrowed(ir, nodes);
        final IdentityHashMap<RawPlaces.Node, Map<Invoke, Collection<Edge<CSCallSite, CSMethod>>>> calls =
                new IdentityHashMap<>();
        nodes.forEach(node -> calls.put(node, this.places.calls(node)));
        for (final Stmt stmt : ir.getStmts()) {
            for (final RawPlaces.Node node : nodes) {
                this.statement(stmt, method, node, held, nulls, Objects.requireNonNull(calls.get(node)));
            }
        }
    }

    private void given(
            final List<RawPlaces.Node> nodes, final List<Var> given, final Map<Var, Map<Integer, CSVar>> held) {
        for (int at = 0; at < given.size(); at++) {
            if (given.get(at).getType() instanceof ReferenceType) {
                final Map<Integer, CSVar> filled = held.computeIfAbsent(given.get(at), this.places::held);
                for (final RawPlaces.Node node : nodes) {
                    if (!filled.containsKey(node.context())) {
                        this.mark(
                                String.format(
                                        Locale.ROOT,
                                        "0000000 v%d value given",
                                        given.get(at).getIndex()),
                                node.context());
                    }
                }
            }
        }
    }

    private void narrowed(final IR ir, final List<RawPlaces.Node> nodes) {
        for (final Var variable : ir.getVars()) {
            if (this.places.solver().isNarrowedByItsCast(variable)) {
                nodes.forEach(node -> this.mark(
                        String.format(Locale.ROOT, "0000000 v%d narrowed cast-operand-filter", variable.getIndex()),
                        node.context()));
            }
        }
    }

    /** One statement under one context. */
    private void statement(
            final Stmt stmt,
            final JMethod method,
            final RawPlaces.Node node,
            final Map<Var, Map<Integer, CSVar>> held,
            final Set<Var> nulls,
            final Map<Invoke, Collection<Edge<CSCallSite, CSMethod>>> calls) {
        switch (stmt) {
            case Invoke call -> this.call(call, node, held, calls.getOrDefault(call, List.of()));
            case StoreField store -> this.access(store, store.getFieldAccess(), "write", node, held);
            case LoadField load -> this.access(load, load.getFieldAccess(), "read", node, held);
            case StoreArray store -> this.element(store, store.getArrayAccess(), "write", node, held);
            case LoadArray load -> this.element(load, load.getArrayAccess(), "read", node, held);
            default -> {
                // it neither calls nor reaches a field or an element
            }
        }
        if (stmt.getDef().orElse(null) instanceof Var variable
                && variable.getType() instanceof ReferenceType
                && !held.computeIfAbsent(variable, this.places::held).containsKey(node.context())) {
            this.mark(stmt, method, "value " + (nulls.contains(variable) ? "null" : source(stmt)), node.context());
        }
    }

    /** The front end writes no statement for some constants: such a variable is used, holds nothing, and no definition says why. */
    private void undefined(
            final IR ir,
            final List<RawPlaces.Node> nodes,
            final List<Var> given,
            final Map<Var, Map<Integer, CSVar>> held) {
        final Set<Var> defined = new HashSet<>(given);
        ir.getStmts()
                .forEach(stmt -> stmt.getDef().ifPresent(one -> {
                    if (one instanceof Var variable) {
                        defined.add(variable);
                    }
                }));
        for (final Var variable : ir.getVars()) {
            if (!defined.contains(variable)
                    && !(variable.getType() instanceof pascal.taie.language.type.PrimitiveType)) {
                final boolean isNull = variable.isConst() && variable.getConstValue() instanceof NullLiteral;
                final Map<Integer, CSVar> filled = held.computeIfAbsent(variable, this.places::held);
                for (final RawPlaces.Node node : nodes) {
                    if (!filled.containsKey(node.context())) {
                        this.mark(
                                String.format(
                                        Locale.ROOT,
                                        "0000000 v%d value %s",
                                        variable.getIndex(),
                                        isNull ? "null" : "undefined"),
                                node.context());
                    }
                }
            }
        }
    }

    /** The variables that hold nothing but {@code null}: every definition is the constant, or a copy or cast of such a variable. */
    private static Set<Var> nulls(final IR ir) {
        final Map<Var, List<Stmt>> definitions = new HashMap<>();
        for (final Stmt stmt : ir.getStmts()) {
            if (stmt.getDef().orElse(null) instanceof Var variable) {
                definitions.computeIfAbsent(variable, _ -> new ArrayList<>()).add(stmt);
            }
        }
        final Set<Var> nulls = new HashSet<>(definitions.keySet());
        nulls.removeIf(ir::isThisOrParam);
        while (nulls.removeIf(variable ->
                !Objects.requireNonNull(definitions.get(variable)).stream().allMatch(stmt -> isNull(stmt, nulls)))) {
            // until no variable is taken out any more
        }
        // a circle of copies without a constant in it proves nothing
        final Set<Var> proven = new HashSet<>();
        for (boolean grows = true; grows; ) {
            grows = false;
            for (final Var variable : nulls) {
                grows |= !proven.contains(variable)
                        && Objects.requireNonNull(definitions.get(variable)).stream()
                                .anyMatch(stmt -> isNull(stmt, proven))
                        && proven.add(variable);
            }
        }
        return proven;
    }

    private static boolean isNull(final Stmt stmt, final Set<Var> nulls) {
        return switch (stmt) {
            case AssignLiteral literal -> literal.getRValue() instanceof NullLiteral;
            case Copy copy ->
                nulls.contains(copy.getRValue())
                        || (copy.getRValue().isConst() && copy.getRValue().getConstValue() instanceof NullLiteral);
            case Cast cast ->
                nulls.contains(cast.getRValue().getValue())
                        || (cast.getRValue().getValue().isConst()
                                && cast.getRValue().getValue().getConstValue() instanceof NullLiteral);
            default -> false;
        };
    }

    private static String source(final Stmt stmt) {
        return switch (stmt) {
            case Invoke call -> call.isDynamic() ? "dynamic" : "result";
            case LoadField _ -> "field";
            case LoadArray _ -> "element";
            case Copy _ -> "copy";
            case Cast _ -> "cast";
            case pascal.taie.ir.stmt.Catch _ -> "caught";
            case pascal.taie.ir.stmt.New _ -> "made";
            case AssignStmt<?, ?> _ -> "constant";
            default -> throw new IllegalStateException("a definition of no known kind: " + stmt);
        };
    }

    private void access(
            final Stmt stmt,
            final pascal.taie.ir.exp.FieldAccess access,
            final String kind,
            final RawPlaces.Node node,
            final Map<Var, Map<Integer, CSVar>> held) {
        if (access.getFieldRef().resolveNullable() == null) {
            this.mark(stmt, node.method().getMethod(), kind + " no-field", node.context());
        }
        if (access instanceof InstanceFieldAccess on
                && !held.computeIfAbsent(on.getBase(), this.places::held).containsKey(node.context())) {
            this.mark(stmt, node.method().getMethod(), kind + " no-object", node.context());
        }
    }

    private void element(
            final Stmt stmt,
            final ArrayAccess access,
            final String kind,
            final RawPlaces.Node node,
            final Map<Var, Map<Integer, CSVar>> held) {
        if (!held.computeIfAbsent(access.getBase(), this.places::held).containsKey(node.context())) {
            this.mark(stmt, node.method().getMethod(), kind + " no-object", node.context());
        }
    }

    private void call(
            final Invoke call,
            final RawPlaces.Node node,
            final Map<Var, Map<Integer, CSVar>> held,
            final Collection<Edge<CSCallSite, CSMethod>> edges) {
        final JMethod method = node.method().getMethod();
        if (this.handles.contains(call)) {
            this.mark(call, method, "call handle", node.context());
        }
        if (this.reflective.contains(call) || (isLookup(call) && this.lacks(call, node, held))) {
            this.mark(call, method, "call reflection", node.context());
        }
        this.into(call, node, edges);
        if (call.getInvokeExp() instanceof InvokeDynamic dynamic) {
            this.dynamic(call, dynamic, node, edges);
            return;
        }
        if (call.getInvokeExp() instanceof InvokeInstanceExp on && this.isTold(call, on, node, held, edges)) {
            return;
        }
        if (edges.isEmpty()) {
            this.mark(
                    call,
                    method,
                    call.getMethodRef().resolveNullable() == null ? "call no-method" : "call no-target",
                    node.context());
        }
    }

    /** The methods it leads to whose body the solve did not read. */
    private void into(
            final Invoke call, final RawPlaces.Node node, final Collection<Edge<CSCallSite, CSMethod>> edges) {
        final JMethod method = node.method().getMethod();
        for (final Edge<CSCallSite, CSMethod> edge : edges) {
            final JMethod callee = edge.getCallee().getMethod();
            final String state = this.stateOf(callee);
            if (!state.equals("body") && !state.equals("native-modelled")) {
                this.once(call, method, "call into-" + state, node.context());
            }
        }
    }

    private void dynamic(
            final Invoke call,
            final InvokeDynamic dynamic,
            final RawPlaces.Node node,
            final Collection<Edge<CSCallSite, CSMethod>> edges) {
        final JMethod method = node.method().getMethod();
        final String bootstrap =
                dynamic.getBootstrapMethodRef().getDeclaringClass().getName();
        final List<Invoke> components = this.modelled.getOrDefault(call, List.of());
        if (!components.isEmpty()) {
            // the calls on the components stand in no body: each can lack its object alone
            final Set<Invoke> withTarget = this.generated.computeIfAbsent(
                    node, one -> this.places.calls(one).keySet());
            if (!withTarget.containsAll(components)) {
                this.once(call, method, "call component", node.context());
            }
        } else if (edges.isEmpty() && !bootstrap.equals("java.lang.invoke.LambdaMetafactory")) {
            this.mark(call, method, "call dynamic", node.context());
        }
    }

    /** A call on an object; false if only its edges can say whether something is missing. */
    private boolean isTold(
            final Invoke call,
            final InvokeInstanceExp on,
            final RawPlaces.Node node,
            final Map<Var, Map<Integer, CSVar>> held,
            final Collection<Edge<CSCallSite, CSMethod>> edges) {
        final JMethod method = node.method().getMethod();
        final String owner = call.getMethodRef().getDeclaringClass().getName();
        if (edges.isEmpty()
                && (owner.equals("java.lang.invoke.VarHandle") || owner.equals("java.lang.invoke.MethodHandle"))
                && call.getMethodRef().resolveNullable() != null
                && call.getMethodRef().resolveNullable().isNative()) {
            this.mark(
                    call, method, owner.endsWith("VarHandle") ? "call by-handle" : "call by-function", node.context());
            return true;
        }
        final CSVar receiver =
                held.computeIfAbsent(on.getBase(), this.places::held).get(node.context());
        if (receiver == null) {
            this.mark(call, method, "call no-object", node.context());
            return true;
        }
        if (!call.isSpecial()) {
            this.dispatch(call, node, edges, this.types.computeIfAbsent(receiver.getPointsToSet(), RawOpen::types));
            return true;
        }
        return false;
    }

    /** The calls that find a class, a member or a service, or run or make what was found. */
    private static final java.util.regex.Pattern LOOKUP = java.util.regex.Pattern.compile(
            "java\\.lang\\.Class#(forName|forPrimitiveName|newInstance|get(Declared)?(Method|Field|Constructor)s?|getRecordComponents|getEnumConstants)"
                    + "|java\\.lang\\.ClassLoader#(loadClass|findClass|findSystemClass|defineClass)|java\\.lang\\.reflect\\.(Constructor|Array)#newInstance"
                    + "|java\\.lang\\.reflect\\.Proxy#newProxyInstance|java\\.lang\\.reflect\\.Method#invoke"
                    + "|java\\.lang\\.invoke\\.MethodHandles\\$Lookup#(find\\w+|unreflect\\w*|define\\w+)"
                    + "|java\\.util\\.ServiceLoader#(load|loadInstalled|iterator|stream|findFirst)");

    private static boolean isLookup(final Invoke call) {
        return !call.isDynamic()
                && LOOKUP.matcher(call.getMethodRef().getDeclaringClass().getName() + "#"
                                + call.getMethodRef().getName())
                        .matches();
    }

    /** Whether the result, the receiver or an argument holds nothing: the solver's own list has only lookups that some object reached. */
    private boolean lacks(final Invoke call, final RawPlaces.Node node, final Map<Var, Map<Integer, CSVar>> held) {
        final List<Var> all = new ArrayList<>(call.getInvokeExp().getArgs());
        if (call.getInvokeExp() instanceof InvokeInstanceExp on) {
            all.add(on.getBase());
        }
        if (call.getLValue() != null) {
            all.add(call.getLValue());
        }
        return all.stream()
                .anyMatch(one -> one.getType() instanceof ReferenceType
                        && !held.computeIfAbsent(one, this.places::held).containsKey(node.context()));
    }

    /** Every class among the receivers must have its target among the edges; what is missing is said by its reason. */
    private void dispatch(
            final Invoke call,
            final RawPlaces.Node node,
            final Collection<Edge<CSCallSite, CSMethod>> edges,
            final Types receivers) {
        final JMethod method = node.method().getMethod();
        final Set<JMethod> called = new HashSet<>();
        boolean hasFunction = false;
        for (final Edge<CSCallSite, CSMethod> edge : edges) {
            if (edge.getKind() == CallKind.OTHER) {
                hasFunction = true;
            }
            called.add(edge.getCallee().getMethod());
        }
        final Map<Type, JMethod> known = this.targets.computeIfAbsent(call.getMethodRef(), _ -> new HashMap<>());
        for (final Type type : receivers.functions()) { // its own body, or a default method of its interface
            final JMethod target = this.target(type, call);
            if (!hasFunction && (target == null || target.isAbstract() || !called.contains(target))) {
                this.once(call, method, "call no-function", node.context());
            }
        }
        this.plain(call, node, receivers.plain(), called, known);
    }

    private void plain(
            final Invoke call,
            final RawPlaces.Node node,
            final Set<Type> plain,
            final Set<JMethod> called,
            final Map<Type, JMethod> known) {
        final JMethod method = node.method().getMethod();
        for (final Type type : plain) {
            if (!known.containsKey(type)) {
                known.put(type, this.target(type, call));
            }
            final JMethod target = known.get(type);
            if (target == null) {
                this.once(call, method, "call no-target", node.context());
            } else if (!called.contains(target)) {
                this.once(call, method, "call left-out", node.context());
            }
        }
    }

    private @Nullable JMethod target(final Type type, final Invoke call) {
        final pascal.taie.language.classes.ClassHierarchy hierarchy =
                this.places.solver().getHierarchy();
        // the call graph asks at the same time (AfterSolve)
        synchronized (hierarchy) {
            return hierarchy.dispatch(type, call.getMethodRef());
        }
    }

    private static Types types(final PointsToSet set) {
        final Set<Type> plain = new HashSet<>();
        final Set<Type> functions = new HashSet<>();
        for (final CSObj one : set) {
            final Obj object = one.getObject();
            (LambdaAnalysis.isLambdaObj(object) ? functions : plain).add(object.getType());
        }
        return new Types(plain, functions);
    }

    /** One row for a place, reason and context, however many targets give the reason. */
    private void once(final Stmt stmt, final JMethod method, final String why, final int context) {
        final List<Integer> contexts = this.marks.get(number(stmt) + RawFacts2.place(method, stmt) + " " + why);
        if (contexts == null || contexts.getLast() != context) {
            this.mark(stmt, method, why, context);
        }
    }
}
