package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.InvokeDynamic;
import pascal.taie.ir.exp.Literal;
import pascal.taie.ir.exp.MethodHandle;
import pascal.taie.ir.exp.MethodType;
import pascal.taie.ir.exp.StringLiteral;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.proginfo.FieldRef;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JMethod;

/** The reached methods with their contexts and the calls of each, once, for the files that name places. */
final class RawPlaces {

    /** A reached method under one context. */
    record Node(CSMethod method, int context) {}

    private final Solver solver;
    private final Map<Context, Integer> contexts;
    private final ContextText.Sites sites;
    /** By method key in byte order; the nodes by context id. */
    private final Map<String, List<Node>> methods = new TreeMap<>(CallGraphText.BYTE_ORDER);

    private final Map<CSMethod, Node> nodes = new HashMap<>();
    /** The reached nodes of a method by context. */
    private final java.util.IdentityHashMap<JMethod, Map<Context, CSMethod>> reached =
            new java.util.IdentityHashMap<>();
    /** The calls with an edge that stand in no body: the solver or a plugin added them. */
    private final Map<CSMethod, Set<CSCallSite>> added = new HashMap<>();

    RawPlaces(
            final Solver solver,
            final Set<JMethod> reached,
            final Map<Context, Integer> contexts,
            final ContextText.Sites sites) {
        final WriterStep step = WriterStep.begin("places");
        this.solver = solver;
        this.contexts = contexts;
        this.sites = sites;
        solver.getCallGraph().reachableMethods().forEach((CSMethod one) -> {
            final Node node = new Node(one, Objects.requireNonNull(contexts.get(one.getContext())));
            this.nodes.put(one, node);
            this.reached
                    .computeIfAbsent(one.getMethod(), _ -> new java.util.IdentityHashMap<>(2))
                    .put(one.getContext(), one);
            this.methods
                    .computeIfAbsent(CallGraphDump.key(one.getMethod()), _ -> new ArrayList<>())
                    .add(node);
        });
        this.methods.values().forEach(list -> list.sort(Comparator.comparingInt(Node::context)));
        solver.getCallGraph().edges().forEach((Edge<CSCallSite, CSMethod> edge) -> {
            final CSCallSite site = edge.getCallSite();
            if (!this.nodes.containsKey(site.getContainer())) {
                throw new IllegalStateException("an edge of a method that is not reached: " + edge);
            }
            if (!RawFacts2.inIr(site.getCallSite())) {
                this.added
                        .computeIfAbsent(
                                site.getContainer(), _ -> Collections.newSetFromMap(new java.util.IdentityHashMap<>()))
                        .add(site);
            }
        });
        if (this.methods.size() != reached.size()) {
            throw new IllegalStateException("two reached methods share a key: " + reached.size() + " methods, "
                    + this.methods.size() + " keys");
        }
        step.end();
    }

    Solver solver() {
        return this.solver;
    }

    /** The contexts with their numbers. */
    Map<Context, Integer> contextIds() {
        return this.contexts;
    }

    /** The nodes of each reached method, by method key in byte order; the nodes by context id. */
    Map<String, List<Node>> methods() {
        return this.methods;
    }

    /** Every reached node with its context id. */
    Map<CSMethod, Node> nodes() {
        return this.nodes;
    }

    /** The reached node, or null. Unlike the solver's own reading this makes none, so that others may read meanwhile. */
    @Nullable
    CSMethod node(final Context context, final JMethod method) {
        return this.reached.getOrDefault(method, Map.of()).get(context);
    }

    /**
     * The edges of a call; none if its method is not reached. The solver makes the entry of a call when a receiver arrives, and this makes one that is missing. Once the solved export has been
     * written nothing is missing, for the export asks for the calls of every node; before that only one thread may ask ({@link WriterThreads#flows(boolean)}).
     */
    Collection<Edge<CSCallSite, CSMethod>> edges(final Context context, final Invoke call) {
        return this.node(context, call.getContainer()) == null
                ? List.of()
                : this.solver.getCSManager().getCSCallSite(context, call).getEdges();
    }

    /** A reader of what the variables hold, for one thread. */
    Contents contents() {
        return new Contents();
    }

    /** What the variables hold; it keeps those asked for last, so every thread has its own. */
    final class Contents {
        /** The variables of the names asked for last, by context. */
        private final Map<Var, Map<Context, CSVar>> variables = new java.util.LinkedHashMap<>(256, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(final Map.Entry<Var, Map<Context, CSVar>> eldest) {
                return this.size() > 128;
            }
        };

        private Contents() {}

        /** What a variable holds, or null for nothing. */
        @Nullable
        PointsToSet content(final Context context, final Var variable) {
            final CSVar one = this.variables
                    .computeIfAbsent(variable, name -> {
                        final java.util.IdentityHashMap<Context, CSVar> all = new java.util.IdentityHashMap<>();
                        RawPlaces.this
                                .solver
                                .getCSManager()
                                .getCSVarsOf(name)
                                .forEach(each -> all.put(each.getContext(), each));
                        return all;
                    })
                    .get(context);
            return one == null ? null : one.getPointsToSet();
        }
    }

