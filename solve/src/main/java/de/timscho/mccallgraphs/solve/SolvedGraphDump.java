package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.AbstractList;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.World;
import pascal.taie.analysis.graph.callgraph.CallGraphs;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.analysis.pta.core.heap.Descriptor;
import pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis;
import pascal.taie.ir.exp.InvokeDynamic;
import pascal.taie.ir.exp.InvokeExp;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.MethodHandle;
import pascal.taie.ir.exp.NewInstance;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.FieldStmt;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.Type;
import pascal.taie.language.type.TypeSystem;

/**
 * Builds the call graph text of a finished solve from its solved export ({@link SolvedGraph}) and the world the solve
 * analysed, never from the solver: the same code serves the solve's own dump ({@link CallGraphDump}, in the solve's JVM)
 * and the replay of a verified export ({@link CallGraphRun}'s {@code replay} mode, in a JVM that builds the same world
 * without the pointer analysis), so both write the same text. The world gives what the solve did not compute (the IR,
 * already checked against the solve's by {@link CallGraphReplay}, the class hierarchy and the client jar's bytecode
 * indexes); every solve fact comes from the export.
 *
 * <p>The graph holds every reached method of the analysed application (the client jar), every call site of one with its
 * bytecode index and the methods it may call, the client methods library code reaches from a library callee of a site
 * as that site's passages ({@link LibraryPassages}), everything the analysis did not resolve, and the calls without a
 * target that are proved dead ({@link AbsentReceivers}, {@link CallGraphWriter.Unresolved#DEAD}). Not resolved is each
 * invokedynamic site neither the lambda model nor {@link ObjectMethodsPlugin} covers (a bootstrap other than the lambda
 * metafactory whose site that plugin did not model, with its reason when it refused the site, or a metafactory site
 * whose result received no object), each call the analysis reported unresolved, each call of a native method or of a library
 * wrapper of one ({@link LibraryDowncalls}), each {@code VarHandle} access whose handle {@link VarHandlePlugin} did not resolve and each class the analysis could not
 * find. A call site that matches no instruction of its class file fails the build, and so does a call the analysis
 * added to a client method that {@link SyntheticSites} cannot place at the instruction it stands for. A string
 * concatenation site whose model {@link SyntheticSites} placed is modelled and not listed. A client site is listed as
 * well when the library-only closure of a library callee of it holds a call the analysis left unresolved or a
 * registering call of {@link UpcallPlugin}, so that its passages are incomplete
 * ({@link CallGraphWriter.Unresolved#PASSAGE}). A lower bound of the client methods the analysis's entries reach by call
 * edges on real objects ({@link MainReach}) is written as the main reach ({@link CallGraphWriter#setMainReached}). The
 * client call sites the export lists behind a false {@code instanceof} test ({@link FalseInstanceOf}) are written at
 * their bytecode indexes ({@link CallGraphWriter#setFalseInstanceOfSites}), except under {@code only-app}: there a
 * value from library code the solver did not process points to no object it can hold, so neither the file nor its
 * count is written.
 *
 * <p>The call sites of a context method are its IR's calls and the calls the solver or a plugin added (synthetic calls).
 * The main reach follows the IR's calls only, as Tai-e's {@code CallGraph#getCallSitesIn} does, which the solve's dump
 * read. The passages follow the added calls of library code as well: a library record's generated {@code hashCode},
 * {@code equals} or {@code toString}, or the model of a library string concatenation, calls client code that no IR call
 * of the library names. The edges of the added calls of client code are written at the instruction they stand for. Calls of one container, line and text share one synthetic id in the export, so the count of calls an
 * added id stands for is the most often a context method lists it.
 */
final class SolvedGraphDump {

    /** The class of the bootstrap whose sites the lambda model resolves. */
    private static final String LAMBDA_FACTORY = "java.lang.invoke.LambdaMetafactory";

    /** The bootstrap method of the lambda model. */
    private static final String LAMBDA_BOOTSTRAP = "metafactory";

    /** The fork's class that types a lambda metafactory call's object and makes the lambda model's classes. */
    private static final String LAMBDA_CLASSES = "pascal.taie.analysis.pta.plugin.invokedynamic.LambdaClasses";

    /** The prefix of the names of the classes the lambda model makes ({@code LambdaClasses}, private there). */
    private static final String LAMBDA_MODEL_PREFIX = "pascal.taie.lambda.Lambda$";

    /** The Java version from which Tai-e runs the lambda model whatever the options name. */
    private static final int LAMBDA_MODEL_JAVA = 8;

    /** The context id of the empty context, under which the analysis enters its entries. */
    private static final int EMPTY_CONTEXT = 0;

    /**
     * What the run adds to the export: the inputs the graph's rules read that are no solve fact.
     *
     * @param clientJar the client jar, whose class files give the call sites' bytecode indexes
     * @param client the client's classes
     * @param entries the profile's further entries, as method keys
     * @param roots the fingerprint roots, as method keys
     * @param onlyApp whether the analysis processed the bodies of application methods only (its option
     *     {@code only-app})
     * @param analysedLibraries the library prefixes whose bodies alone of the library code the analysis processed
     *     ({@link LibraryScopePlugin}), as internal names; empty when it processed every library body or, under
     *     {@code onlyApp}, none
     * @param noServer whether the analysis ran {@link NoServerPlugin}, so the graph lists its dropped allocations
     */
    record Run(
            Path clientJar,
            ClientClasses client,
            List<String> entries,
            List<String> roots,
            boolean onlyApp,
            List<String> analysedLibraries,
            boolean noServer) {

        /** Copies the lists; refuses library prefixes beside {@code onlyApp}. */
        Run {
            entries = List.copyOf(entries);
            roots = List.copyOf(roots);
            analysedLibraries = List.copyOf(analysedLibraries);
            if (onlyApp && !analysedLibraries.isEmpty()) {
                throw new IllegalArgumentException("an app-only run analyses no library prefixes");
            }
        }

        /** Whether the analysis processed every body: neither app-only nor restricted to library prefixes. */
        boolean fullScope() {
            return !this.onlyApp && this.analysedLibraries.isEmpty();
        }

        /**
         * Whether the analysis processed a method's body under this run's scope. A library body that Tai-e's own
         * plugins start before {@link LibraryScopePlugin} (an implicit entry, the main class's initialization) may
         * have been processed outside the prefixes; it counts as unprocessed, which only adds unresolved passages.
         *
         * @param body the method
         * @return whether its body was processed
         */
        boolean processes(final JMethod body) {
            if (this.fullScope()) {
                return true;
            }
            return this.onlyApp
                    ? body.isApplication()
                    : LibraryScopePlugin.analyses(this.analysedLibraries, body.getDeclaringClass());
        }
    }

    /**
     * An invokedynamic site the census found unmodelled, listed once the edges show that the analysis placed no model
     * of it.
     */
    private record UnmodelledSite(Invoke site, String caller, int bci, String detail) {}

    /** A call of a reached client method's IR with its container's id and its bytecode index. */
    private record CensusSite(Invoke invoke, int method, int bci) {}

    private final SolvedGraph graph;
    private final CallGraphReplay replay;
    private final ClassHierarchy hierarchy;
    private final TypeSystem types;
    private final Run run;
    private final String[] keys;
    private final int[] flags;
    private final int[] nodeMethods;
    private final int[] nodeContexts;
    private final String[] contexts;
    private final SolvedGraph.Rows sites;
    private final SolvedGraph.Rows callees;
    private final int[] edgeFlags;
    private final boolean contextSensitive;
    private final Set<String> phantoms;
    private final Set<Long> modelled;
    private final Map<Long, String> refusals;
    private final Set<Long> unresolvedHandles;
    private final Set<Long> unknownClasses;
    private final Map<Long, int[]> callbacks;
    private final Set<Long> heldResults;
    private final Set<Long> unresolvedCalls;

    /** The proof that a call without targets never runs. */
    private final AbsentReceivers absent;

