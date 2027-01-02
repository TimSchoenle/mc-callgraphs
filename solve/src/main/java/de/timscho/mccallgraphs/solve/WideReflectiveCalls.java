package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JMethod;

/**
 * Names each call whose targets a model chose (reflection, handles, a plug-in's own edges) once it has more different
 * target methods than the bound, and again at every doubling. It reports only: no edge, object or context depends on
 * it.
 *
 * <p>Why: the result of such a call is one variable. A call that invokes thousands of methods pours all their results
 * into it, and every map and list without contexts behind it hands the pool on.
 *
 * <p>Calls whose targets the JVM's dispatch chooses are not counted, and neither are the edges to the bodies of
 * lambdas and method references: their number follows from the function objects that arrive, not from a model.
 *
 * <p>The bound is the system property {@value #BOUND}. A run without it fails at the start, and so does one with a
 * bound below one: a warning that is off must not look like a run without wide calls. The last line
 * {@code WIDE CALLS END} stands in the log exactly when the counting reached the end of the solve.
 */
public final class WideReflectiveCalls implements Plugin {

    /** The system property with the largest number of targets that is not reported. */
    static final String BOUND = "mccallgraphs.wide.bound";

    private static final String LAMBDA_EDGE = "LambdaCallEdge";
    private static final int SAMPLES = 3;

    private final Map<Invoke, Site> sites = new HashMap<>();
    private final long start = System.nanoTime();
    private @Nullable Solver solver;
    private int bound;

    /** Creates the plugin; the analysis instantiates it by name. */
    public WideReflectiveCalls() {
        // The bound is read at the start of the analysis.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
    }

    @Override
    public void onStart() {
        final Integer given = Integer.getInteger(BOUND);
        if (given == null || given < 1) {
            throw new IllegalStateException(
                    "the system property " + BOUND + " needs a number of at least 1, not " + System.getProperty(BOUND));
        }
        this.bound = given;
        RunLog.line("WIDE CALLS START bound " + this.bound);
    }

    @Override
    public void onNewCallEdge(final Edge<CSCallSite, CSMethod> edge) {
        if (edge.getKind() != CallKind.OTHER || edge.getClass().getSimpleName().equals(LAMBDA_EDGE)) {
            return;
        }
        final Site site = this.sites.computeIfAbsent(edge.getCallSite().getCallSite(), key -> new Site(this.bound));
        site.calls.add(edge.getCallSite());
        if (!site.targets.add(edge.getCallee().getMethod())) {
            return;
        }
        site.rules.merge(rule(edge), 1, Integer::sum);
        if (site.targets.size() > site.next) {
            site.next = 2 * site.targets.size() - 1;
            RunLog.line("WIDE CALL at " + (System.nanoTime() - this.start) / 1_000_000_000L + " s: "
                    + this.text(edge.getCallSite().getCallSite(), site));
        }
    }

    @Override
    public void onFinish() {
        final List<Map.Entry<Invoke, Site>> wide = new ArrayList<>(this.sites.entrySet());
        wide.removeIf(entry -> entry.getValue().targets.size() <= this.bound);
        wide.sort(Comparator.comparingInt((Map.Entry<Invoke, Site> entry) ->
                        -entry.getValue().targets.size())
                .thenComparing(entry -> place(entry.getKey())));
        for (final Map.Entry<Invoke, Site> entry : wide) {
            RunLog.line("WIDE CALL at the end: " + this.text(entry.getKey(), entry.getValue()));
        }
        final int widest = this.sites.values().stream()
                .mapToInt(site -> site.targets.size())
                .max()
                .orElse(0);
        RunLog.line("WIDE CALLS END " + wide.size() + " of " + this.sites.size() + " calls above bound " + this.bound
                + ", widest " + widest);
    }

    /** The class of the edge; an edge without a class of its own comes from one of our plug-ins. */
    private static String rule(final Edge<CSCallSite, CSMethod> edge) {
        final String name = edge.getClass().getSimpleName();
        return name.equals("Edge")
                ? "plug-in at "
                        + edge.getCallSite().getCallSite().getMethodRef().getName()
                : name;
    }

    private String text(final Invoke invoke, final Site site) {
        return site.targets.size() + " targets by " + site.rules + " at " + place(invoke) + " calling "
                + invoke.getMethodRef() + " | " + contexts(site) + " | what is called: " + this.called(invoke)
                + " | names: " + names(site) + " | e.g. "
                + site.targets.stream()
                        .limit(SAMPLES)
                        .map(JMethod::getSignature)
                        .toList();
    }

    /** The most frequent names of the targets: one name (values, valueOf) speaks for a call that is wide by its nature. */
    private static List<String> names(final Site site) {
        final Map<String, Integer> names = new TreeMap<>();
        site.targets.forEach(target -> names.merge(target.getName(), 1, Integer::sum));
        return names.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue()
                        .reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(SAMPLES)
                .map(entry -> entry.getKey() + " " + entry.getValue())
                .toList();
    }

    private static String place(final Invoke invoke) {
        return invoke.getContainer().getSignature() + "[" + invoke.getIndex() + "@L" + invoke.getLineNumber() + "]";
    }

    /** The context of the caller with the most targets: for a shared helper it names the call behind it. */
    private static String contexts(final Site site) {
        final Map<String, Set<JMethod>> targets = new HashMap<>();
        for (final CSCallSite one : site.calls) {
            final Set<JMethod> found = targets.computeIfAbsent(one.getContext().toString(), key -> new HashSet<>());
            one.getEdges().forEach(edge -> found.add(edge.getCallee().getMethod()));
        }
        return targets.entrySet().stream()
                .max(Comparator.comparingInt((Map.Entry<String, Set<JMethod>> entry) ->
                                entry.getValue().size())
                        .thenComparing(Map.Entry::getKey))
                .map(entry ->
                        targets.size() + " contexts, widest " + entry.getValue().size() + " in " + entry.getKey())
                .orElse("no context");
    }

    /** How the objects that name the target (the receiver: a method, a constructor, a handle) were made, by kind. */
    private String called(final Invoke invoke) {
        if (!(invoke.getInvokeExp() instanceof InvokeInstanceExp instance)) {
            return "static call";
        }
        final Map<String, Integer> kinds = new TreeMap<>();
        final Set<Object> seen = new HashSet<>();
        this.solver()
                .getCSManager()
                .getCSVarsOf(instance.getBase())
                .forEach(variable -> variable.objects().forEach(object -> {
                    if (seen.add(object.getObject())) {
                        final String text = object.getObject().toString();
                        final int end = text.indexOf('{');
                        kinds.merge(end < 0 ? text : text.substring(0, end), 1, Integer::sum);
                    }
                }));
        return kinds.toString();
    }

    private Solver solver() {
        final Solver given = this.solver;
        if (given == null) {
            throw new IllegalStateException("the plugin was given no solver");
        }
        return given;
    }

    /** The different targets of one call over all contexts of its caller. */
    private static final class Site {
        private final Set<JMethod> targets = new HashSet<>();
        private final Set<CSCallSite> calls = new HashSet<>();
        private final Map<String, Integer> rules = new TreeMap<>();
        private int next;

        private Site(final int bound) {
            this.next = bound;
        }
    }
}