    /** The calls of a node with their edges; a call without an edge is left out. */
    Map<Invoke, Collection<Edge<CSCallSite, CSMethod>>> calls(final Node node) {
        final java.util.IdentityHashMap<Invoke, Collection<Edge<CSCallSite, CSMethod>>> calls =
                new java.util.IdentityHashMap<>();
        if (!node.method().getMethod().isAbstract()) {
            this.solver.getCallGraph().getCallSitesIn(node.method()).forEach(site -> put(calls, site));
        }
        this.added.getOrDefault(node.method(), Set.of()).forEach(site -> put(calls, site));
        return calls;
    }

    private static void put(final Map<Invoke, Collection<Edge<CSCallSite, CSMethod>>> calls, final CSCallSite site) {
        final Collection<Edge<CSCallSite, CSMethod>> edges = site.getEdges();
        if (!edges.isEmpty()) {
            calls.put(site.getCallSite(), edges);
        }
    }

    /** The kind of an edge: the call kind of a regular one, else the class of the edge the solver or a plugin added; {@code Edge:} and the plugin if the class says nothing. */
    String kind(final Edge<CSCallSite, CSMethod> edge) {
        if (edge.getClass() == Edge.class && edge.getKind() == CallKind.OTHER) {
            final Class<?> adder =
                    Objects.requireNonNull(this.solver.getPluginFlows()).adderOf(edge);
            return "Edge:" + (adder == null ? "-" : adder.getSimpleName());
        }
        return edge.getKind() == CallKind.OTHER
                ? edge.getClass().getSimpleName()
                : edge.getKind().name().toLowerCase(java.util.Locale.ROOT);
    }

    /** What each context of a method holds in a variable; a context without an object is left out. */
    Map<Integer, CSVar> held(final Var variable) {
        final Map<Integer, CSVar> held = new HashMap<>();
        for (final CSVar one : this.solver.getCSManager().getCSVarsOf(variable)) {
            if (RawFacts2.isFilled(one)) {
                held.put(this.contexts.get(one.getContext()), one);
            }
        }
        return held;
    }

    /** Ascending context ids as {@code 3,5-9}, or {@code *} for all of a method's. */
    static String contexts(final List<Integer> some, final int all) {
        if (some.size() == all) {
            return "*";
        }
        final StringBuilder text = new StringBuilder();
        int at = 0;
        while (at < some.size()) {
            int last = at;
            while (last + 1 < some.size() && some.get(last + 1) == some.get(last) + 1) {
                last++;
            }
            text.append(text.isEmpty() ? "" : ",").append(some.get(at)).append(last == at ? "" : "-" + some.get(last));
            at = last + 1;
        }
        return text.toString();
    }

    /** A call of code that is made while the program runs: the bootstrap, the name and type asked for, then its fixed arguments. */
    static String dynamic(final InvokeDynamic call) {
        final MethodRef bootstrap = call.getBootstrapMethodRef();
        final StringBuilder text = new StringBuilder(member(bootstrap))
                .append(' ')
                .append(call.getMethodName())
                .append(' ')
                .append(type(call.getMethodType()));
        for (final Literal argument : call.getBootstrapArgs()) {
            text.append(' ')
                    .append(
                            switch (argument) {
                                case MethodHandle handle ->
                                    "handle:" + handle.getKind() + ":"
                                            + (handle.isMethodRef()
                                                    ? member(handle.getMethodRef())
                                                    : member(handle.getFieldRef()));
                                case MethodType type -> "type:" + type(type);
                                case StringLiteral string -> "text:" + RawFacts2.quoted(string.getString());
                                case pascal.taie.ir.exp.ClassLiteral type ->
                                    "class:" + type.getTypeValue().getName();
                                default -> "constant:" + blank(argument.toString());
                            });
        }
        return text.toString();
    }

    /** Text without a blank or a line end, as the constants of the code facts. */
    private static String blank(final String text) {
        return text.replace("\u0000", "\\0").replaceAll("\\s", "\\\\_");
    }

    static String member(final MethodRef ref) {
        return ref.getDeclaringClass().getName().replace('.', '/') + "#" + ref.getName() + RawFacts2.descriptor(ref);
    }

    static String member(final FieldRef ref) {
        return ref.getDeclaringClass().getName().replace('.', '/') + "#" + ref.getName() + ":"
                + CallGraphDump.descriptor(ref.getType());
    }

    private static String type(final MethodType type) {
        final StringBuilder text = new StringBuilder("(");
        type.getParamTypes().forEach(one -> text.append(CallGraphDump.descriptor(one)));
        return text.append(')')
                .append(CallGraphDump.descriptor(type.getReturnType()))
                .toString();
    }

    /** The name of a call that stands in no body: the place it stands for and what it calls. */
    String added(final Invoke call) {
        return this.sites.of(call) + " " + (call.isDynamic() ? "dynamic" : member(call.getMethodRef()));
    }
}