    private SolvedGraphDump(
            final SolvedGraph graph,
            final CallGraphReplay replay,
            final ClassHierarchy hierarchy,
            final TypeSystem types,
            final Run run) {
        this.graph = graph;
        this.replay = replay;
        this.hierarchy = hierarchy;
        this.types = types;
        this.run = run;
        this.keys = graph.program().methodKeys();
        this.flags = graph.program().methodFlags();
        this.nodeMethods = graph.graph().nodeMethods();
        this.nodeContexts = graph.graph().nodeContexts();
        this.contexts = graph.graph().contexts();
        this.sites = graph.graph().edges().sites();
        this.callees = graph.graph().edges().callees();
        this.edgeFlags = graph.graph().edges().edgeFlags();
        this.contextSensitive = graph.header().contextSensitive();
        this.phantoms = Set.of(graph.program().phantoms());
        final SolvedGraph.Plugins plugins = graph.plugins();
        this.modelled = siteSet(plugins.modelled());
        this.refusals = new HashMap<>();
        for (int entry = 0; entry < plugins.refused().size(); entry++) {
            this.refusals.put(
                    site(plugins.refused().method(entry), plugins.refused().ref(entry)),
                    plugins.refusals().get(entry));
        }
        this.unresolvedHandles = siteSet(plugins.unresolvedHandles());
        this.unknownClasses = siteSet(plugins.unknownClasses());
        this.callbacks = new HashMap<>();
        for (int entry = 0; entry < plugins.registering().size(); entry++) {
            this.callbacks.put(
                    site(
                            plugins.registering().method(entry),
                            plugins.registering().ref(entry)),
                    Arrays.copyOfRange(
                            plugins.callbacks().values(),
                            plugins.callbacks().start(entry),
                            plugins.callbacks().end(entry)));
        }
        this.heldResults = siteSet(graph.graph().receivers().heldResults());
        this.unresolvedCalls = siteSet(graph.unresolved());
        this.absent = new AbsentReceivers(CallGraphRun.instancelessClasses());
    }

    /**
     * Builds the call graph of an export: a writer holding every row, which the caller writes under its key.
     *
     * <p>Cost: one pass over the export's nodes, sites and edges for the edges, one for the main reach and one for the
     * added calls, plus the IR of the reached client methods (the census) and of the library methods the passages
     * visit; all over the IR {@link CallGraphReplay#resolve} built and checked.
     *
     * @param graph the export
     * @param replay the export's ids resolved against the world
     * @param hierarchy the class hierarchy of that world
     * @param run what the run adds to the export
     * @return the writer
     * @throws IOException if the client jar cannot be read
     * @throws IllegalStateException if a call site matches no instruction of its class file, an added call stands for
     *     no unique instruction, an entry has no node in the empty context or the export lacks a fact the graph needs
     */
    static CallGraphWriter writer(
            final SolvedGraph graph, final CallGraphReplay replay, final ClassHierarchy hierarchy, final Run run)
            throws IOException {
        final TypeSystem types = World.get().getTypeSystem();
        addLambdaModelClasses(graph, replay, hierarchy, types);
        return new SolvedGraphDump(graph, replay, hierarchy, types, run).build();
    }

    /**
     * Gives the world the classes the lambda model made in the solve, so that an object the model typed by one of them
     * has its class here and a call on it dispatches as in the solve (to the class's interface methods, the interfaces'
     * default methods or {@code Object}'s).
     *
     * <p>The lambda model types the object of each lambda metafactory call of a method whose body the solve processed:
     * by its functional interface, or, for a call that names further interfaces (an {@code altMetafactory} call, such as
     * a serializable lambda) or whose interface method shadows one of {@code Object} or a default method, by a class of
     * its own named {@value #LAMBDA_MODEL_PREFIX}..., which it adds to the class hierarchy. Those classes exist only in
     * the world that ran the model; a replay builds the world without the analysis and would name such an object by a
     * type without a class. So the model's own typing runs here over the same calls, in method id order; in the solve's
     * world it finds every class made already and adds none. It runs when the solve ran the model: Tai-e adds it for
     * Java {@value #LAMBDA_MODEL_JAVA} and later, and the options may name it, in which case its classes are the types
     * of exported objects. It runs before anything asks the type system for such a type, which keeps the first class
     * type of a name.
     *
     * <p>The typing ({@code LambdaClasses#typeOf}, {@code LambdaAnalysis#isLambdaMetaFactory}) is package-private in
     * the fork, and a class of this project in the fork's package would be a solve side source ({@link CallGraphKey}),
     * which changes the key every solved export was written under and makes the replay refuse them; so it is called
     * reflectively from this text side class.
     *
     * <p>Cost: one pass over the statements of the processed methods' IR, which {@link CallGraphReplay#resolve} built.
     *
     * @throws IllegalStateException if the fork's typing cannot be called or fails, or an exported object has a type of
     *     the lambda model whose class the world still lacks
     */
    private static void addLambdaModelClasses(
            final SolvedGraph graph,
            final CallGraphReplay replay,
            final ClassHierarchy hierarchy,
            final TypeSystem types) {
        final String[] objectTypes = graph.objects().types();
        if (World.get().getOptions().getJavaVersion() < LAMBDA_MODEL_JAVA
                && Arrays.stream(objectTypes).noneMatch(SolvedGraphDump::isLambdaModelName)) {
            return;
        }
        final LambdaTyping typing = LambdaTyping.of(hierarchy, types);
        final int[] methodFlags = graph.program().methodFlags();
        for (int method = 0; method < methodFlags.length; method++) {
            final JMethod body = replay.method(method);
            if ((methodFlags[method] & SolvedGraph.PROCESSED) != 0 && !body.isAbstract() && !body.isNative()) {
                typing.typeLambdaCalls(body);
            }
        }
        requireLambdaModelClasses(objectTypes, types);
    }

    /**
     * Checks that every exported object type of the lambda model names a class of the world.
     *
     * @throws IllegalStateException if one names no class
     */
    private static void requireLambdaModelClasses(final String[] objectTypes, final TypeSystem types) {
        for (final String name : objectTypes) {
            if (isLambdaModelName(name)
                    && !(types.getType(name.replace("[]", "")) instanceof ClassType type && type.getJClass() != null)) {
                throw new IllegalStateException("the export holds an object of the lambda model's class " + name
                        + ", which typing the processed methods' lambda calls did not add to the world");
            }
        }
    }

    /**
     * The fork's lambda model typing, called reflectively ({@link #addLambdaModelClasses}).
     *
     * @param model the fork's {@code LambdaClasses} of the world
     * @param typeOf its {@code typeOf(InvokeDynamic)}
     * @param isLambdaCall {@code LambdaAnalysis#isLambdaMetaFactory(Invoke)}
     */
    private record LambdaTyping(Object model, Method typeOf, Method isLambdaCall) {

        /**
         * Makes the fork's typing for a world.
         *
         * @throws IllegalStateException if the fork's typing cannot be reached
         */
        static LambdaTyping of(final ClassHierarchy hierarchy, final TypeSystem types) {
            try {
                final Class<?> classes = Class.forName(LAMBDA_CLASSES, true, LambdaAnalysis.class.getClassLoader());
                final Constructor<?> create = classes.getDeclaredConstructor(ClassHierarchy.class, TypeSystem.class);
                create.setAccessible(true);
                final Method typeOf = classes.getDeclaredMethod("typeOf", InvokeDynamic.class);
                typeOf.setAccessible(true);
                final Method isLambdaCall = LambdaAnalysis.class.getDeclaredMethod("isLambdaMetaFactory", Invoke.class);
                isLambdaCall.setAccessible(true);
                return new LambdaTyping(create.newInstance(hierarchy, types), typeOf, isLambdaCall);
            } catch (final ReflectiveOperationException e) {
                throw new IllegalStateException("the lambda model's typing of the fork cannot be called", e);
            }
        }

        /** Types every lambda metafactory call of a method's IR as the lambda model does. */
        void typeLambdaCalls(final JMethod body) {
            for (final Stmt stmt : body.getIR()) {
                if (stmt instanceof Invoke call
                        && call.isDynamic()
                        && (boolean) callTyping(this.isLambdaCall, null, call)) {
                    callTyping(this.typeOf, this.model, call.getInvokeExp());
                }
            }
        }
    }

    /** Calls a method of the fork's lambda model typing; its own failure is rethrown as it is. */
    private static Object callTyping(final Method typing, final @Nullable Object target, final Object argument) {
        try {
            return Objects.requireNonNull(typing.invoke(target, argument), typing.getName());
        } catch (final IllegalAccessException e) {
            throw new IllegalStateException("the lambda model's typing of the fork cannot be called", e);
        } catch (final InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            throw new IllegalStateException("the lambda model's typing failed", e.getCause());
        }
    }

    /** Whether a class name is one the lambda model gives the classes it makes. */
    private static boolean isLambdaModelName(final String name) {
        return name.startsWith(LAMBDA_MODEL_PREFIX);
    }

