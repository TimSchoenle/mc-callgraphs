package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.zip.CRC32;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.CallGraph;
import pascal.taie.analysis.graph.callgraph.CallGraphs;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.heap.MergedObj;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.heap.NewObj;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.reflection.UnresolvedReflection;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.InvokeDynamic;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.New;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;

/**
 * Takes the facts a finished solve computed from the solver into a {@link SolvedGraph} and writes them as the
 * solved-fact export ({@link SolvedGraphFile}) beside the call graph, before the graph is written: the reached methods
 * with their IR fingerprints, the contexts, the context methods and their edges, the receiver sets of the instance call
 * sites with an edge (heap contexts dropped, deduplicated by content), the objects they name, the calls reported
 * unresolved in client methods, the calls in no method's IR, the plugins' results, the calls of reached client methods
 * a false {@code instanceof} test guards at the fixpoint ({@link FalseInstanceOf}, outside a native model's IR) and
 * the phantom classes. It applies
 * no rule of the call graph; ids are assigned in sorted key order, so equal solves give byte-identical exports. The run
 * reads the export back after the solve ({@link SolvedGraphFile#verify}) and refuses it when it does not encode again to
 * the bytes written.
 */
final class SolvedExport {

    private static final String CONTEXTS = "cs";
    private static final String CONTEXT_INSENSITIVE = "ci";

    private final Solver solver;
    private final ClientClasses client;
    private final Set<Invoke> unresolvedCalls;
    private final Set<JMethod> processed;

    /** Every method a family names, by identity, with its key. */
    private final IdentityHashMap<JMethod, String> methodKeys = new IdentityHashMap<>();

    /** Every call a family names that is in no method's IR. */
    private final IdentityHashMap<Invoke, Boolean> syntheticCalls = new IdentityHashMap<>();

    private Map<JMethod, Integer> methodIds = Map.of();
    private Map<Invoke, Integer> syntheticIds = Map.of();
    /** The number of distinct synthetic call ids: calls of one container, line and text share one. */
    private int syntheticCount;

    private SolvedExport(
            final Solver solver,
            final ClientClasses client,
            final Set<Invoke> unresolvedCalls,
            final Set<JMethod> processed) {
        this.solver = solver;
        this.client = client;
        this.unresolvedCalls = unresolvedCalls;
        this.processed = processed;
    }

    /**
     * Writes the export of a finished solve, each family streamed to its file. Whether the files decode back to the
     * same facts is checked after the solve, by {@link SolvedGraphFile#verify}, so the solve's state is not held beside
     * a second graph; a refused export (another set of processed methods) leaves the directory untouched.
     *
     * @param solver the solver after the fixpoint
     * @param client the client's classes
     * @param unresolvedCalls the calls of client methods the analysis reported unresolved
     * @param processed the methods whose bodies the analysis processed
     * @param key the solve key lines
     * @param directory the export directory, replaced
     * @return the facts written
     * @throws IOException if the export cannot be written
     * @throws IllegalStateException if the export flags as processed another set of methods
     *     ({@link #requireProcessed})
     */
    static SolvedGraph write(
            final Solver solver,
            final ClientClasses client,
            final Set<Invoke> unresolvedCalls,
            final Set<JMethod> processed,
            final List<String> key,
            final Path directory)
            throws IOException {
        final SolvedExport export = new SolvedExport(solver, client, unresolvedCalls, processed);
        final SolvedGraph graph = export.build(key);
        final Set<String> processedKeys = new HashSet<>();
        processed.forEach(method -> processedKeys.add(CallGraphDump.key(method)));
        requireProcessed(graph, processedKeys);
        SolvedGraphFile.write(graph, directory);
        return graph;
    }

    /**
     * Checks that an export flags as processed exactly the methods of the given keys. The flags are written from the
     * same set, so this catches a flag lost or gained in building, encoding or decoding, not a wrong set.
     *
     * @param graph the export
     * @param processed the keys of the methods whose bodies the analysis processed
     * @throws IllegalStateException if the export flags another set of methods
     */
    static void requireProcessed(final SolvedGraph graph, final Set<String> processed) {
        final String[] keys = graph.program().methodKeys();
        final int[] flags = graph.program().methodFlags();
        final Set<String> flagged = new HashSet<>();
        for (int method = 0; method < keys.length; method++) {
            if ((flags[method] & SolvedGraph.PROCESSED) != 0) {
                flagged.add(keys[method]);
            }
        }
        for (final String key : flagged) {
            if (!processed.contains(key)) {
                throw new IllegalStateException(
                        "the solved export flags " + key + " as processed, the analysis did not process its body");
            }
        }
        for (final String key : processed) {
            if (!flagged.contains(key)) {
                throw new IllegalStateException(
                        "the analysis processed the body of " + key + ", the solved export does not flag it");
            }
        }
    }