    private CallGraphWriter build() throws IOException {
        final CallGraphWriter writer = new CallGraphWriter(this.contextSensitive);
        writer.setReachedMethods(this.graph.header().reachedMethods());
        final Map<Invoke, Integer> bcis = new HashMap<>();
        final List<CensusSite> census = new ArrayList<>();
        final List<UnmodelledSite> unmodelled = new ArrayList<>();
        final Set<Long> withEdge = new HashSet<>();
        final SyntheticSites synthetic;
        try (BciIndex index = new BciIndex(this.run.clientJar())) {
            final WriterStep ofCensus = WriterStep.begin("graph: census");
            if (this.run.noServer()) {
                writer.setDroppedAllocations(this.droppedRows(index));
            }
            this.census(index, writer, bcis, census, unmodelled);
            this.recordFoldedCalls(index, writer);
            this.recordUnresolvedHandles(bcis, writer);
            this.recordUnknownClasses(bcis, writer);
            if (this.run.fullScope()) {
                writer.setFalseInstanceOfSites(this.falseInstanceOfRows(bcis));
            }
            ofCensus.end();
            final java.util.concurrent.FutureTask<Set<String>> mainReach =
                    new java.util.concurrent.FutureTask<>(this::mainReach);
            if (WriterThreads.isBeside(WriterThreads.Part.REACH)) {
                WriterThreads.started(WriterThreads.Part.REACH);
                new Thread(mainReach, "main reach").start();
            } else {
                mainReach.run();
            }
            final LibraryPassages<Integer> passages = new LibraryPassages<>(
                    this::libraryCallees, node -> this.isClient(this.nodeMethods[node]), this::holdsUnresolved);
            try {
                synthetic = this.recordEdges(index, bcis, new Sink(writer, passages, this.downcalls()), withEdge);
            } finally {
                // also when the edges fail: nothing may go on reading the solve once this method has ended
                awaitEnd(mainReach);
            }
            writer.setMainReached(result(mainReach));
        }
        for (final UnmodelledSite site : unmodelled) {
            if (!synthetic.isModelled(site.site())) {
                writer.addUnresolved(CallGraphWriter.Unresolved.INDY, site.caller(), site.bci(), site.detail());
            }
        }
        this.recordTargetless(census, bcis, withEdge, writer);
        for (final String phantom : this.graph.program().phantoms()) {
            writer.addPhantom(phantom);
        }
        return writer;
    }

    /** The library callees through whose wrappers a client site may leave the Java code the analysis sees. */
    private LibraryDowncalls downcalls() {
        return new LibraryDowncalls(
                this::libraryCallees,
                node -> this.replay.method(this.nodeMethods[node]),
                method -> method.isApplication() && !this.run.client().contains(method.getDeclaringClass()),
                this.run::processes,
                (node, call) -> this.hasSite(node, irRef(call)),
                this.hierarchy);
    }

    /** A call site's identity across the export: its container's method id and its site reference. */
    private static long site(final int method, final int ref) {
        return ((long) method << Integer.SIZE) | Integer.toUnsignedLong(ref);
    }

    private static Set<Long> siteSet(final SolvedGraph.Sites sites) {
        final Set<Long> set = new HashSet<>();
        for (int entry = 0; entry < sites.size(); entry++) {
            set.add(site(sites.method(entry), sites.ref(entry)));
        }
        return set;
    }

    /** The site reference of a call of its container's IR. */
    private static int irRef(final Invoke invoke) {
        return SolvedGraph.siteRef(invoke.getIndex(), false);
    }

    private boolean isClient(final int method) {
        return (this.flags[method] & SolvedGraph.CLIENT) != 0;
    }

    private boolean isReachedClient(final int method) {
        final int both = SolvedGraph.CLIENT | SolvedGraph.REACHED;
        return (this.flags[method] & both) == both;
    }

    private CallKind kind(final int edge) {
        return CallKinds.of(this.edgeFlags[edge] & SolvedGraph.KIND_MASK);
    }

    /**
     * The bytecode index of a call site of a reached client method's IR, null for a site of any other method and for
     * a synthetic call.
     */
    private @Nullable Integer bci(final Map<Invoke, Integer> bcis, final int method, final int ref) {
        if (SolvedGraph.isSynthetic(ref) || !this.isReachedClient(method)) {
            return null;
        }
        return bcis.get(this.replay.invoke(method, ref));
    }

    /**
     * The rows {@code caller \t bci} of the calls a false {@code instanceof} test guards. A call the census gave no
     * bytecode index is left out, so its site keeps its edges.
     *
     * @throws IllegalStateException if a listed statement is no call or its container no reached client method
     */
    private List<String> falseInstanceOfRows(final Map<Invoke, Integer> bcis) {
        final List<String> rows = new ArrayList<>();
        final SolvedGraph.Sites dead = this.graph.plugins().falseInstanceOf();
        for (int entry = 0; entry < dead.size(); entry++) {
            final int method = dead.method(entry);
            if (!this.isReachedClient(method)) {
                throw new IllegalStateException("the false instanceof call " + dead.ref(entry) + " of "
                        + this.keys[method] + " is in no reached client method");
            }
            final Stmt stmt = this.replay.method(method).getIR().getStmt(dead.ref(entry));
            if (!(stmt instanceof Invoke call)) {
                throw new IllegalStateException("the statement " + dead.ref(entry) + " of " + this.keys[method]
                        + " that a false instanceof test guards is no call");
            }
            final Integer bci = bcis.get(call);
            if (bci != null) {
                rows.add(this.keys[method] + "\t" + bci);
            }
        }
        return rows;
    }

    /** The rows of the allocations {@link NoServerPlugin} dropped, with their bytecode indexes. */
    private Collection<String> droppedRows(final BciIndex index) {
        final Map<JMethod, List<New>> byMethod = new HashMap<>();
        final SolvedGraph.Sites dropped = this.graph.plugins().dropped();
        for (int entry = 0; entry < dropped.size(); entry++) {
            final JMethod container = this.replay.method(dropped.method(entry));
            final Stmt stmt = container.getIR().getStmt(dropped.ref(entry));
            if (!(stmt instanceof New allocation)) {
                throw new IllegalStateException("the statement " + dropped.ref(entry) + " of "
                        + this.keys[dropped.method(entry)] + " that NoServerPlugin dropped is no allocation");
            }
            byMethod.computeIfAbsent(container, method -> new ArrayList<>()).add(allocation);
        }
        return NoServerPlugin.rows(byMethod, index);
    }

    /**
     * Matches the method's call sites to bytecode indexes and collects its invokedynamic sites that no plugin of this
     * module models: those of a bootstrap other than the lambda metafactory that the record method plugin did not
     * model (with its reason when it refused one), and lambda sites whose result received no object.
     */
    private final Map<String, Map<Integer, String>> cutCalls = new java.util.TreeMap<>();

    private void census(
            final BciIndex index,
            final CallGraphWriter writer,
            final Map<Invoke, Integer> bcis,
            final List<CensusSite> census,
            final List<UnmodelledSite> unmodelled) {
        for (int method = 0; method < this.keys.length; method++) {
            if (this.isReachedClient(method)) {
                writer.addReached(this.keys[method]);
                final JMethod body = this.replay.method(method);
                if (!body.isAbstract() && !body.isNative()) {
                    this.census(index, method, body, bcis, census, unmodelled);
                }
            }
        }
    }

    private void census(
            final BciIndex index,
            final int method,
            final JMethod body,
            final Map<Invoke, Integer> bcis,
            final List<CensusSite> census,
            final List<UnmodelledSite> unmodelled) {
        final String methodKey = this.keys[method];
        final List<Invoke> invokes = body.getIR().invokes(true).toList();
        if (invokes.isEmpty() && !Boolean.getBoolean("tai.fixed")) {
            return;
        }
        final int hash = methodKey.indexOf('#');
        final List<BciIndex.Site> instructions =
                index.sites(methodKey.substring(0, hash), methodKey.substring(hash + 1));
        if (instructions == null) {
            throw new IllegalStateException("the client jar has no code of " + methodKey);
        }
        final List<String> siteKeys = new ArrayList<>(invokes.size());
        final int[] lines = new int[invokes.size()];
        for (int site = 0; site < invokes.size(); site++) {
            siteKeys.add(siteKey(invokes.get(site).getInvokeExp()));
            lines[site] = invokes.get(site).getLineNumber();
        }
        final int[] matched =
                invokes.stream().mapToInt(Invoke::getBytecodeIndex).toArray();
        this.requireSites(methodKey, instructions, siteKeys, matched);
        for (int site = 0; site < invokes.size(); site++) {
            final Invoke invoke = invokes.get(site);
            bcis.put(invoke, matched[site]);
            census.add(new CensusSite(invoke, method, matched[site]));
            if (invoke.getInvokeExp() instanceof InvokeDynamic dynamic) {
                final String detail = this.unmodelled(method, invoke, dynamic.getBootstrapMethodRef());
                if (detail != null) {
                    unmodelled.add(new UnmodelledSite(invoke, methodKey, matched[site], detail));
                }
            }
        }
    }