    private SolvedGraph build(final List<String> key) {
        final CallGraph<CSCallSite, CSMethod> callGraph = this.solver.getCallGraph();
        final List<CSMethod> nodes = callGraph.reachableMethods().toList();
        final Set<JMethod> reached = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        nodes.forEach(node -> reached.add(node.getMethod()));
        final Set<JMethod> entries = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        callGraph.entryMethods().forEach(entry -> entries.add(entry.getMethod()));
        final ObjectMethodsSites records =
                this.solver.getResult().getResult(ObjectMethodsSites.KEY, new ObjectMethodsSites());
        final VarHandleSites handles = this.solver.getResult().getResult(VarHandleSites.KEY, new VarHandleSites());
        final UpcallPlugin.@Nullable Edges upcalls = this.upcalls();
        final Map<JMethod, List<New>> dropped = this.dropped();
        reached.forEach(this::method);
        entries.forEach(this::method);
        this.processed.forEach(this::method);

        // Collect every site, object and method the families name, then assign ids in sorted key order.
        final Map<CSMethod, List<CSCallSite>> sitesOf = new HashMap<>();
        final IdentityHashMap<PointsToSet, Integer> setSlots = new IdentityHashMap<>();
        final List<List<Obj>> slotObjects = new ArrayList<>();
        final IdentityHashMap<Obj, Boolean> objects = new IdentityHashMap<>();
        final IdentityHashMap<CSCallSite, Integer> siteSlots = new IdentityHashMap<>();
        final Map<CSMethod, List<CSCallSite>> artificial = artificialSites(callGraph);
        for (final CSMethod node : nodes) {
            sitesOf.put(
                    node,
                    this.sitesWithEdges(callSites(callGraph, artificial, node), setSlots, slotObjects, siteSlots));
        }
        slotObjects.forEach(list -> list.forEach(object -> objects.put(object, Boolean.TRUE)));
        objects.keySet().forEach(this::objectReferences);
        final PluginCalls pluginCalls =
                new PluginCalls(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        final List<Invoke> modelled = pluginCalls.modelled();
        final List<Invoke> refused = pluginCalls.refused();
        final List<Invoke> held = pluginCalls.held();
        final List<Invoke> registering = pluginCalls.registering();
        final Map<JMethod, int[]> fingerprints = new HashMap<>();
        final List<Invoke> falseInstanceOf = new ArrayList<>();
        for (final JMethod method : reached) {
            // A native method's IR is the one the native model builds; its calls are IR sites (inIr).
            if (method.isAbstract()) {
                continue;
            }
            final IR ir = method.getIR();
            final List<Invoke> invokes = ir.invokes(true).toList();
            fingerprints.put(method, fingerprint(ir, invokes));
            for (final Invoke invoke : invokes) {
                this.classify(method, invoke, records, upcalls, pluginCalls);
            }
            falseInstanceOf.addAll(this.falseInstanceOfCalls(method, ir));
        }
        requireRegisteringInIr(upcalls, registering);
        final List<Invoke> unresolvedHandles = new ArrayList<>(handles.unresolved());
        final List<Invoke> unknownClasses =
                new ArrayList<>(this.solver.getResult().<Set<Invoke>>getResult(UnresolvedReflection.KEY, Set.of()));
        final List<Invoke> generated = new ArrayList<>(records.generatedCalls());
        for (final List<Invoke> calls : List.of(
                modelled,
                refused,
                held,
                registering,
                unresolvedHandles,
                unknownClasses,
                generated,
                List.copyOf(this.unresolvedCalls))) {
            calls.forEach(this::site);
        }
        generated.forEach(call -> {
            final Invoke origin = records.origin(call);
            if (origin != null) {
                this.site(origin);
            }
        });
        dropped.keySet().forEach(this::method);
        this.assignIds();

        final ContextText.Sites siteTexts = site -> siteText(site, records);
        final ContextText contextTexts = new ContextText(siteTexts);
        final Map<Context, Integer> contextIds = contextIds(nodes, contextTexts);
        final String[] contexts = contextTexts(contextIds, contextTexts);
        final List<CSMethod> sortedNodes = new ArrayList<>(nodes);
        sortedNodes.sort(Comparator.comparingInt((CSMethod node) -> this.methodId(node.getMethod()))
                .thenComparingInt(node -> id(contextIds, node.getContext())));
        final Map<CSMethod, Integer> nodeIds = new HashMap<>();
        final int[] nodeMethods = new int[sortedNodes.size()];
        final int[] nodeContexts = new int[sortedNodes.size()];
        for (int node = 0; node < sortedNodes.size(); node++) {
            final CSMethod method = sortedNodes.get(node);
            nodeIds.put(method, node);
            nodeMethods[node] = this.methodId(method.getMethod());
            nodeContexts[node] = id(contextIds, method.getContext());
        }

        final List<Obj> sortedObjects = sortedByKey(
                objects.keySet(), object -> objectKey(object, this::methodKey, this::ref, siteTexts), "objects");
        final Map<Obj, Integer> objectIds = new HashMap<>();
        for (int object = 0; object < sortedObjects.size(); object++) {
            objectIds.put(sortedObjects.get(object), object);
        }
        final int[] slotSets = new int[slotObjects.size()];
        final SolvedGraph.Rows sets = receiverSets(slotObjects, objectIds, slotSets);

        final SolvedGraph.Edges edges = this.edges(sortedNodes, sitesOf, nodeIds, siteSlots, slotSets, upcalls);
        final SolvedGraph.Graph graph = new SolvedGraph.Graph(
                contexts, nodeMethods, nodeContexts, edges, new SolvedGraph.Receivers(sets, this.sites(held)));
        return new SolvedGraph(
                new SolvedGraph.Header(
                        key,
                        !CONTEXT_INSENSITIVE.equals(this.solver.getOptions().getString(CONTEXTS)),
                        reached.size()),
                this.program(reached, entries, fingerprints),
                graph,
                this.objects(sortedObjects),
                this.sites(List.copyOf(this.unresolvedCalls)),
                this.synthetic(records),
                this.plugins(
                        records,
                        modelled,
                        refused,
                        unresolvedHandles,
                        unknownClasses,
                        registering,
                        upcalls,
                        dropped,
                        falseInstanceOf));
    }

    /**
     * The calls of a reached method that a false {@code instanceof} test guards ({@link FalseInstanceOf}): none for a
     * library method or a native method, whose IR is the one a native model builds.
     */
    private Set<Invoke> falseInstanceOfCalls(final JMethod method, final IR ir) {
        if (method.isNative() || !this.client.contains(method.getDeclaringClass())) {
            return Set.of();
        }
        return FalseInstanceOf.deadCalls(ir, this.solver.getCSManager(), this.solver.getTypeSystem());
    }

    /** The calls of the reached methods' IR that the plugins' families list. */
    private record PluginCalls(
            List<Invoke> modelled, List<Invoke> refused, List<Invoke> held, List<Invoke> registering) {}

    private UpcallPlugin.@Nullable Edges upcalls() {
        return this.solver.getResult().hasResult(UpcallPlugin.KEY)
                ? this.solver.getResult().getResult(UpcallPlugin.KEY)
                : null;
    }

    private Map<JMethod, List<New>> dropped() {
        return this.solver.getResult().hasResult(NoServerPlugin.KEY)
                ? this.solver
                        .getResult()
                        .<NoServerPlugin.Sites>getResult(NoServerPlugin.KEY)
                        .byMethod()
                : Map.of();
    }

    /**
     * Per context method, its call sites with an edge whose call is in no method's IR: the calls the solver or a plugin
     * added, which {@link CallGraph#getCallSitesIn} leaves out since it walks the method's IR. One pass over the
     * graph's edges.
     */
    private static Map<CSMethod, List<CSCallSite>> artificialSites(final CallGraph<CSCallSite, CSMethod> callGraph) {
        final IdentityHashMap<CSCallSite, Boolean> seen = new IdentityHashMap<>();
        final Map<CSMethod, List<CSCallSite>> sites = new HashMap<>();
        callGraph.edges().forEach(edge -> {
            final CSCallSite site = edge.getCallSite();
            if (!inIr(site.getCallSite()) && seen.put(site, Boolean.TRUE) == null) {
                sites.computeIfAbsent(site.getContainer(), _ -> new ArrayList<>())
                        .add(site);
            }
        });
        return sites;
    }

    /** The call sites of a context method: those of its IR, then those the solver or a plugin added. */
    private static Collection<CSCallSite> callSites(
            final CallGraph<CSCallSite, CSMethod> callGraph,
            final Map<CSMethod, List<CSCallSite>> artificial,
            final CSMethod node) {
        final Collection<CSCallSite> irSites = callGraph.getCallSitesIn(node);
        final List<CSCallSite> added = artificial.get(node);
        if (added == null) {
            return irSites;
        }
        final List<CSCallSite> sites = new ArrayList<>(irSites);
        sites.addAll(added);
        return sites;
    }

    /**
     * The call sites of a context method that have an edge, registered with their callees; collects per instance site
     * the slot of its receiver's points-to set, and per new set its distinct objects.
     */
    private List<CSCallSite> sitesWithEdges(
            final Collection<CSCallSite> candidates,
            final IdentityHashMap<PointsToSet, Integer> setSlots,
            final List<List<Obj>> slotObjects,
            final IdentityHashMap<CSCallSite, Integer> siteSlots) {
        final List<CSCallSite> sites = new ArrayList<>();
        for (final CSCallSite site : candidates) {
            if (site.getEdges().isEmpty()) {
                continue;
            }
            sites.add(site);
            this.site(site.getCallSite());
            site.getEdges().forEach(edge -> this.method(edge.getCallee().getMethod()));
            if (site.getCallSite().getInvokeExp() instanceof InvokeInstanceExp instance) {
                final PointsToSet set = this.solver
                        .getCSManager()
                        .getCSVar(site.getContext(), instance.getBase())
                        .getPointsToSet();
                if (set != null) {
                    siteSlots.put(site, setSlots.computeIfAbsent(set, _ -> {
                        final IdentityHashMap<Obj, Boolean> distinct = new IdentityHashMap<>();
                        for (final CSObj element : set) {
                            distinct.put(element.getObject(), Boolean.TRUE);
                        }
                        slotObjects.add(List.copyOf(distinct.keySet()));
                        return slotObjects.size() - 1;
                    }));
                }
            }
        }
        return sites;
    }

    /** Adds a call of a reached method's IR to the plugin families that list it. */
    private void classify(
            final JMethod method,
            final Invoke invoke,
            final ObjectMethodsSites records,
            final UpcallPlugin.@Nullable Edges upcalls,
            final PluginCalls calls) {
        if (invoke.getInvokeExp() instanceof InvokeDynamic) {
            if (records.isModelled(invoke)) {
                calls.modelled().add(invoke);
            }
            if (records.refusal(invoke) != null) {
                calls.refused().add(invoke);
            }
            if (this.client.contains(method.getDeclaringClass())
                    && invoke.getLValue() != null
                    && this.receivedObject(invoke)) {
                calls.held().add(invoke);
            }
        }
        if (upcalls != null && !upcalls.registered(invoke).isEmpty()) {
            calls.registering().add(invoke);
            upcalls.registered(invoke).forEach(this::method);
        }
    }

    /**
     * Refuses a registering call of {@link UpcallPlugin} that is no call of a reached method's IR: the export lists
     * only those as registering ({@link #classify}), so the graph would lose its upcall rows without a trace. The
     * plugin registers at every call edge, so a call the solver or a plugin added could be one.
     */
    private static void requireRegisteringInIr(
            final UpcallPlugin.@Nullable Edges upcalls, final List<Invoke> registering) {
        if (upcalls == null) {
            return;
        }
        final Set<Invoke> listed = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        listed.addAll(registering);
        for (final Invoke site : upcalls.registeringSites()) {
            if (!listed.contains(site)) {
                throw new IllegalStateException("UpcallPlugin registers callbacks at " + site + " in "
                        + CallGraphDump.key(site.getContainer())
                        + ", which is no call of a reached method's IR, so the solved export cannot list it");
            }
        }
    }

    /** Registers a method a family names. */
    private void method(final JMethod method) {
        this.methodKeys.computeIfAbsent(method, CallGraphDump::key);
    }

    /** Registers a call site a family names: its container, and the call itself when it is in no method's IR. */
    private void site(final Invoke invoke) {
        this.method(invoke.getContainer());
        if (!inIr(invoke)) {
            this.syntheticCalls.put(invoke, Boolean.TRUE);
        }
    }

    /** Registers the methods and sites an object names. */
    private void objectReferences(final Obj object) {
        container(object).ifPresent(this::method);
        if (object instanceof MergedObj merged) {
            merged.getAllocation().forEach(part -> part.getContainerMethod().ifPresent(this::method));
        } else if (object instanceof MockObj mock && mock.getAllocation() instanceof Invoke invoke) {
            this.site(invoke);
        }
    }

    /**
     * Whether a call is a statement of its container's IR. A native method has one too, the IR Tai-e's native model
     * builds ({@code Thread#start0} calls {@code run}): {@link CallGraph#getCallSitesIn} walks it, so its calls are IR
     * sites, listed once and followed as calls of the method.
     */
    private static boolean inIr(final Invoke invoke) {
        final JMethod container = invoke.getContainer();
        if (container.isAbstract()) {
            return false;
        }
        final IR ir = container.getIR();
        final int index = invoke.getIndex();
        return index >= 0 && index < ir.getStmts().size() && invoke.equals(ir.getStmt(index));
    }

    /** The id a map holds for a key that every caller registered before. */
    private static <K> int id(final Map<K, Integer> ids, final K key) {
        final Integer id = ids.get(key);
        if (id == null) {
            throw new IllegalStateException("no id for " + key);
        }
        return id;
    }

    /**
     * Assigns method ids in key order and synthetic call ids in container, line and text order; the text names the
     * variables plug-ins added in the order of their places ({@link HelperNames}). Calls of the same
     * container, line and text share one id: the text names the call's method, its result, receiver and argument
     * variables, so such calls (Tai-e's concatenation model appends an operand used twice by two equal calls) have the
     * same inputs and the same targets, and one row describes both. Each call keeps its own entry in the id map, so a
     * reader that counts calls (the operands of a concatenation) still counts both.
     */
    private void assignIds() {
        final SortedMap<String, JMethod> byKey = new TreeMap<>(CallGraphText.BYTE_ORDER);
        this.methodKeys.forEach((method, key) -> {
            if (byKey.put(key, method) != null) {
                throw new IllegalStateException("two methods share the key " + key);
            }
        });
        final Map<JMethod, Integer> methods = new HashMap<>();
        byKey.values().forEach(method -> methods.put(method, methods.size()));
        this.methodIds = methods;
        final List<Invoke> calls = new ArrayList<>(this.syntheticCalls.keySet());
        final Comparator<Invoke> order = Comparator.comparingInt((Invoke call) -> this.methodId(call.getContainer()))
                .thenComparingInt(Invoke::getLineNumber)
                .thenComparing(HelperNames::sortable, CallGraphText.BYTE_ORDER);
        calls.sort(order);
        final Map<Invoke, Integer> ids = new HashMap<>();
        int next = 0;
        for (int call = 0; call < calls.size(); call++) {
            if (call > 0 && order.compare(calls.get(call - 1), calls.get(call)) != 0) {
                next++;
            }
            ids.put(calls.get(call), next);
        }
        this.syntheticIds = ids;
        this.syntheticCount = calls.isEmpty() ? 0 : next + 1;
    }

    private int methodId(final JMethod method) {
        final Integer id = this.methodIds.get(method);
        if (id == null) {
            throw new IllegalStateException("a method no family registered: " + CallGraphDump.key(method));
        }
        return id;
    }

    private String methodKey(final JMethod method) {
        final String key = this.methodKeys.get(method);
        if (key == null) {
            throw new IllegalStateException("a method no family registered: " + CallGraphDump.key(method));
        }
        return key;
    }

    /**
     * The text of a call site within its container, as a context or object text writes it ({@link ContextText.Sites}),
     * from what the site is in the program, never from identity or the solve's order: a call of its container's IR by
     * its statement index (the text of every earlier export); a call {@link ObjectMethodsPlugin} generated, which has
     * no index of its own, by the statement index of the invokedynamic site it stands for and its place among that
     * site's generated calls ({@code objectmethods 7.1}). Without this, two generated calls of one record method that
     * each give a callee its call-site context (a library callback caller under {@code context-library-callbacks})
     * wrote one text, {@code [-1]}, for two contexts. Any other added call (Tai-e's concatenation and
     * {@code doPrivileged} models, the solver's {@code Finalizer#register}) keeps Tai-e's index -1, as in every earlier
     * export: its synthetic call id is ordered by texts that name the plugins' temporaries by a run counter, so it is
     * no content-based name, and two such calls of one method that give contexts still fail the export
     * ({@link #sortedByKey}) rather than being told apart by solve order.
     *
     * @throws IllegalStateException if a generated call's site is no call of its container's IR
     */
    private static String siteText(final Invoke site, final ObjectMethodsSites records) {
        final Invoke origin = inIr(site) ? null : records.origin(site);
        if (origin == null) {
            return ContextText.place(site);
        }
        if (!inIr(origin)) {
            throw new IllegalStateException("the record method site of a generated call in "
                    + CallGraphDump.key(site.getContainer()) + " is no call of its container's IR");
        }
        return "objectmethods " + origin.getIndex() + "." + records.place(site);
    }

    /** The site reference of a registered call within its container. */
    private int ref(final Invoke invoke) {
        final Integer synthetic = this.syntheticIds.get(invoke);
        return synthetic == null ? SolvedGraph.siteRef(invoke.getIndex(), false) : SolvedGraph.siteRef(synthetic, true);
    }

    /** The calls as sites (container and reference), sorted. */
    private SolvedGraph.Sites sites(final List<Invoke> calls) {
        final List<long[]> pairs = new ArrayList<>(calls.size());
        for (final Invoke call : calls) {
            pairs.add(new long[] {this.methodId(call.getContainer()), this.ref(call)});
        }
        return sortedSites(pairs);
    }

    private static SolvedGraph.Sites sortedSites(final List<long[]> pairs) {
        pairs.sort(Comparator.comparingLong((long[] pair) -> pair[0]).thenComparingLong(pair -> pair[1]));
        final int[] flat = new int[2 * pairs.size()];
        for (int entry = 0; entry < pairs.size(); entry++) {
            flat[2 * entry] = (int) pairs.get(entry)[0];
            flat[2 * entry + 1] = (int) pairs.get(entry)[1];
        }
        return new SolvedGraph.Sites(flat);
    }

    /** The IR fingerprint: statement count, invoke count, crc32 over each invoke's index and method reference. */
    static int[] fingerprint(final IR ir, final List<Invoke> invokes) {
        final CRC32 crc = new CRC32();
        for (final Invoke invoke : invokes) {
            crc.update((invoke.getIndex() + " " + methodRef(invoke) + "\n").getBytes(StandardCharsets.UTF_8));
        }
        return new int[] {ir.getStmts().size(), invokes.size(), (int) crc.getValue()};
    }

    /**
     * The text of a call's method reference: {@code owner#subsignature}, or for an invokedynamic call, which has no
     * method reference, its bootstrap method's reference followed by its name and method type.
     */
    private static String methodRef(final Invoke invoke) {
        if (invoke.getInvokeExp() instanceof InvokeDynamic dynamic) {
            final var bootstrap = dynamic.getBootstrapMethodRef();
            return bootstrap.getDeclaringClass().getName() + "#" + bootstrap.getSubsignature() + " "
                    + dynamic.getMethodName() + dynamic.getMethodType();
        }
        return invoke.getMethodRef().getDeclaringClass().getName() + "#"
                + invoke.getMethodRef().getSubsignature();
    }

    /** Whether the result of an invokedynamic site received an object in some context. */
    private boolean receivedObject(final Invoke invoke) {
        final Var result = invoke.getLValue();
        if (result == null) {
            return false;
        }
        for (final CSVar variable : this.solver.getCSManager().getCSVarsOf(result)) {
            final PointsToSet objects = variable.getPointsToSet();
            if (objects != null && !objects.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The context ids: 0 for the empty context, then the others in the order of their texts, which write each element
     * by what identifies it in the program.
     */
    private static Map<Context, Integer> contextIds(final List<CSMethod> nodes, final ContextText texts) {
        final IdentityHashMap<Context, Boolean> distinct = new IdentityHashMap<>();
        nodes.forEach(node -> distinct.put(node.getContext(), Boolean.TRUE));
        final List<Context> sorted = sortedByKey(
                distinct.keySet(), context -> (context.getLength() == 0 ? "0" : "1") + texts.of(context), "contexts");
        final Map<Context, Integer> ids = new HashMap<>();
        sorted.forEach(context -> ids.put(context, ids.size()));
        return ids;
    }

    private static String[] contextTexts(final Map<Context, Integer> ids, final ContextText contextTexts) {
        final String[] texts = new String[ids.size()];
        ids.forEach((context, id) -> texts[id] = contextTexts.of(context));
        return texts;
    }

    /**
     * Sorts distinct elements by a key in byte order. The key must tell every two elements apart, so that the order,
     * and the ids taken from it, do not depend on the order the elements were met in.
     *
     * @param elements the distinct elements
     * @param key the key of an element, from its content
     * @param family what the elements are, for the message
     * @param <T> the element type
     * @return the elements in key order
     * @throws IllegalStateException if two elements share a key
     */
    static <T> List<T> sortedByKey(
            final Collection<T> elements, final Function<? super T, String> key, final String family) {
        final SortedMap<String, T> byKey = new TreeMap<>(CallGraphText.BYTE_ORDER);
        for (final T element : elements) {
            final String text = key.apply(element);
            if (byKey.put(text, element) != null) {
                throw new IllegalStateException("two " + family + " share the key " + text);
            }
        }
        return new ArrayList<>(byKey.values());
    }

    /**
     * A sort key of an object that names it by its kind, type, container and allocation, never by its identity.
     *
     * @param object the object
     * @param methodKeys the key of a method
     * @param refs the site reference of a call within its container
     * @param sites the text of a call site within its container inside a context or object text (a lazy member
     *     placeholder's context)
     * @return the key
     */
    static String objectKey(
            final Obj object,
            final Function<JMethod, String> methodKeys,
            final ToIntFunction<Invoke> refs,
            final ContextText.Sites sites) {
        final StringBuilder key = new StringBuilder();
        key.append(kind(object).number())
                .append('\t')
                .append(object.getType().getName())
                .append('\t');
        container(object).ifPresent(method -> key.append(methodKeys.apply(method)));
        key.append('\t');
        if (object instanceof NewObj created) {
            key.append(ContextText.place(created.getAllocation()));
        } else if (object instanceof MockObj mock) {
            key.append(mock.getDescriptor().string()).append('\t');
            if (mock.getAllocation() instanceof Invoke invoke) {
                key.append(refs.applyAsInt(invoke));
            } else {
                key.append(ContextText.mockAllocation(mock, sites));
            }
        } else if (object instanceof MergedObj merged) {
            merged.getAllocation().stream()
                    .map(part -> objectKey(part, methodKeys, refs, sites))
                    .sorted(CallGraphText.BYTE_ORDER)
                    .forEach(part -> key.append('[').append(part).append(']'));
        } else {
            key.append(ContextText.object(object, sites));
        }
        return key.toString();
    }

    /**
     * The method an object is made in. None for a merged object: the analysis answers with the method of the object it
     * got first, which depends on the solve order; its parts name all of them.
     */
    private static Optional<JMethod> container(final Obj object) {
        return object instanceof MergedObj ? Optional.empty() : object.getContainerMethod();
    }

    private static SolvedGraph.ObjectKind kind(final Obj object) {
        if (object instanceof NewObj) {
            return SolvedGraph.ObjectKind.NEW;
        }
        if (object instanceof MockObj) {
            return SolvedGraph.ObjectKind.MOCK;
        }
        if (object instanceof MergedObj) {
            return SolvedGraph.ObjectKind.MERGED;
        }
        return SolvedGraph.ObjectKind.OTHER;
    }

    /**
     * The distinct receiver sets by content, sorted; fills per collected points-to set its set id.
     */
    private static SolvedGraph.Rows receiverSets(
            final List<List<Obj>> slotObjects, final Map<Obj, Integer> objectIds, final int[] slotSets) {
        final List<int[]> contents = new ArrayList<>(slotObjects.size());
        for (final List<Obj> objects : slotObjects) {
            final int[] ids = new int[objects.size()];
            for (int index = 0; index < ids.length; index++) {
                ids[index] = id(objectIds, objects.get(index));
            }
            Arrays.sort(ids);
            contents.add(ids);
        }
        final SortedMap<int[], Integer> distinct = new TreeMap<>(Arrays::compare);
        contents.forEach(ids -> distinct.put(ids, 0));
        final int[] starts = new int[distinct.size() + 1];
        final List<int[]> ordered = new ArrayList<>(distinct.keySet());
        int total = 0;
        for (int set = 0; set < ordered.size(); set++) {
            distinct.put(ordered.get(set), set);
            total += ordered.get(set).length;
            starts[set + 1] = total;
        }
        final int[] values = new int[total];
        for (int set = 0; set < ordered.size(); set++) {
            System.arraycopy(ordered.get(set), 0, values, starts[set], ordered.get(set).length);
        }
        for (int slot = 0; slot < contents.size(); slot++) {
            slotSets[slot] = id(distinct, contents.get(slot));
        }
        return new SolvedGraph.Rows(starts, values);
    }

    private SolvedGraph.Edges edges(
            final List<CSMethod> nodes,
            final Map<CSMethod, List<CSCallSite>> sitesOf,
            final Map<CSMethod, Integer> nodeIds,
            final IdentityHashMap<CSCallSite, Integer> siteSlots,
            final int[] slotSets,
            final UpcallPlugin.@Nullable Edges upcalls) {
        final int[] siteStarts = new int[nodes.size() + 1];
        final List<Integer> siteRefs = new ArrayList<>();
        final List<Integer> receivers = new ArrayList<>();
        final List<Integer> calleeStarts = new ArrayList<>(List.of(0));
        final List<long[]> callees = new ArrayList<>();
        for (int node = 0; node < nodes.size(); node++) {
            final List<CSCallSite> sites = new ArrayList<>(sitesOf.get(nodes.get(node)));
            sites.sort(Comparator.comparingInt(site -> this.ref(site.getCallSite())));
            for (final CSCallSite site : sites) {
                siteRefs.add(this.ref(site.getCallSite()));
                final Integer slot = siteSlots.get(site);
                receivers.add(slot == null ? SolvedGraph.NONE : slotSets[slot]);
                final List<long[]> targets = new ArrayList<>();
                for (final Edge<CSCallSite, CSMethod> edge : site.getEdges()) {
                    final Invoke call = site.getCallSite();
                    final boolean upcall = upcalls != null
                            && upcalls.contains(call, edge.getCallee().getMethod());
                    final int flag = CallKinds.number(edge.getKind()) | (upcall ? SolvedGraph.UPCALL_EDGE : 0);
                    targets.add(new long[] {id(nodeIds, edge.getCallee()), flag});
                }
                targets.sort(Comparator.comparingLong((long[] pair) -> pair[0]).thenComparingLong(pair -> pair[1]));
                callees.addAll(targets);
                calleeStarts.add(callees.size());
            }
            siteStarts[node + 1] = siteRefs.size();
        }
        final int[] calleeIds = new int[callees.size()];
        final int[] flags = new int[callees.size()];
        for (int edge = 0; edge < callees.size(); edge++) {
            calleeIds[edge] = (int) callees.get(edge)[0];
            flags[edge] = (int) callees.get(edge)[1];
        }
        return new SolvedGraph.Edges(
                new SolvedGraph.Rows(siteStarts, ints(siteRefs)),
                ints(receivers),
                new SolvedGraph.Rows(ints(calleeStarts), calleeIds),
                flags);
    }

    private SolvedGraph.Program program(
            final Set<JMethod> reached, final Set<JMethod> entries, final Map<JMethod, int[]> fingerprints) {
        final String[] keys = new String[this.methodIds.size()];
        final int[] flags = new int[keys.length];
        final int[] prints = new int[keys.length * SolvedGraph.FINGERPRINT_WIDTH];
        this.methodIds.forEach((method, id) -> {
            keys[id] = this.methodKeys.getOrDefault(method, "");
            flags[id] = (this.client.contains(method.getDeclaringClass()) ? SolvedGraph.CLIENT : 0)
                    | (entries.contains(method) ? SolvedGraph.ENTRY : 0)
                    | (reached.contains(method) ? SolvedGraph.REACHED : 0)
                    | (this.processed.contains(method) ? SolvedGraph.PROCESSED : 0);
            final int[] print = fingerprints.get(method);
            if (print != null) {
                System.arraycopy(print, 0, prints, id * SolvedGraph.FINGERPRINT_WIDTH, SolvedGraph.FINGERPRINT_WIDTH);
            }
        });
        final String[] phantoms = this.solver
                .getHierarchy()
                .allClasses()
                .filter(JClass::isPhantom)
                .map(type -> type.getName().replace('.', '/'))
                .sorted(CallGraphText.BYTE_ORDER)
                .toArray(String[]::new);
        return new SolvedGraph.Program(keys, flags, prints, phantoms);
    }

    private SolvedGraph.Objects objects(final List<Obj> sorted) {
        final int count = sorted.size();
        final String[] types = new String[count];
        final int[] kinds = new int[count];
        final String[] descriptors = new String[count];
        final int[] containers = new int[count];
        final int[] flags = new int[count];
        final int[] partStarts = new int[count + 1];
        final List<Integer> parts = new ArrayList<>();
        final int[] allocations = new int[2 * count];
        for (int id = 0; id < count; id++) {
            final Obj object = sorted.get(id);
            types[id] = object.getType().getName();
            kinds[id] = kind(object).number();
            descriptors[id] =
                    object instanceof MockObj mock ? mock.getDescriptor().string() : "";
            containers[id] = container(object).map(this::methodId).orElse(SolvedGraph.NONE);
            flags[id] = object instanceof MockObj mock && CallGraphEntries.isReceiver(mock) ? SolvedGraph.RECEIVER : 0;
            if (object instanceof MergedObj merged) {
                merged.getAllocation().stream()
                        .flatMap(part -> part.getContainerMethod().stream())
                        .map(this::methodId)
                        .distinct()
                        .sorted()
                        .forEach(parts::add);
            }
            partStarts[id + 1] = parts.size();
            allocations[2 * id] = SolvedGraph.NONE;
            // an allocation the solver or a plugin added stands in no body: no statement index names it
            if (object instanceof NewObj created && created.getAllocation().getIndex() >= 0) {
                allocations[2 * id] = this.methodId(created.getAllocation().getContainer());
                allocations[2 * id + 1] =
                        SolvedGraph.siteRef(created.getAllocation().getIndex(), false);
            } else if (object instanceof MockObj mock && mock.getAllocation() instanceof Invoke invoke) {
                allocations[2 * id] = this.methodId(invoke.getContainer());
                allocations[2 * id + 1] = this.ref(invoke);
            }
        }
        return new SolvedGraph.Objects(
                types,
                kinds,
                descriptors,
                containers,
                flags,
                new SolvedGraph.Rows(partStarts, ints(parts)),
                new SolvedGraph.Sites(allocations));
    }

    private SolvedGraph.Synthetic synthetic(final ObjectMethodsSites records) {
        final Invoke[] calls = new Invoke[this.syntheticCount];
        this.syntheticIds.forEach((call, id) -> {
            if (calls[id] == null) {
                calls[id] = call;
            }
        });
        final IdentityHashMap<Var, Integer> syntheticVars = new IdentityHashMap<>();
        final List<String> varTypes = new ArrayList<>();
        final int[] containers = new int[calls.length];
        final int[] kinds = new int[calls.length];
        final String[] methodRefs = new String[calls.length];
        final int[] lines = new int[calls.length];
        final int[] varStarts = new int[calls.length + 1];
        final List<Integer> vars = new ArrayList<>();
        final int[] origins = new int[2 * calls.length];
        for (int id = 0; id < calls.length; id++) {
            final Invoke call = calls[id];
            final JMethod container = call.getContainer();
            containers[id] = this.methodId(container);
            kinds[id] = CallKinds.number(CallGraphs.getCallKind(call));
            methodRefs[id] = methodRef(call);
            lines[id] = call.getLineNumber() < 0 ? SolvedGraph.NONE : call.getLineNumber();
            vars.add(varRef(container, call.getLValue(), syntheticVars, varTypes));
            vars.add(varRef(
                    container,
                    call.getInvokeExp() instanceof InvokeInstanceExp instance ? instance.getBase() : null,
                    syntheticVars,
                    varTypes));
            for (final Var argument : call.getInvokeExp().getArgs()) {
                vars.add(varRef(container, argument, syntheticVars, varTypes));
            }
            varStarts[id + 1] = vars.size();
            final Invoke origin = records.origin(call);
            origins[2 * id] = origin == null ? SolvedGraph.NONE : this.methodId(origin.getContainer());
            origins[2 * id + 1] = origin == null ? 0 : this.ref(origin);
        }
        return new SolvedGraph.Synthetic(
                varTypes.toArray(String[]::new),
                containers,
                kinds,
                methodRefs,
                lines,
                new SolvedGraph.Rows(varStarts, ints(vars)),
                new SolvedGraph.Sites(origins));
    }

    /** The reference of a variable of a synthetic call: its index in the container's IR, or a synthetic id. */
    private static int varRef(
            final JMethod container,
            final @Nullable Var var,
            final IdentityHashMap<Var, Integer> syntheticVars,
            final List<String> varTypes) {
        if (var == null) {
            return SolvedGraph.NONE;
        }
        if (!container.isAbstract()) {
            final IR ir = container.getIR();
            final int index = var.getIndex();
            if (index >= 0 && index < ir.getVars().size() && var.equals(ir.getVar(index))) {
                return SolvedGraph.Synthetic.varRef(index, false);
            }
        }
        final Integer known = syntheticVars.get(var);
        if (known != null) {
            return SolvedGraph.Synthetic.varRef(known, true);
        }
        syntheticVars.put(var, varTypes.size());
        varTypes.add(var.getType().getName());
        return SolvedGraph.Synthetic.varRef(varTypes.size() - 1, true);
    }

    private SolvedGraph.Plugins plugins(
            final ObjectMethodsSites records,
            final List<Invoke> modelled,
            final List<Invoke> refused,
            final List<Invoke> unresolvedHandles,
            final List<Invoke> unknownClasses,
            final List<Invoke> registering,
            final UpcallPlugin.@Nullable Edges upcalls,
            final Map<JMethod, List<New>> dropped,
            final List<Invoke> falseInstanceOf) {
        final SolvedGraph.Sites refusedSites = this.sites(refused);
        final Map<Long, Invoke> refusedBySite = new HashMap<>();
        refused.forEach(call -> refusedBySite.put(pairKey(this.methodId(call.getContainer()), this.ref(call)), call));
        final List<String> refusals = new ArrayList<>();
        for (int entry = 0; entry < refusedSites.size(); entry++) {
            final Invoke call = refusedBySite.get(pairKey(refusedSites.method(entry), refusedSites.ref(entry)));
            final ObjectMethodsSiteModel.Refusal refusal = call == null ? null : records.refusal(call);
            if (refusal == null) {
                throw new IllegalStateException("a refused record method site lost its refusal");
            }
            refusals.add(refusal.text());
        }
        final SolvedGraph.Sites registeringSites = this.sites(registering);
        final Map<Long, Invoke> registeringBySite = new HashMap<>();
        registering.forEach(
                call -> registeringBySite.put(pairKey(this.methodId(call.getContainer()), this.ref(call)), call));
        final int[] callbackStarts = new int[registeringSites.size() + 1];
        final List<Integer> callbacks = new ArrayList<>();
        for (int entry = 0; entry < registeringSites.size(); entry++) {
            final Invoke call =
                    registeringBySite.get(pairKey(registeringSites.method(entry), registeringSites.ref(entry)));
            if (call != null && upcalls != null) {
                upcalls.registered(call).stream().map(this::methodId).sorted().forEach(callbacks::add);
            }
            callbackStarts[entry + 1] = callbacks.size();
        }
        final List<long[]> droppedPairs = new ArrayList<>();
        dropped.forEach((method, allocations) -> allocations.forEach(
                allocation -> droppedPairs.add(new long[] {this.methodId(method), allocation.getIndex()})));
        final List<long[]> falseInstanceOfPairs = new ArrayList<>(falseInstanceOf.size());
        falseInstanceOf.forEach(
                call -> falseInstanceOfPairs.add(new long[] {this.methodId(call.getContainer()), call.getIndex()}));
        return new SolvedGraph.Plugins(
                this.sites(modelled),
                refusedSites,
                refusals,
                this.sites(unresolvedHandles),
                this.sites(unknownClasses),
                registeringSites,
                new SolvedGraph.Rows(callbackStarts, ints(callbacks)),
                sortedSites(droppedPairs),
                sortedSites(falseInstanceOfPairs));
    }

    private static long pairKey(final int method, final int ref) {
        return ((long) method << Integer.SIZE) | Integer.toUnsignedLong(ref);
    }

    private static int[] ints(final List<Integer> values) {
        final int[] array = new int[values.size()];
        for (int index = 0; index < array.length; index++) {
            array[index] = values.get(index);
        }
        return array;
    }
}