    /** Every call of the IR must stand at its place in the bytecode, and every call of the bytecode in the IR. */
    private void requireSites(
            final String methodKey,
            final List<BciIndex.Site> instructions,
            final List<String> siteKeys,
            final int[] matched) {
        final Map<Integer, String> keyAt = new HashMap<>();
        instructions.forEach(site -> keyAt.put(site.bci(), site.key()));
        for (int site = 0; site < matched.length; site++) {
            if (!siteKeys.get(site).equals(keyAt.remove(matched[site]))) {
                throw new IllegalStateException(
                        "no such call at " + matched[site] + " of " + methodKey + ": " + siteKeys.get(site));
            }
        }
        if (Boolean.getBoolean("tai.fixed")) {
            this.cutCalls.put(methodKey, keyAt);
        } else if (!keyAt.isEmpty()) {
            throw new IllegalStateException("calls without a site in " + methodKey + ": " + keyAt);
        }
    }

    /**
     * The unresolved detail of an invokedynamic site (its bootstrap and the reason), or null if it is modelled. A lambda
     * site whose result is discarded needs no object.
     */
    private @Nullable String unmodelled(final int method, final Invoke invoke, final MethodRef bootstrap) {
        final long site = site(method, irRef(invoke));
        final String bootstrapKey = ref(bootstrap);
        final String refusal = this.refusals.get(site);
        if (refusal != null) {
            return bootstrapKey + ":" + refusal;
        }
        if (isLambdaBootstrap(bootstrap)) {
            return invoke.getLValue() == null || this.heldResults.contains(site) ? null : bootstrapKey + ":no-object";
        }
        return this.modelled.contains(site) ? null : bootstrapKey;
    }

    /**
     * Records as dead each call of a reached client method that the fold of the {@code instanceof} tests took out
     * ({@link ClientSideFold}): it lies in code the premises make dead, so it has no site here, but the graph's reader
     * walks the client itself, where a site without a row is a defect of the graph. Dead code is filled with {@code nop}, while a folded call of the client-side
     * getter, which still runs, begins with a {@code pop} and gets no row.
     */
    private void recordFoldedCalls(final BciIndex folded, final CallGraphWriter writer) throws IOException {
        if (Boolean.getBoolean("tai.fixed")) {
            this.cutCalls.forEach((method, calls) -> calls.forEach(
                    (bci, call) -> writer.addUnresolved(CallGraphWriter.Unresolved.DEAD, method, bci, call)));
            return;
        }
        final Path client = CallGraphRun.unfoldedClient().orElse(null);
        if (client == null) {
            return;
        }
        try (BciIndex original = new BciIndex(client)) {
            for (int method = 0; method < this.keys.length; method++) {
                if (this.isReachedClient(method)) {
                    recordFoldedCalls(this.keys[method], original, folded, writer);
                }
            }
        }
    }

    private static void recordFoldedCalls(
            final String method, final BciIndex original, final BciIndex folded, final CallGraphWriter writer) {
        final int hash = method.indexOf('#');
        final String type = method.substring(0, hash);
        final String member = method.substring(hash + 1);
        final List<BciIndex.Site> calls = original.sites(type, member);
        if (calls == null) {
            return;
        }
        for (final BciIndex.Site call : calls) {
            if (folded.isNop(type, member, call.bci())) {
                writer.addUnresolved(CallGraphWriter.Unresolved.DEAD, method, call.bci(), call.key());
            }
        }
    }

    /** Records each client {@code VarHandle} access site whose handle {@link VarHandlePlugin} did not resolve. */
    private void recordUnresolvedHandles(final Map<Invoke, Integer> bcis, final CallGraphWriter writer) {
        final SolvedGraph.Sites handles = this.graph.plugins().unresolvedHandles();
        for (int entry = 0; entry < handles.size(); entry++) {
            final int method = handles.method(entry);
            final Integer bci = this.bci(bcis, method, handles.ref(entry));
            if (bci != null) {
                final Invoke site = this.replay.invoke(method, handles.ref(entry));
                writer.addUnresolved(
                        CallGraphWriter.Unresolved.VARHANDLE, this.keys[method], bci, ref(site.getMethodRef()));
            }
        }
    }

    /** Records each client site that asks a class, or by a name, the analysis does not know. */
    private void recordUnknownClasses(final Map<Invoke, Integer> bcis, final CallGraphWriter writer) {
        final SolvedGraph.Sites calls = this.graph.plugins().unknownClasses();
        for (int entry = 0; entry < calls.size(); entry++) {
            final int method = calls.method(entry);
            final Integer bci = this.bci(bcis, method, calls.ref(entry));
            if (bci != null) {
                final Invoke site = this.replay.invoke(method, calls.ref(entry));
                final MethodRef called = site.getInvokeExp() instanceof InvokeDynamic dynamic
                        ? dynamic.getBootstrapMethodRef()
                        : site.getMethodRef();
                writer.addUnresolved(CallGraphWriter.Unresolved.REFLECT, this.keys[method], bci, ref(called));
            }
        }
    }

    /**
     * The callee nodes of every call of a node: its IR's calls, as Tai-e's {@code getCalleesOfM} gives them, and the
     * calls the solver or a plugin added (the generated calls of a record method, the model of a string concatenation,
     * {@code Finalizer#register}, the model of {@code doPrivileged}), which stand for calls the library code makes as
     * well.
     */
    private Collection<Integer> libraryCallees(final Integer node) {
        final Set<Integer> targets = new LinkedHashSet<>();
        for (int site = this.sites.start(node); site < this.sites.end(node); site++) {
            for (int edge = this.callees.start(site); edge < this.callees.end(site); edge++) {
                targets.add(this.callees.value(edge));
            }
        }
        return targets;
    }

    /** Whether a node lists a call site of its container with an edge. */
    private boolean hasSite(final int node, final int ref) {
        return Arrays.binarySearch(this.sites.values(), this.sites.start(node), this.sites.end(node), ref) >= 0;
    }

    /**
     * Whether a library node holds a call the analysis left unresolved: an invokedynamic site of a bootstrap other
     * than the lambda metafactory that the record method plugin did not model (a string concatenation calls the
     * {@code toString} of its arguments), or any other call without a callee under the node's context (a failed
     * dispatch, a phantom class, a receiver that points to no object). A call on a lambda object receives its edge from
     * the lambda model; a dispatch that fails for some receivers only is not seen, as at client sites. A native node
     * always holds one, as native code may call client code that the analysis does not see ({@code Thread#start0} runs
     * {@code run}), and so does a method of a phantom class, whose body the analysis does not have (its IR is empty); an
     * abstract node has no calls. A body the solver did not process (a library method under {@code only-app}) holds one
     * without its IR being built: none of its calls has a callee. A {@code VarHandle} access whose handle was not
     * resolved counts as one too, as its value was moved only coarsely, and so do a reflective call on an unknown class
     * or by an unknown name, whose result lacks classes or members, and a reached registering call of
     * {@link UpcallPlugin}, whatever its callees: the callbacks it enters receive no objects in their reference
     * parameters, so the client site calling into such library code is marked as an upcall site is. Not seen: a library
     * class initializer the analysis enters as an implicit entry is no callee of the node that triggers it, so a client
     * method only such a {@code <clinit>} reaches neither is a passage nor marks the node.
     */
    private boolean holdsUnresolved(final Integer node) {
        final int method = this.nodeMethods[node];
        final JMethod body = this.replay.method(method);
        final String key = this.keys[method];
        if (body.isNative() || this.phantoms.contains(key.substring(0, key.indexOf('#')))) {
            return true;
        }
        if (body.isAbstract()) {
            return false;
        }
        if (!this.run.processes(body)) {
            return true;
        }
        for (final Invoke invoke : body.getIR().invokes(true).toList()) {
            if (this.isUnresolvedCall(node, method, invoke)) {
                return true;
            }
        }
        return false;
    }

    /** Whether one call of a processed library body is unresolved in the sense of {@link #holdsUnresolved}. */
    private boolean isUnresolvedCall(final int node, final int method, final Invoke invoke) {
        final int ref = irRef(invoke);
        final long site = site(method, ref);
        if (this.unresolvedHandles.contains(site)
                || this.unknownClasses.contains(site)
                || this.callbacks.containsKey(site)) {
            return true;
        }
        if (invoke.getInvokeExp() instanceof InvokeDynamic dynamic) {
            return !isLambdaBootstrap(dynamic.getBootstrapMethodRef()) && !this.modelled.contains(site);
        }
        return !this.hasSite(node, ref);
    }

    /**
     * Records every edge of a client call site, placing the calls the analysis added to client methods first: the
     * first pass collects the added calls, the second records.
     *
     * @return the placement of the added calls
     */
    private SyntheticSites recordEdges(
            final BciIndex index, final Map<Invoke, Integer> bcis, final Sink sink, final Set<Long> withEdge) {
        final WriterStep step = WriterStep.begin("graph: edges and passages");
        final SolvedGraph.Synthetic rows = this.graph.synthetic();
        final boolean[] added = new boolean[rows.containers().length];
        for (int call = 0; call < added.length; call++) {
            added[call] = SyntheticSites.isAdded(call, this.replay, this.run.client());
        }
        final SyntheticSites synthetic =
                new SyntheticSites(index, bcis, this.replay, this.hierarchy, this.addedCalls(added));
        for (int node = 0; node < this.nodeMethods.length; node++) {
            for (int site = this.sites.start(node); site < this.sites.end(node); site++) {
                this.record(node, site, bcis, added, synthetic, sink, withEdge);
            }
        }
        step.end();
        return synthetic;
    }

    /**
     * The ids of the added calls with edges, ascending, each as often as calls share it: the most often a node lists it
     * (a node's sites are sorted by reference, so the calls that share an id are adjacent).
     */
    private int[] addedCalls(final boolean[] added) {
        final int[] counts = new int[added.length];
        for (int node = 0; node < this.nodeMethods.length; node++) {
            int sharing = 0;
            for (int site = this.sites.start(node); site < this.sites.end(node); site++) {
                final int ref = this.sites.value(site);
                sharing = site > this.sites.start(node) && this.sites.value(site - 1) == ref ? sharing + 1 : 1;
                if (SolvedGraph.isSynthetic(ref) && added[SolvedGraph.siteIndex(ref)]) {
                    counts[SolvedGraph.siteIndex(ref)] = Math.max(counts[SolvedGraph.siteIndex(ref)], sharing);
                }
            }
        }
        final List<Integer> calls = new ArrayList<>();
        for (int call = 0; call < counts.length; call++) {
            for (int copy = 0; copy < counts[call]; copy++) {
                calls.add(call);
            }
        }
        return calls.stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * Records a site's edges at its bytecode index: a generated record method call's edges belong to the site it stands
     * for, an added call's to the instructions {@link SyntheticSites} places it at; a site of library code is not
     * stored, the client methods it runs are the passages of the client sites that call it.
     */
    private void record(
            final int node,
            final int site,
            final Map<Invoke, Integer> bcis,
            final boolean[] added,
            final SyntheticSites synthetic,
            final Sink sink,
            final Set<Long> withEdge) {
        final int method = this.nodeMethods[node];
        final int ref = this.sites.value(site);
        int container = method;
        final Integer bci;
        boolean addedCall = false;
        if (SolvedGraph.isSynthetic(ref)) {
            final int call = SolvedGraph.siteIndex(ref);
            final SolvedGraph.Sites origins = this.graph.synthetic().origins();
            if (origins.method(call) != SolvedGraph.NONE) {
                container = origins.method(call);
                bci = this.bci(bcis, container, origins.ref(call));
            } else {
                bci = null;
                addedCall = added[call];
            }
        } else {
            bci = this.bci(bcis, method, ref);
        }
        final int[] placed;
        if (bci != null) {
            placed = new int[] {bci};
        } else if (addedCall) {
            placed = synthetic.place(SolvedGraph.siteIndex(ref));
        } else {
            return;
        }
        final String caller = this.keys[container];
        final int[] registered = this.callbacks.getOrDefault(site(method, ref), new int[0]);
        for (final int at : placed) {
            for (int edge = this.callees.start(site); edge < this.callees.end(site); edge++) {
                final int callee = this.callees.value(edge);
                sink.add(node, callee, caller, at);
                if (this.replay.method(this.nodeMethods[callee]).isNative()) {
                    sink.writer()
                            .addUnresolved(
                                    CallGraphWriter.Unresolved.NATIVE, caller, at, this.keys[this.nodeMethods[callee]]);
                }
            }
            for (final int callback : registered) {
                sink.writer().addUnresolved(CallGraphWriter.Unresolved.UPCALL, caller, at, this.keys[callback]);
            }
        }
        withEdge.add(site(method, ref));
    }

    /**
     * Records every site of a reached client method without any target, never leaving it as a site that calls nothing:
     * as a failed dispatch when the analysis reported one (calls on lambda objects fail dispatch and receive their
     * edge from the lambda model, so they have an edge), as dead when its body proves that it has no receiver
     * ({@link AbsentReceivers}), else as empty. Invokedynamic sites are the census's; a call
     * generated for a record method site that has no target is recorded the same way, at that site.
     *
     * @throws IllegalStateException if the analysis reported an unresolved call outside the reached client methods
     */
    private void recordTargetless(
            final List<CensusSite> census,
            final Map<Invoke, Integer> bcis,
            final Set<Long> withEdge,
            final CallGraphWriter writer) {
        for (final CensusSite site : census) {
            final long call = site(site.method(), irRef(site.invoke()));
            if (!withEdge.contains(call) && !(site.invoke().getInvokeExp() instanceof InvokeDynamic)) {
                this.addTargetless(
                        writer,
                        call,
                        this.keys[site.method()],
                        site.bci(),
                        ref(site.invoke().getMethodRef()),
                        site.invoke());
            }
        }
        final SolvedGraph.Synthetic rows = this.graph.synthetic();
        final SolvedGraph.Sites origins = rows.origins();
        for (int id = 0; id < rows.containers().length; id++) {
            final int origin = origins.method(id);
            if (origin == SolvedGraph.NONE) {
                continue;
            }
            final Integer bci = this.bci(bcis, origin, origins.ref(id));
            final long call = site(rows.containers()[id], SolvedGraph.siteRef(id, true));
            if (bci != null && !withEdge.contains(call)) {
                this.addTargetless(writer, call, this.keys[origin], bci, refText(rows.methodRefs()[id]), null);
            }
        }
        this.requireUnresolvedInClient(bcis);
    }

    /**
     * Requires every call the analysis reported unresolved to be a site of a reached client method, a generated call
     * at the record method site it stands for.
     */
    private void requireUnresolvedInClient(final Map<Invoke, Integer> bcis) {
        final SolvedGraph.Sites origins = this.graph.synthetic().origins();
        final SolvedGraph.Sites unresolved = this.graph.unresolved();
        for (int entry = 0; entry < unresolved.size(); entry++) {
            final int ref = unresolved.ref(entry);
            final int call = SolvedGraph.siteIndex(ref);
            final boolean generated = SolvedGraph.isSynthetic(ref) && origins.method(call) != SolvedGraph.NONE;
            final Integer bci = generated
                    ? this.bci(bcis, origins.method(call), origins.ref(call))
                    : this.bci(bcis, unresolved.method(entry), ref);
            if (bci == null) {
                throw new IllegalStateException("the analysis reported an unresolved call in "
                        + this.keys[unresolved.method(entry)] + " outside the reached client methods");
            }
        }
    }

    /**
     * Records a call without targets, of the site at {@code bci}, as a failed dispatch, as dead or as empty; a call the
     * analysis generated ({@code invoke} is null) has no body to prove it dead.
     */
    private void addTargetless(
            final CallGraphWriter writer,
            final long call,
            final String caller,
            final int bci,
            final String detail,
            final @Nullable Invoke invoke) {
        final CallGraphWriter.Unresolved kind;
        if (this.unresolvedCalls.contains(call)) {
            kind = CallGraphWriter.Unresolved.DISPATCH;
        } else if (invoke != null && this.absent.proves(invoke)) {
            kind = CallGraphWriter.Unresolved.DEAD;
        } else {
            kind = CallGraphWriter.Unresolved.EMPTY;
        }
        writer.addUnresolved(kind, caller, bci, detail);
    }

    /**
     * Where the edges go: the writer, with the contexts' texts when the run is context-sensitive, and the passages of
     * library callees, each passage set turned into the writer's nodes once and shared by every site it belongs to.
     */
    private final class Sink {

        private final CallGraphWriter writer;
        private final LibraryPassages<Integer> passages;
        private final LibraryDowncalls downcalls;
        private final IdentityHashMap<int[], List<CallGraphWriter.Node>> nodes = new IdentityHashMap<>();

        /** The writer's node of each client node of the passages, by the passages' id of it. */
        private final Map<Integer, CallGraphWriter.Node> clientNodes = new HashMap<>();

        Sink(final CallGraphWriter writer, final LibraryPassages<Integer> passages, final LibraryDowncalls downcalls) {
            this.writer = writer;
            this.passages = passages;
            this.downcalls = downcalls;
        }

        CallGraphWriter writer() {
            return this.writer;
        }

        /**
         * Records the edge from a caller node's site at a bytecode index to a callee node and, if the callee is library
         * code, the client methods library code reaches from it as the site's passages, marking the site when they are
         * incomplete and when the callee is a wrapper of a native function.
         */
        void add(final int callerNode, final int calleeNode, final String caller, final int bci) {
            final int callee = SolvedGraphDump.this.nodeMethods[calleeNode];
            final String calleeKey = SolvedGraphDump.this.keys[callee];
            if (SolvedGraphDump.this.contextSensitive) {
                this.writer.addEdge(caller, this.context(callerNode), bci, calleeKey, this.context(calleeNode));
            } else {
                this.writer.addEdge(caller, bci, calleeKey);
            }
            if (SolvedGraphDump.this.isClient(callee)) {
                return;
            }
            if (this.passages.incomplete(calleeNode)) {
                this.writer.addUnresolved(CallGraphWriter.Unresolved.PASSAGE, caller, bci, calleeKey);
            }
            if (this.downcalls.reaches(calleeNode)) {
                this.writer.addUnresolved(CallGraphWriter.Unresolved.NATIVE, caller, bci, calleeKey);
            }
            final int[] passed = this.passages.of(calleeNode);
            if (passed.length == 0) {
                return;
            }
            final List<CallGraphWriter.Node> targets = this.nodes.computeIfAbsent(passed, this::nodes);
            if (SolvedGraphDump.this.contextSensitive) {
                this.writer.addPassages(caller, this.context(callerNode), bci, targets);
            } else {
                this.writer.addPassages(caller, bci, targets);
            }
        }

        private String context(final int node) {
            return SolvedGraphDump.this.contexts[SolvedGraphDump.this.nodeContexts[node]];
        }

        /** The writer's nodes of a passage set: a view of the set, which never changes, so that no entry is held twice. */
        private List<CallGraphWriter.Node> nodes(final int[] passed) {
            return new AbstractList<>() {
                @Override
                public CallGraphWriter.Node get(final int index) {
                    return Sink.this.clientNodes.computeIfAbsent(passed[index], Sink.this::node);
                }

                @Override
                public int size() {
                    return passed.length;
                }
            };
        }

        /** The writer's node of a client node, by the passages' id of it. */
        private CallGraphWriter.Node node(final int id) {
            final int target = this.passages.client(id);
            final String key = SolvedGraphDump.this.keys[SolvedGraphDump.this.nodeMethods[target]];
            return SolvedGraphDump.this.contextSensitive
                    ? CallGraphWriter.node(key, this.context(target))
                    : CallGraphWriter.node(key);
        }
    }

    private Set<String> mainReach() {
        return new MainReach().run();
    }

    /** Waits until a task has ended, however it ended; an interrupt is kept for the caller. */
    private static void awaitEnd(final java.util.concurrent.FutureTask<?> task) {
        boolean isInterrupted = false;
        while (true) {
            try {
                task.get();
                break;
            } catch (final InterruptedException e) {
                isInterrupted = true;
            } catch (final java.util.concurrent.ExecutionException e) {
                break; // result() reports it
            }
        }
        if (isInterrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** The result of a task that has ended. */
    private static <T> T result(final java.util.concurrent.FutureTask<T> ended) {
        try {
            return ended.resultNow();
        } catch (final IllegalStateException e) {
            throw new IllegalStateException("the reach from the main thread failed", ended.exceptionNow());
        }
    }

    /**
     * A lower bound of the client methods the program reaches from its own entries on real objects: the least
     * fixpoint of these rules, a "reached on real objects" set. It starts with the analysis's entries, the fingerprint
     * roots the profile adds left out (a root that is also a profile entry stays an entry). From a method in the set,
     * the edges of a static or invokedynamic call are followed, never an edge a plugin added at a static call. An edge
     * of an instance call is followed only when the call's receiver, in the caller's context, points to a live object
     * that selects the callee: by the object's type for a virtual or interface call, any live object for a special
     * call, and for an edge a plugin added (the lambda model's call of a lambda's target) a live lambda object whose
     * metafactory handle names the callee as a static method or a constructor; the edge to an instance method a lambda
     * object's handle names runs on a captured or passed object and is never followed. An object is live when it is
     * no entry mock ({@link #isEntryMock}) and the method that allocates it is already in the set: main's arguments are
     * allocated in main, the thread model's objects are always live (the runtime has them), a merged object is live
     * when one of the objects it stands for is, and an object without an allocating method (a constant, a reflection
     * meta object) is never live. So a method main code calls only on a root's mock, or only on objects allocated by
     * methods that only root-only code reaches, is left out, unless main code also calls it on an object of its own.
     * Contexts are unioned: the set names methods, and an allocating method counts once it is in the set in any
     * context.
     *
     * <p>The analysis's entries are, beside main and the profile's, what the virtual machine itself calls (the fork's
     * {@code AbstractWorldBuilder} and {@code ThreadHandler}, with the option implicit-entries): {@code
     * System#initPhase1}, {@code #initPhase2} and {@code #initPhase3}, {@code Shutdown#shutdown}, the constructors of
     * {@code ThreadGroup}, of {@code Thread} (for the main thread) and of {@code ClassLoader}, {@code
     * ThreadGroup#uncaughtException}, {@code ClassLoader}'s calls of the virtual machine, {@code Thread#exit} and {@code
     * Thread#dispatchUncaughtException} of the main thread, and the constructor of {@code ExceptionInInitializerError}.
     * They are in the set: a virtual machine runs each of them. So are the handlers behind {@code
     * dispatchUncaughtException}, and what its parameter points to is complete: what main and the main class's
     * initialization throw, and the exceptions the virtual machine makes; the latter are mocks without a container, which
     * are live. Not in it are the exceptions native code throws.
     *
     * <p>The analysis makes a class initializer reachable without a call edge, so the set takes them in by the JVM's
     * rule (JVMS 5.5): when a method whose body the analysis processed enters the set, each class whose initialization
     * one of its statements triggers ({@code new} of the class, a static field access or a static call resolved to a
     * member the class declares) is initialized, and with it first its superclasses and, for a class, each of its
     * superinterfaces that declares a non-abstract, non-static method; the reached class initializer of each enters the
     * set like any method, so the objects it allocates are live.
     *
     * <p>Iteration: a work list of the nodes newly added; each is expanded once, when it is taken, and the edges that
     * wait for its method wake then; the statements of its method are scanned once, when the method is first expanded,
     * and each class is initialized once. An edge whose receiver holds real objects that select the callee, none of
     * them live yet, waits under each of their allocating methods and is followed when the first of them is expanded.
     * The cost is linear in the edges, the statements of the methods in the set and the receivers' sets.
     *
     * <p>A method reached only through a class initializer that no method of the set triggers, a native callback or a
     * library body the analysis did not process may be missing; the set is never complete. Membership is one condition
     * of a sound use, never the only one: a call site proved dead counts as dead only when its caller is in the
     * set; a caller missing from the set says nothing, and its sites go to the reader's fallback.
     */
    private final class MainReach {

        /** The fingerprint roots that are no profile entry. */
        private final Set<String> rootsOnly;

        private final boolean[] seen = new boolean[SolvedGraphDump.this.nodeMethods.length];

        private final ArrayDeque<Integer> work = new ArrayDeque<>();

        /** The methods of the expanded nodes: an object these methods allocate is live. */
        private final boolean[] expanded = new boolean[SolvedGraphDump.this.keys.length];

        /** Per allocating method not yet expanded: the callee nodes of the edges that wait for it. */
        private final Map<Integer, List<Integer>> waiting = new HashMap<>();

        /** Per reached class initializer: its nodes. */
        private final IdentityHashMap<JMethod, List<Integer>> initializers = new IdentityHashMap<>();

        /** The classes initialized so far. */
        private final Set<JClass> initialized = Collections.newSetFromMap(new IdentityHashMap<>());

        /** The interfaces whose superinterfaces with a non-abstract, non-static method are initialized already. */
        private final Set<JClass> interfacesWalked = Collections.newSetFromMap(new IdentityHashMap<>());

        /** Per object, its type, resolved at its first use. */
        private final @Nullable Type[] objectTypes =
                new Type[SolvedGraphDump.this.graph.objects().types().length];

        MainReach() {
            this.rootsOnly = new HashSet<>(SolvedGraphDump.this.run.roots());
            SolvedGraphDump.this.run.entries().forEach(this.rootsOnly::remove);
            for (int node = 0; node < SolvedGraphDump.this.nodeMethods.length; node++) {
                final JMethod method = SolvedGraphDump.this.replay.method(SolvedGraphDump.this.nodeMethods[node]);
                if (method.isStaticInitializer()) {
                    this.initializers
                            .computeIfAbsent(method, key -> new ArrayList<>())
                            .add(node);
                }
            }
        }

        /**
         * Runs the work list from the entries to the fixpoint.
         *
         * @return the keys of the client methods of the set
         * @throws IllegalStateException if an entry has no node in the empty context
         */
        Set<String> run() {
            final WriterStep step = WriterStep.begin("graph: reach from the main thread");
            this.addEntries();
            Integer next;
            while ((next = this.work.poll()) != null) {
                final int method = SolvedGraphDump.this.nodeMethods[next];
                if (!this.expanded[method]) {
                    this.expanded[method] = true;
                    final List<Integer> woken = this.waiting.remove(method);
                    if (woken != null) {
                        woken.forEach(this::add);
                    }
                    this.initializeFrom(method);
                }
                final SolvedGraph.Rows nodeSites = SolvedGraphDump.this.sites;
                for (int site = nodeSites.start(next); site < nodeSites.end(next); site++) {
                    if (!SolvedGraph.isSynthetic(nodeSites.value(site))) {
                        this.expand(method, site);
                    }
                }
            }
            final Set<String> reached = new HashSet<>();
            for (int method = 0; method < this.expanded.length; method++) {
                if (this.expanded[method] && SolvedGraphDump.this.isClient(method)) {
                    reached.add(SolvedGraphDump.this.keys[method]);
                }
            }
            step.end();
            return reached;
        }

        /**
         * Adds the analysis's entries, their nodes in the empty context, the roots that are no profile entry left out.
         *
         * @throws IllegalStateException if an entry has no node in the empty context
         */
        private void addEntries() {
            final int[] methodFlags = SolvedGraphDump.this.flags;
            final boolean[] entered = new boolean[methodFlags.length];
            for (int node = 0; node < SolvedGraphDump.this.nodeMethods.length; node++) {
                final int method = SolvedGraphDump.this.nodeMethods[node];
                if ((methodFlags[method] & SolvedGraph.ENTRY) != 0
                        && SolvedGraphDump.this.nodeContexts[node] == EMPTY_CONTEXT) {
                    entered[method] = true;
                    if (!this.rootsOnly.contains(SolvedGraphDump.this.keys[method])) {
                        this.add(node);
                    }
                }
            }
            for (int method = 0; method < methodFlags.length; method++) {
                if ((methodFlags[method] & SolvedGraph.ENTRY) != 0 && !entered[method]) {
                    throw new IllegalStateException(
                            "the entry " + SolvedGraphDump.this.keys[method] + " has no node in the empty context");
                }
            }
        }

        /** Adds a node to the set. */
        private void add(final int node) {
            if (!this.seen[node]) {
                this.seen[node] = true;
                this.work.add(node);
            }
        }

        /** Initializes each class a statement of a method triggers, if the analysis processed the method's body. */
        private void initializeFrom(final int method) {
            if ((SolvedGraphDump.this.flags[method] & SolvedGraph.PROCESSED) == 0) {
                return;
            }
            for (final Stmt stmt : SolvedGraphDump.this.replay.method(method).getIR()) {
                final @Nullable JClass type = initializedBy(stmt);
                if (type != null) {
                    this.initialize(type);
                }
            }
        }

        /**
         * The class whose initialization a statement triggers (JVMS 5.5): the class of a {@code new}, the class that
         * declares the resolved field of a static field access or the resolved method of a static call; null for any
         * other statement and for a member that does not resolve.
         */
        private static @Nullable JClass initializedBy(final Stmt stmt) {
            if (stmt instanceof New creation) {
                return creation.getRValue() instanceof NewInstance instance
                        ? instance.getType().getJClass()
                        : null;
            }
            if (stmt instanceof FieldStmt<?, ?> access && access.isStatic()) {
                final @Nullable JField field = access.getFieldRef().resolveNullable();
                return field == null ? null : field.getDeclaringClass();
            }
            if (stmt instanceof Invoke call && call.isStatic()) {
                final @Nullable JMethod callee = call.getMethodRef().resolveNullable();
                return callee == null ? null : callee.getDeclaringClass();
            }
            return null;
        }

        /**
         * Initializes a class as the JVM does: first its superclass and, for a class, each superinterface that
         * declares a non-abstract, non-static method, then the class itself, whose reached class initializer enters
         * the set.
         */
        private void initialize(final JClass type) {
            if (!this.initialized.add(type)) {
                return;
            }
            if (!type.isInterface()) {
                final @Nullable JClass superclass = type.getSuperClass();
                if (superclass != null) {
                    this.initialize(superclass);
                }
                this.initializeDefaultInterfaces(type.getInterfaces());
            }
            final @Nullable JMethod initializer = type.getClinit();
            if (initializer != null) {
                this.initializers.getOrDefault(initializer, List.of()).forEach(this::add);
            }
        }

        /**
         * Initializes these interfaces and their superinterfaces, direct or indirect, that declare a non-abstract,
         * non-static method; an interface whose superinterfaces were walked once is not walked again.
         */
        private void initializeDefaultInterfaces(final Collection<JClass> interfaces) {
            for (final JClass face : interfaces) {
                if (!this.interfacesWalked.add(face)) {
                    continue;
                }
                if (declaresInstanceBody(face)) {
                    this.initialize(face);
                }
                this.initializeDefaultInterfaces(face.getInterfaces());
            }
        }

        /** Whether an interface declares a non-abstract, non-static method, which makes it initialized with a class. */
        private static boolean declaresInstanceBody(final JClass face) {
            for (final JMethod method : face.getDeclaredMethods()) {
                if (!method.isAbstract() && !method.isStatic()) {
                    return true;
                }
            }
            return false;
        }

        /** Follows or parks the edges of an IR call site of a method in the set. */
        private void expand(final int method, final int site) {
            final Invoke call = SolvedGraphDump.this.replay.invoke(method, SolvedGraphDump.this.sites.value(site));
            @Nullable Receivers receivers = null;
            final SolvedGraph.Rows siteCallees = SolvedGraphDump.this.callees;
            for (int edge = siteCallees.start(site); edge < siteCallees.end(site); edge++) {
                final int callee = siteCallees.value(edge);
                if (this.seen[callee]) {
                    continue;
                }
                final CallKind kind = SolvedGraphDump.this.kind(edge);
                if (!(call.getInvokeExp() instanceof InvokeInstanceExp)) {
                    if (kind != CallKind.OTHER) {
                        this.add(callee);
                    }
                    continue;
                }
                if (receivers == null) {
                    receivers = this.receivers(site, call);
                }
                final JMethod target = SolvedGraphDump.this.replay.method(SolvedGraphDump.this.nodeMethods[callee]);
                this.follow(holders(kind, target, receivers), callee);
            }
        }

        /**
         * The receiver objects that take an instance call's edge to a callee: those that select it by type for a
         * virtual or interface call, any for a special call, and for an edge a plugin added the lambda objects whose
         * handle names it ({@link #handleTarget}).
         */
        private static @Nullable Holders holders(final CallKind kind, final JMethod callee, final Receivers receivers) {
            return switch (kind) {
                case VIRTUAL, INTERFACE -> receivers.byTarget().get(callee);
                case SPECIAL -> receivers.any();
                default -> receivers.byHandle().get(callee);
            };
        }

        /** Follows an edge whose holders hold a live object, else parks it under their allocating methods. */
        private void follow(final @Nullable Holders holders, final int callee) {
            if (holders == null) {
                return;
            }
            if (holders.live) {
                this.add(callee);
                return;
            }
            for (final int allocator : holders.allocators) {
                this.waiting
                        .computeIfAbsent(allocator, method -> new ArrayList<>())
                        .add(callee);
            }
        }

        /** The receiver objects of an instance call site, in the site's context, that are no entry mock. */
        private Receivers receivers(final int site, final Invoke call) {
            final Receivers receivers = new Receivers(new Holders(), new HashMap<>(), new HashMap<>());
            final int set = SolvedGraphDump.this.graph.graph().edges().siteReceivers()[site];
            if (set == SolvedGraph.NONE) {
                return receivers;
            }
            final SolvedGraph.Rows sets =
                    SolvedGraphDump.this.graph.graph().receivers().sets();
            for (int member = sets.start(set); member < sets.end(set); member++) {
                final int object = sets.value(member);
                if (this.isEntryMock(object)) {
                    continue;
                }
                final boolean threadModel = this.isThreadModel(object);
                final int[] allocators = threadModel ? new int[0] : this.allocators(object);
                final boolean live = threadModel || this.anyExpanded(allocators);
                if (live || allocators.length > 0) {
                    receivers.any().hold(live, allocators);
                    hold(receivers.byTarget(), resolveCallee(this.type(object), call), live, allocators);
                    hold(receivers.byHandle(), this.handleTarget(object), live, allocators);
                }
            }
            return receivers;
        }

        /** The method that a call selects on a receiver type; the raw facts ask at the same time ({@link AfterSolve}). */
        private static @Nullable JMethod resolveCallee(final Type type, final Invoke call) {
            synchronized (World.get().getClassHierarchy()) {
                return CallGraphs.resolveCallee(type, call);
            }
        }

        /** Adds an object to the group of a method in a map of groups, if there is a method. */
        private static void hold(
                final Map<JMethod, Holders> groups,
                final @Nullable JMethod method,
                final boolean live,
                final int[] allocators) {
            if (method != null) {
                groups.computeIfAbsent(method, key -> new Holders()).hold(live, allocators);
            }
        }

        private Type type(final int object) {
            Type type = this.objectTypes[object];
            if (type == null) {
                type = SolvedGraphDump.this.types.getType(
                        SolvedGraphDump.this.graph.objects().types()[object]);
                this.objectTypes[object] = type;
            }
            return type;
        }

        /**
         * The method a lambda object's own call runs with no other object taking part: the static method or the
         * constructor its lambda metafactory handle names. Null for any other object, and for a handle of an instance
         * method, whose receiver is a captured or passed object this walk does not check, so the plugin edge of such a
         * call is never followed.
         *
         * @throws IllegalStateException if a synthetic invokedynamic call allocates the object, whose bootstrap
         *     arguments the export does not hold
         */
        private @Nullable JMethod handleTarget(final int object) {
            final SolvedGraph.Objects objects = SolvedGraphDump.this.graph.objects();
            final int container = objects.allocations().method(object);
            if (objects.kinds()[object] != SolvedGraph.ObjectKind.MOCK.number() || container == SolvedGraph.NONE) {
                return null;
            }
            final int ref = objects.allocations().ref(object);
            if (SolvedGraph.isSynthetic(ref)) {
                if (SolvedGraphDump.this.graph.synthetic().kinds()[SolvedGraph.siteIndex(ref)]
                        == CallKinds.number(CallKind.DYNAMIC)) {
                    throw new IllegalStateException("the export holds no bootstrap arguments of the synthetic "
                            + "invokedynamic call in " + SolvedGraphDump.this.keys[container]
                            + " that allocates an object");
                }
                return null;
            }
            final Invoke invoke = SolvedGraphDump.this.replay.invoke(container, ref);
            if (!(invoke.getInvokeExp() instanceof InvokeDynamic dynamic)
                    || !isLambdaBootstrap(dynamic.getBootstrapMethodRef())
                    || !(dynamic.getBootstrapArgs().get(1) instanceof MethodHandle handle)) {
                return null;
            }
            final boolean ownCall = switch (handle.getKind()) {
                case REF_invokeStatic, REF_newInvokeSpecial -> true;
                default -> false;
            };
            return ownCall ? handle.getMethodRef().resolveNullable() : null;
        }

        /** Whether one of these allocating methods is already expanded, which makes their object live. */
        private boolean anyExpanded(final int[] allocators) {
            for (final int allocator : allocators) {
                if (this.expanded[allocator]) {
                    return true;
                }
            }
            return false;
        }

        private boolean isEntryDescriptorMock(final int object) {
            final SolvedGraph.Objects objects = SolvedGraphDump.this.graph.objects();
            return objects.kinds()[object] == SolvedGraph.ObjectKind.MOCK.number()
                    && Descriptor.ENTRY_DESC.string().equals(objects.descriptors()[object]);
        }

        /**
         * Whether an object that is no entry mock is one of the thread model's objects: a mock of
         * {@link Descriptor#ENTRY_DESC} without a container method, always live since the runtime has it.
         */
        private boolean isThreadModel(final int object) {
            return this.isEntryDescriptorMock(object)
                    && SolvedGraphDump.this.graph.objects().containers()[object] == SolvedGraph.NONE;
        }

        /**
         * Whether an object is one of the mock objects that {@link CallGraphEntries} creates for the fingerprint
         * roots: a mock of {@link Descriptor#ENTRY_DESC} that is a shared entry receiver ({@link SolvedGraph#RECEIVER}),
         * or one that the declared parameter provider of an entry created for a root that is no profile entry creates
         * (a mock of that descriptor whose container is such a root). The receivers are shared by every entry of a
         * class, so a profile entry's receiver counts as a mock too, which only shrinks the main reach. The objects the
         * analysis creates for main's arguments and the thread model's objects, of the same descriptor, are not, since
         * the runtime has them.
         */
        private boolean isEntryMock(final int object) {
            if (!this.isEntryDescriptorMock(object)) {
                return false;
            }
            final SolvedGraph.Objects objects = SolvedGraphDump.this.graph.objects();
            if ((objects.flags()[object] & SolvedGraph.RECEIVER) != 0) {
                return true;
            }
            final int container = objects.containers()[object];
            return container != SolvedGraph.NONE && this.rootsOnly.contains(SolvedGraphDump.this.keys[container]);
        }

        /**
         * The methods that allocate an object: its container method, for a merged object those of the objects it
         * stands for; none for an object without one (a constant, a reflection meta object), which is never live.
         */
        private int[] allocators(final int object) {
            final SolvedGraph.Objects objects = SolvedGraphDump.this.graph.objects();
            if (objects.kinds()[object] == SolvedGraph.ObjectKind.MERGED.number()) {
                return Arrays.copyOfRange(
                        objects.parts().values(),
                        objects.parts().start(object),
                        objects.parts().end(object));
            }
            final int container = objects.containers()[object];
            return container == SolvedGraph.NONE ? new int[0] : new int[] {container};
        }
    }

    /**
     * The receiver objects of an instance call site that are no entry mock and have an allocating method or are live.
     *
     * @param any those objects together (an empty group, neither live nor waiting, if there are none)
     * @param byTarget per method the site's call selects on an object, as the analysis selects it, those objects
     * @param byHandle per static method or constructor a lambda object's handle names, those lambda objects
     */
    private record Receivers(Holders any, Map<JMethod, Holders> byTarget, Map<JMethod, Holders> byHandle) {}

    /** A group of receiver objects: whether one of them is live, else the methods whose expansion makes one live. */
    private static final class Holders {

        private boolean live;

        private final Set<Integer> allocators = new HashSet<>();

        /** Adds an object of the group. */
        void hold(final boolean liveObject, final int[] objectAllocators) {
            if (this.live) {
                return;
            }
            if (liveObject) {
                this.live = true;
                this.allocators.clear();
            } else {
                for (final int allocator : objectAllocators) {
                    this.allocators.add(allocator);
                }
            }
        }
    }

    private static boolean isLambdaBootstrap(final MethodRef bootstrap) {
        return bootstrap.getDeclaringClass().getName().equals(LAMBDA_FACTORY)
                && bootstrap.getName().equals(LAMBDA_BOOTSTRAP);
    }

    /** The called name and descriptor of a call site, as the class file names it. */
    private static String siteKey(final InvokeExp exp) {
        final StringBuilder text = new StringBuilder();
        final List<Type> parameters;
        final Type result;
        if (exp instanceof InvokeDynamic dynamic) {
            text.append(dynamic.getMethodName());
            parameters = dynamic.getMethodType().getParamTypes();
            result = dynamic.getMethodType().getReturnType();
        } else {
            text.append(exp.getMethodRef().getName());
            parameters = exp.getMethodRef().getParameterTypes();
            result = exp.getMethodRef().getReturnType();
        }
        text.append('(');
        parameters.forEach(parameter -> text.append(CallGraphDump.descriptor(parameter)));
        return text.append(')').append(CallGraphDump.descriptor(result)).toString();
    }

    /** A method reference as the graph names it: the owner's internal name and the method's name. */
    private static String ref(final MethodRef ref) {
        return ref.getDeclaringClass().getName().replace('.', '/') + "#" + ref.getName();
    }

    /**
     * A synthetic call's method reference text ({@code owner#subsignature}, as {@link SolvedExport} writes it) as the
     * graph names it: the owner's internal name and the method's name.
     */
    private static String refText(final String methodRef) {
        final int hash = methodRef.indexOf('#');
        final int space = methodRef.indexOf(' ', hash);
        final int open = methodRef.indexOf('(', space);
        if (hash <= 0 || space < 0 || open < 0) {
            throw new IllegalStateException("not a method reference owner#subsignature: " + methodRef);
        }
        return methodRef.substring(0, hash).replace('.', '/') + "#" + methodRef.substring(space + 1, open);
    }
}
