package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import pascal.taie.World;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.graph.flowgraph.FlowKind;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.cs.element.MockPointer;
import pascal.taie.analysis.pta.core.cs.element.PointerDescriptor;
import pascal.taie.analysis.pta.core.heap.Descriptor;
import pascal.taie.analysis.pta.core.heap.MergedArrayObjs;
import pascal.taie.analysis.pta.core.solver.PointerFlowEdge;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.config.Options;
import pascal.taie.ir.exp.InvokeDynamic;
import pascal.taie.ir.exp.InvokeExp;
import pascal.taie.ir.exp.MethodHandle;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.Return;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.Throw;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ArrayType;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.ReferenceType;
import pascal.taie.language.type.Type;

/**
 * Analysis plugin of upcalls: a call that hands an object to code the analysis holds no Java body of (native code or
 * the virtual machine), which later calls a method of that object. At every reached call of a registering method the
 * plugin adds a call edge from that call site to the callback method dispatched on each object the registered
 * argument points to, with that object as the callee's {@code this}; the callback's other parameters receive nothing
 * (its primitive arguments carry no objects).
 *
 * <p>The registrations come from two sources. The list {@link #LIST} (data: the jar of the registering method, the
 * registering method, argument, callback, the client sites and the mechanism) names the registrations no rule sees; a
 * row applies to the programs that have its jar ({@link HandReadTables}), and a program that holds a registering method
 * the list names for other jars only is refused ({@link #listed}). The rule covers every native method the
 * analysis has no model of (its body holds only a return): each of its reference parameters whose declared type is an
 * interface or an abstract class is a registration, and its callbacks are the abstract methods of that type (its own
 * and those of its supertypes). Premise P-U: native code calls a method of an object it receives only through the
 * methods the parameter's declared type leaves abstract, unless the registering method is on the list; a native method
 * with a parameter of a non-final concrete type, {@code Object} or an array that calls back is a list row. The reached
 * natives of that second kind are counted in the log, so a census can check the premise.
 *
 * <p>Two more come from the code itself: the upcalls of the foreign function API, read from the class files of the
 * analysed jars ({@link ForeignUpcalls}), whose callbacks are what a handle may run on each bound object, or the
 * static methods it finds by name if no object is bound, and whose exception handlers get what any reached method
 * throws; and the walk of {@link StackWalker} ({@link StackWalkModel}), whose edges are exact and no upcall edges.
 *
 * <p>A callback entered through such an edge runs with a state the analysis cannot see: its reference parameters
 * receive no objects. The edges the plugin added are kept in the analysis result under {@link #KEY}: {@link
 * CallGraphDump} marks every reached registering client site as an unresolved site of kind upcall, one row per
 * registered callback, so that the reader falls back there, and a callback that only such an edge enters is not to be
 * counted as reached from main. The row does not depend on an edge: an argument that points to no object, or only to a
 * lambda or method reference object (whose type is the interface, so no implementation is dispatched), adds no edge,
 * and the callback body stays unreached; only at a call of the foreign function API is a lambda's implementation entered.
 */
public final class UpcallPlugin implements Plugin {

    /** The key of the added edges ({@link Edges}) in the pointer analysis result. */
    static final String KEY = UpcallPlugin.class.getName();

    /**
     * The key of what the analysis found no way to enter, in the pointer analysis result: a set of texts. {@link
     * CallGraphDump} refuses a run that has one, after it wrote the export.
     */
    static final String REFUSED = KEY + ".refused";

    /** The resource of the registration list, beside this class. */
    static final String LIST = "upcalls.tsv";

    private static final System.Logger LOG = System.getLogger(UpcallPlugin.class.getName());
    private static final int COLUMNS = 6;
    private static final String NO_START = "the analysis sets the solver first";
    private static final PointerDescriptor THROWN = () -> "ThrownAnywhere";
    private static final Descriptor MADE = () -> "UpcallMadeObj";

    private @Nullable Solver solver;

    /** The names of the analysed program's jars in the list ({@link HandReadTables#jarNames}). */
    private Set<String> jars = Set.of();

    private final Map<JMethod, List<Callback>> listed = new HashMap<>();
    private final Map<JMethod, List<Callback>> registrations = new HashMap<>();
    private final Map<CSVar, Set<Watch>> watched = new HashMap<>();
    private final Set<JMethod> uncovered = new HashSet<>();
    private final Edges added = new Edges();
    private ForeignUpcalls.Program foreign = ForeignUpcalls.Program.none();
    private final Map<JMethod, Set<Capture>> captures = new HashMap<>();

    /** The contexts of each reached method that may create a lambda; kept only for a program with a stub. */
    private final Map<JMethod, List<Context>> creators = new HashMap<>();

    /** What this run found no way to enter ({@link #REFUSED}). */
    private final Set<String> refused = new TreeSet<>();

    /** The name of premise P-U: the line of the key with the list of the natives it does not hold for. */
    static final String NATIVE_CALLBACKS = "upcalls.tsv";

    private final Set<LambdaEntry> lambdas = new HashSet<>();

    /** The writes into the fields the leading types rest on; set at the start. */
    private @Nullable FinalFieldWrites writes;

    /** The methods whose leading types may rest on their receiver ({@link ForeignUpcalls.Leading#confined}). */
    private final Set<JMethod> confined = new HashSet<>();

    /** The objects each watch with a leading type left out, dispatched when the type no longer holds. */
    private final Map<Watch, Set<CSObj>> skipped = new HashMap<>();

    private @Nullable MockPointer thrown;
    private @Nullable JClass segment;
    private @Nullable StackWalkModel stackWalk;

    /** Creates the plugin; the analysis instantiates it by name. */
    public UpcallPlugin() {
        // The analysis sets the solver before any other call.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
        // Another plugin's start adds the entry methods, so these are ready before any start.
        this.stackWalk = new StackWalkModel(solver);
        try {
            final Options options = World.get().getOptions();
            final List<Path> client = paths(options.getAppClassPath());
            final List<Path> libraries = paths(options.getClassPath());
            this.jars = HandReadTables.jarNames(HandReadTables.release(), libraries);
            this.foreign = ForeignUpcalls.of(client, libraries, solver.getHierarchy());
            final List<String> refusals = new ArrayList<>(this.foreign.refusals());
            refusals.addAll(VirtualMachineCalls.refusals(client));
            refusals.addAll(VirtualMachineCalls.refusals(libraries));
            if (!refusals.isEmpty()) {
                throw new IllegalStateException(String.join(System.lineSeparator(), refusals));
            }
        } catch (final IOException e) {
            throw new UncheckedIOException("cannot read the upcalls of the analysed jars", e);
        }
        // Read before any start: another plugin's start adds the entry methods, which end a confinement.
        this.foreign.byMethod().forEach((method, upcalls) -> {
            if (upcalls.stream()
                    .map(ForeignUpcalls.Upcall::leading)
                    .anyMatch(leading -> leading != null && leading.confined())) {
                this.confined.add(method);
            }
        });
        if (!this.foreign.byMethod().isEmpty()) {
            this.segment = solver.getHierarchy().getClass("java.lang.foreign.MemorySegment");
            final Type throwable = solver.getTypeSystem().getClassType("java.lang.Throwable");
            this.thrown = solver.getCSManager().getMockPointer(THROWN, KEY, throwable);
        }
    }

    @Override
    public void onStart() {
        final Solver current = CallGraphDump.require(this.solver);
        current.getResult().storeResult(KEY, this.added);
        current.getResult().storeResult(REFUSED, this.refused);
        this.listed.putAll(listed(current.getHierarchy(), rows(this.jars), registers()));
        final FinalFieldWrites fields = FinalFieldWrites.of(current);
        this.foreign.byMethod().values().stream()
                .flatMap(List::stream)
                .map(ForeignUpcalls.Upcall::leading)
                .filter(Objects::nonNull)
                .map(ForeignUpcalls.Leading::field)
                .filter(Objects::nonNull)
                .forEach(fields::guard);
        fields.onWritten(field -> this.widen());
        this.writes = fields;
    }

    /**
     * The registrations of list rows per registering method. A row whose classes the analysis does not hold is
     * left out; a row that names a method its analysed class does not declare, or an argument the registering method
     * lacks, fails, since it would otherwise drop the upcall row the reader falls back on without a trace. A registering
     * method that a row of another jar names fails too when the analysed program declares it and no row of the program's
     * jars names it: a new version of the jar has not been read for it yet, and without a row its upcalls would be
     * missing without a trace. The jar column is trusted as written: a row counts when its jar is one of the program's,
     * whichever of the program's jars declares the method.
     *
     * @param hierarchy the analysed program
     * @param rows the rows that apply to the program ({@link #rows(Set)})
     * @param registers the registering method of every row of every jar ({@link #registers})
     * @return the registrations by registering method
     * @throws IllegalStateException if a row does not match the program or a registering method has no row of its jars
     */
    static Map<JMethod, List<Callback>> listed(
            final ClassHierarchy hierarchy, final List<Row> rows, final Set<String> registers) {
        final Set<String> named = new HashSet<>();
        rows.forEach(row -> named.add(row.register()));
        final List<String> unread = registers.stream()
                .filter(register -> !named.contains(register) && declares(hierarchy, register))
                .toList();
        if (!unread.isEmpty()) {
            throw new IllegalStateException(LIST + " has no row of the analysed program's jars for the registering"
                    + " methods it declares (rows of other jars name them; read the program's jar and add a row): "
                    + unread);
        }
        final Map<JMethod, List<Callback>> listed = new HashMap<>();
        for (final Row row : rows) {
            final JMethod register = find(hierarchy, row.register());
            final JMethod callback = find(hierarchy, row.callback());
            if (register != null && callback != null) {
                if (row.argument() < 0 || row.argument() >= register.getParamCount()) {
                    throw new IllegalStateException(
                            LIST + " names argument " + row.argument() + " that " + row.register() + " lacks");
                }
                listed.computeIfAbsent(register, method -> new ArrayList<>())
                        .add(new Callback(row.argument(), callback));
            }
        }
        return listed;
    }

    static List<Path> paths(final List<String> jars) {
        return jars.stream().map(Path::of).toList();
    }

    @Override
    public void onNewCSMethod(final CSMethod csMethod) {
        Objects.requireNonNull(this.stackWalk, NO_START).onNewContextMethod(csMethod);
        if (this.foreign.byMethod().isEmpty()) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final JMethod method = csMethod.getMethod();
        List.copyOf(this.captures.getOrDefault(method, Set.of()))
                .forEach(capture -> this.pass(capture, csMethod.getContext()));
        if (!method.isAbstract()) {
            boolean creates = false;
            for (final Stmt stmt : method.getIR()) {
                creates |= stmt instanceof Invoke invoke && invoke.isDynamic();
                if (stmt instanceof Throw thrower) {
                    current.addPFGEdge(
                            current.getCSManager().getCSVar(csMethod.getContext(), thrower.getExceptionRef()),
                            Objects.requireNonNull(this.thrown, NO_START),
                            FlowKind.PARAMETER_PASSING);
                }
            }
            if (creates) {
                this.creators
                        .computeIfAbsent(method, creator -> new ArrayList<>())
                        .add(csMethod.getContext());
            }
        }
        if (this.confined.contains(method)
                && current.getCallGraph().entryMethods().anyMatch(csMethod::equals)) {
            // An entry method is called on an object the analysis does not see made.
            this.unconfine(method, "the analysis's entries");
        }
        for (final ForeignUpcalls.Upcall upcall : this.foreign.byMethod().getOrDefault(method, List.of())) {
            this.enter(csMethod, upcall);
        }
    }

    /**
     * Registers the objects an upcall of the foreign function API runs on, enters the static methods a stub without an
     * object runs, and enters its exception handlers. A handler's first parameter gets what any reached {@code throw}
     * throws: where a callback's exceptions come from is not followed.
     */
    private void enter(final CSMethod csMethod, final ForeignUpcalls.Upcall upcall) {
        final Solver current = CallGraphDump.require(this.solver);
        final CSCallSite site = current.getCSManager().getCSCallSite(csMethod.getContext(), upcall.site());
        this.added.register(upcall.site(), upcall.site().getMethodRef().resolve());
        for (final Var object : upcall.objects()) {
            this.watch(
                    current.getCSManager().getCSVar(csMethod.getContext(), object),
                    new Watch(site, null, null, upcall.leading()));
        }
        for (final JMethod target : upcall.targets()) {
            this.enter(site, current.getContextSelector().selectContext(site, target), target);
        }
        for (final JMethod handler : upcall.handlers()) {
            final Context context = current.getContextSelector().selectContext(site, handler);
            final CSVar parameter =
                    current.getCSManager().getCSVar(context, handler.getIR().getParam(0));
            this.enter(site, context, handler);
            current.addPFGEdge(
                    new PointerFlowEdge(
                            FlowKind.PARAMETER_PASSING, Objects.requireNonNull(this.thrown, NO_START), parameter),
                    parameter.getType());
        }
    }

    private void enter(final CSCallSite site, final Context context, final JMethod target) {
        final Solver current = CallGraphDump.require(this.solver);
        this.added.add(site.getCallSite(), target);
        current.addCallEdge(
                new Edge<>(CallKind.OTHER, site, current.getCSManager().getCSMethod(context, target)));
    }

    @Override
    public void onNewCallEdge(final Edge<CSCallSite, CSMethod> edge) {
        Objects.requireNonNull(this.stackWalk, NO_START).onNewCallEdge(edge);
        Objects.requireNonNull(this.writes, NO_START).onNewCallEdge(edge);
        final JMethod callee = edge.getCallee().getMethod();
        if (this.confined.contains(callee)
                && !ConfinedReceiver.isFresh(edge.getKind(), edge.getCallSite().getCallSite(), callee)) {
            this.unconfine(callee, edge.getCallSite().getCallSite());
        }
        final List<Callback> callbacks = this.registrations.computeIfAbsent(callee, this::of);
        if (callbacks.isEmpty()) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final CSCallSite site = edge.getCallSite();
        final InvokeExp invoke = site.getCallSite().getInvokeExp();
        for (final Callback callback : callbacks) {
            if (callback.argument() >= invoke.getArgCount()) {
                continue;
            }
            this.added.register(site.getCallSite(), callback.method());
            final CSVar argument =
                    current.getCSManager().getCSVar(site.getContext(), invoke.getArg(callback.argument()));
            this.watch(argument, new Watch(site, callback.method(), null, null));
        }
    }

    private void watch(final CSVar argument, final Watch watch) {
        if (this.watched.computeIfAbsent(argument, pointer -> new HashSet<>()).add(watch)) {
            this.dispatch(watch, CallGraphDump.require(this.solver).getPointsToSetOf(argument));
        }
    }

    @Override
    public void onNewPointsToSet(final CSVar pointer, final PointsToSet objects) {
        Objects.requireNonNull(this.stackWalk, NO_START).onNewPointsToSet(pointer, objects);
        Objects.requireNonNull(this.writes, NO_START).onNewPointsToSet(pointer, objects);
        final Set<Watch> watches = this.watched.get(pointer);
        if (watches != null) {
            for (final Watch watch : List.copyOf(watches)) {
                this.dispatch(watch, objects);
            }
        }
    }

    @Override
    public void onFinish() {
        LOG.log(
                System.Logger.Level.INFO,
                "upcalls: edges {0}, reached registering call sites {1}, unmodelled natives with a reference parameter of"
                        + " a non-final concrete type, Object or an array of such or of an interface (premise P-U) {2}",
                this.added.size,
                this.added.registered.size(),
                this.uncovered.size());
        if (!this.foreign.unused().isEmpty()) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "rows of {0} that the analysed jars do not need: {1}",
                    ForeignUpcalls.LIST,
                    this.foreign.unused());
        }
        if (!this.refused.isEmpty()) {
            // CallGraphDump refuses the run; a probe has none.
            LOG.log(System.Logger.Level.WARNING, "calls the analysis cannot enter: {0}", this.refused);
        }
    }

    /**
     * Adds the callback edge for each object of the set whose class implements the callback, or, of a watch without one,
     * the edges of every method a handle may run on the object ({@link #dispatchAll}). An object outside the watch's
     * leading type is never bound: the binding throws on it, so it gets no edge, as long as the leading type holds
     * ({@link #narrows}); the object is kept for {@link #widen}.
     */
    private void dispatch(final Watch watch, final @Nullable Iterable<CSObj> objects) {
        if (objects == null) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final ClassHierarchy hierarchy = current.getHierarchy();
        final boolean narrows = this.narrows(watch);
        for (final CSObj object : objects) {
            final JClass type = methods(object.getObject().getType(), hierarchy);
            if (type == null) {
                continue;
            }
            if (narrows
                    && !current.getTypeSystem()
                            .isSubtype(
                                    Objects.requireNonNull(watch.leading()).type(),
                                    object.getObject().getType())) {
                this.skipped.computeIfAbsent(watch, key -> new HashSet<>()).add(object);
                continue;
            }
            if (watch.creation() != null) {
                this.dispatchCaptured(watch, object, type);
            } else if (watch.callback() == null) {
                this.dispatchAll(watch.site(), object, type);
            } else if (hierarchy.isSubclass(watch.callback().getDeclaringClass(), type)) {
                this.dispatch(
                        watch.site(),
                        object,
                        hierarchy.dispatch(type, watch.callback().getRef()));
            }
        }
    }

    private void dispatch(final CSCallSite site, final CSObj object, final @Nullable JMethod target) {
        if (target != null && !target.isAbstract()) {
            final Solver current = CallGraphDump.require(this.solver);
            final Context context = current.getContextSelector().selectContext(site, object, target);
            current.addVarPointsTo(context, target.getIR().getThis(), object);
            this.enter(site, context, target);
        }
    }

    /**
     * Whether a watch leaves out the objects outside its leading type: it has one, and the field the type rests on, if
     * any, has no write the analysis sees besides the one the proof read ({@link FinalFieldWrites}), or is read of an
     * object that no such write can have reached, as every call the analysis sees makes it ({@link ConfinedReceiver}).
     */
    private boolean narrows(final Watch watch) {
        final ForeignUpcalls.Leading leading = watch.leading();
        if (leading == null) {
            return false;
        }
        final JField field = leading.field();
        // Before the start, which guards the fields, no call was followed, so no write was seen.
        return field == null
                || this.writes == null
                || this.writes.holds(field)
                || (leading.confined()
                        && this.confined.contains(watch.site().getCallSite().getContainer()));
    }

    /**
     * Takes a method out of those that read their handle of a confined object: the analysis sees a call that may pass
     * another one.
     */
    private void unconfine(final JMethod method, final Object caller) {
        this.confined.remove(method);
        LOG.log(System.Logger.Level.INFO, "the receiver of {0} is not confined: entered from {1}", method, caller);
        this.widen();
    }

    /**
     * Ends the narrowing of each watch whose leading type no longer holds ({@link #narrows}): the objects it left out are
     * dispatched now, and later ones are not left out. The result is that of no narrowing for that watch, whenever the
     * write or the call that ended it appears.
     */
    private void widen() {
        final List<Map.Entry<Watch, Set<CSObj>>> widened = this.skipped.entrySet().stream()
                .filter(entry -> !this.narrows(entry.getKey()))
                .toList();
        for (final Map.Entry<Watch, Set<CSObj>> entry : widened) {
            this.skipped.remove(entry.getKey());
            this.dispatch(entry.getKey(), entry.getValue());
        }
    }

    /** The class an object of a type has its methods from, an array from {@code Object}; null if it is not analysed. */
    private static @Nullable JClass methods(final Type type, final ClassHierarchy hierarchy) {
        if (type instanceof ArrayType) {
            return hierarchy.getClass("java.lang.Object");
        }
        return type instanceof ClassType classType ? classType.getJClass() : null;
    }

    /**
     * Adds the edges of an object bound to a handle of unknown target: the static methods the program's handles name, for
     * each parameter it fits, every abstract method of its types, and every instance method its program types declare
     * themselves; of a lambda object, its implementation. A memory segment has no callback of its own: its interface is
     * sealed and the JDK's own.
     */
    private void dispatchAll(final CSCallSite site, final CSObj object, final JClass type) {
        final ClassHierarchy hierarchy = CallGraphDump.require(this.solver).getHierarchy();
        this.foreign.statics().forEach(target -> this.enterStatic(site, object, target));
        if (LambdaAnalysis.isLambdaObj(object.getObject())) {
            this.enterLambda(site, object);
        }
        if (this.segment != null && hierarchy.isSubclass(this.segment, type)) {
            return;
        }
        for (final JMethod callback : abstractMethods(type)) {
            this.dispatch(site, object, hierarchy.dispatch(type, callback.getRef()));
        }
        for (final JClass declaring : types(type)) {
            if (this.foreign.declares(declaring)) {
                for (final JMethod method : declaring.getDeclaredMethods()) {
                    if (!method.isStatic() && !method.isConstructor()) {
                        this.dispatch(site, object, method);
                    }
                }
            }
        }
    }

    /** Adds the edge to a static method that gets the object in a parameter; none if no parameter takes it. */
    private void enterStatic(final CSCallSite site, final CSObj object, final JMethod target) {
        final Solver current = CallGraphDump.require(this.solver);
        for (int index = 0; index < target.getParamCount(); index++) {
            final Type parameter = target.getParamType(index);
            if (parameter instanceof ReferenceType
                    && MergedArrayObjs.isSubtype(current.getTypeSystem(), parameter, object.getObject())) {
                final Context context = current.getContextSelector().selectContext(site, target);
                current.addVarPointsTo(context, target.getIR().getParam(index), object);
                this.enter(site, context, target);
            }
        }
    }

    /**
     * Adds the edge to what a lambda object runs: its interface has no body to dispatch to. The captured values come from
     * every context of the creating method, as the object does not tell which. A method reference on its first argument
     * is not entered: what native code passes it is no object of the program.
     */
    private void enterLambda(final CSCallSite site, final CSObj object) {
        if (!(object.getObject().getAllocation() instanceof Invoke creation)
                || !(creation.getInvokeExp() instanceof InvokeDynamic dynamic)
                || !(dynamic.getBootstrapArgs().get(1) instanceof MethodHandle handle)) {
            this.refused.add("a lambda object without its creation, bound to a handle at " + site + ": " + object);
            return;
        }
        if (!this.lambdas.add(new LambdaEntry(site, creation))) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final JMethod target = handle.getMethodRef().resolveNullable();
        if (target == null) {
            this.refused.add("a lambda of an unknown implementation bound to a handle at " + site + ": " + creation);
            return;
        }
        if (handle.getKind() == MethodHandle.Kind.REF_newInvokeSpecial) {
            this.construct(site, creation, target);
        } else if (target.isStatic()) {
            final Context context = current.getContextSelector().selectContext(site, target);
            this.enter(site, context, target);
            this.capture(creation, 0, target, context);
        } else if (!dynamic.getArgs().isEmpty()) {
            this.capture(
                    creation, new Capture(dynamic.getArgs().getFirst(), null, new Watch(site, target, creation, null)));
        }
    }

    /** Adds the edge of a constructor reference to its constructor, on a new object. */
    private void construct(final CSCallSite site, final Invoke creation, final JMethod constructor) {
        final Solver current = CallGraphDump.require(this.solver);
        final JClass type = constructor.getDeclaringClass();
        final CSObj made = current.getCSManager()
                .getCSObj(
                        current.getContextSelector().getEmptyContext(),
                        current.getHeapModel().getMockObj(MADE, creation, type.getType(), creation.getContainer()));
        final Context context = current.getContextSelector().selectContext(site, made, constructor);
        current.addVarPointsTo(context, constructor.getIR().getThis(), made);
        this.enter(site, context, constructor);
        this.capture(creation, 0, constructor, context);
    }

    /** Adds the edge of a lambda's captured receiver to the implementation, dispatched unless it is private or special. */
    private void dispatchCaptured(final Watch watch, final CSObj receiver, final JClass type) {
        final Solver current = CallGraphDump.require(this.solver);
        final JMethod named = Objects.requireNonNull(watch.callback(), "a lambda's implementation");
        final Invoke creation = Objects.requireNonNull(watch.creation(), "a lambda's creation");
        if (LambdaAnalysis.isLambdaObj(receiver.getObject()) && named.isAbstract()) {
            this.enterLambda(watch.site(), receiver);
        } else if (current.getHierarchy().isSubclass(named.getDeclaringClass(), type)) {
            final JMethod target =
                    isDirect(creation, named) ? named : current.getHierarchy().dispatch(type, named.getRef());
            if (target != null && !target.isAbstract()) {
                this.dispatch(watch.site(), receiver, target);
                this.capture(
                        creation,
                        1,
                        target,
                        current.getContextSelector().selectContext(watch.site(), receiver, target));
            }
        }
    }

    private static boolean isDirect(final Invoke creation, final JMethod target) {
        return target.isPrivate()
                || (creation.getInvokeExp() instanceof InvokeDynamic dynamic
                        && dynamic.getBootstrapArgs().get(1) instanceof MethodHandle handle
                        && handle.getKind() == MethodHandle.Kind.REF_invokeSpecial);
    }

    /** Passes the captured values of a creation, from an index on, to the first parameters of the implementation. */
    private void capture(final Invoke creation, final int from, final JMethod target, final Context context) {
        final List<Var> captured = creation.getInvokeExp().getArgs();
        for (int index = from; index < captured.size(); index++) {
            final Var parameter = target.getIR().getParam(index - from);
            if (parameter.getType() instanceof ReferenceType) {
                final CSVar passed =
                        CallGraphDump.require(this.solver).getCSManager().getCSVar(context, parameter);
                this.capture(creation, new Capture(captured.get(index), passed, null));
            }
        }
    }

    /** Applies a capture in every context of the creating method, those still to be reached included. */
    private void capture(final Invoke creation, final Capture capture) {
        final JMethod creator = creation.getContainer();
        if (this.captures
                .computeIfAbsent(creator, method -> new LinkedHashSet<>())
                .add(capture)) {
            List.copyOf(this.creators.getOrDefault(creator, List.of())).forEach(context -> this.pass(capture, context));
        }
    }

    private void pass(final Capture capture, final Context context) {
        final Solver current = CallGraphDump.require(this.solver);
        final CSVar variable = current.getCSManager().getCSVar(context, capture.variable());
        if (capture.parameter() != null) {
            current.addPFGEdge(
                    new PointerFlowEdge(FlowKind.PARAMETER_PASSING, variable, capture.parameter()),
                    capture.parameter().getType());
        } else if (capture.watch() != null) {
            this.watch(variable, capture.watch());
        }
    }

    /** The registrations of a reached callee: its list rows, and for an unmodelled native the rule's. */
    private List<Callback> of(final JMethod callee) {
        final List<Callback> callbacks = new ArrayList<>(this.listed.getOrDefault(callee, List.of()));
        if (callee.isNative() && callee.getIR().getStmts().stream().allMatch(Return.class::isInstance)) {
            this.ruleCallbacks(callee, callbacks);
        }
        return callbacks.isEmpty() ? List.of() : List.copyOf(callbacks);
    }

    /**
     * Adds the rule's registrations of an unmodelled native: the abstract methods of each reference parameter of an
     * interface or abstract type. A parameter of a native not on the list that the rule does not cover but whose objects
     * may still be called back ({@link #mayCallBack}) is counted for the premise's census. An interface without abstract
     * methods only marks its objects; with a {@code java.lang.reflect.Method} beside it the native calls the method that
     * one names, so every abstract method an interface below the marker declares is registered.
     */
    private void ruleCallbacks(final JMethod callee, final List<Callback> into) {
        final boolean named =
                callee.getParamTypes().stream().anyMatch(type -> type.getName().equals("java.lang.reflect.Method"));
        for (int index = 0; index < callee.getParamCount(); index++) {
            final Type parameter = callee.getParamType(index);
            if (parameter instanceof ClassType type
                    && type.getJClass() != null
                    && (type.getJClass().isInterface() || type.getJClass().isAbstract())) {
                this.ruleCallbacks(callee, index, type, named, into);
            } else if (!this.listed.containsKey(callee) && mayCallBack(parameter)) {
                this.uncovered.add(callee);
                this.notCalledBack(callee, index, "every method of " + parameter.getName());
            }
        }
    }

    /** The registrations of one parameter of an interface or abstract type; {@code named} if a {@code java.lang.reflect.Method} stands beside it. */
    private void ruleCallbacks(
            final JMethod callee,
            final int index,
            final ClassType type,
            final boolean named,
            final List<Callback> into) {
        final List<JMethod> own = abstractMethods(type.getJClass());
        if (!this.listed.containsKey(callee) && type.getJClass().isAbstract()) {
            this.notCalledBack(callee, index, "the methods of " + type.getName() + " that are not abstract");
        }
        final boolean marker = own.isEmpty() && named && type.getJClass().isInterface();
        for (final JMethod method : marker ? this.methodsBelow(type.getJClass()) : own) {
            into.add(new Callback(index, method));
        }
    }

    /** Tells what premise P-U says native code does not call on an object it receives. */
    private void notCalledBack(final JMethod callee, final int index, final String methods) {
        CallGraphDump.require(this.solver).getLeftOut().add(NATIVE_CALLBACKS, callee, index, methods);
    }

    /** The abstract instance methods the interfaces below a marker interface declare, in the order of their keys. */
    private List<JMethod> methodsBelow(final JClass marker) {
        return CallGraphDump.require(this.solver).getHierarchy().getAllSubclassesOf(marker).stream()
                .filter(JClass::isInterface)
                .flatMap(declaring -> declaring.getDeclaredMethods().stream())
                .filter(method -> method.isAbstract() && !method.isStatic())
                .sorted(Comparator.comparing(CallGraphDump::key))
                .toList();
    }

    /**
     * Whether a parameter the rule does not cover may still hand native code an object of a client class whose method
     * it calls back: a class type that is not final (a concrete class or {@code Object}, which a client class may
     * extend), or an array whose element type is such a class or an interface or abstract class. A final class has no
     * client subclass; a primitive or an array of primitives holds no object.
     */
    static boolean mayCallBack(final Type parameter) {
        if (parameter instanceof ClassType type) {
            return type.getJClass() != null && !type.getJClass().isFinal();
        }
        if (parameter instanceof ArrayType array) {
            return array.baseType() instanceof ClassType element
                    && element.getJClass() != null
                    && !element.getJClass().isFinal();
        }
        return false;
    }

    /** The abstract instance methods of a type and of its supertypes. */
    static List<JMethod> abstractMethods(final JClass type) {
        return types(type).stream()
                .flatMap(declaring -> declaring.getDeclaredMethods().stream())
                .filter(method -> method.isAbstract() && !method.isStatic())
                .toList();
    }

    /** A type and its supertypes. */
    static Set<JClass> types(final @Nullable JClass type) {
        final Set<JClass> seen = new LinkedHashSet<>();
        final Deque<JClass> pending = new ArrayDeque<>();
        if (type != null) {
            pending.add(type);
        }
        while (!pending.isEmpty()) {
            final JClass next = pending.pop();
            if (seen.add(next)) {
                // A class the analysed program does not hold leaves a null in the list.
                next.getInterfaces().stream().filter(Objects::nonNull).forEach(pending::add);
                if (next.getSuperClass() != null) {
                    pending.add(next.getSuperClass());
                }
            }
        }
        return seen;
    }

    /** Whether the analysed program has the class of a method key and that class declares the method. */
    private static boolean declares(final ClassHierarchy hierarchy, final String key) {
        final int hash = key.indexOf('#');
        final JClass owner =
                hash <= 0 ? null : hierarchy.getClass(key.substring(0, hash).replace('/', '.'));
        return owner != null
                && owner.getDeclaredMethods().stream()
                        .anyMatch(method -> CallGraphDump.key(method).equals(key));
    }

    /**
     * The method a key names in the analysed program, or null if its class is not analysed (a library outside the
     * scope). A class that is analysed but no longer declares the method fails: the row would otherwise drop the
     * upcall row the reader falls back on without a trace.
     */
    private static @Nullable JMethod find(final ClassHierarchy hierarchy, final String key) {
        final int hash = key.indexOf('#');
        if (hash <= 0) {
            throw new IllegalArgumentException("not a method key owner#name(desc): " + key);
        }
        final JClass owner = hierarchy.getClass(key.substring(0, hash).replace('/', '.'));
        if (owner == null) {
            return null;
        }
        for (final JMethod method : owner.getDeclaredMethods()) {
            if (CallGraphDump.key(method).equals(key)) {
                return method;
            }
        }
        throw new IllegalStateException(LIST + " names a method its class does not declare: " + key);
    }

    /**
     * The rows of every copy of the registration list on the class path, of every jar ({@link HandReadTables}; a run
     * has one, the list must exist).
     *
     * @throws IllegalStateException if a row is malformed
     */
    static List<Row> rows() {
        return lines().stream().map(Row::parse).toList();
    }

    /**
     * The rows that apply to a program ({@link HandReadTables#applying}), after every row of every jar is checked for
     * its form; a row whose classes the analysis does not hold is left out by {@link #listed}.
     *
     * @param jars the program's jar names ({@link HandReadTables#jarNames})
     * @throws IllegalStateException if a row is malformed
     */
    static List<Row> rows(final Set<String> jars) {
        final List<String> lines = lines();
        lines.forEach(Row::parse);
        return HandReadTables.applying(HandReadTables.Table.UPCALLS, lines, jars).stream()
                .map(Row::parse)
                .toList();
    }

    /**
     * The registering method of every row of every jar ({@link HandReadTables#crossValues}), which the key of a graph
     * covers too.
     */
    static Set<String> registers() {
        return HandReadTables.crossValues(HandReadTables.Table.UPCALLS, lines());
    }

    private static List<String> lines() {
        Objects.requireNonNull(UpcallPlugin.class.getResource(LIST), "the registration list " + LIST);
        try {
            return HandReadTables.resourceRows(HandReadTables.Table.UPCALLS);
        } catch (final IOException e) {
            throw new UncheckedIOException("cannot read the registration list " + LIST, e);
        }
    }

    /**
     * One row of the registration list.
     *
     * @param jar the jar of the registering method: {@value HandReadTables#JDK} for the JDK's, {@code client@<release>}
     *     for a release's client, else the jar's file name
     * @param register the registering method's key
     * @param argument the index of the registered argument (0 = the first after the receiver)
     * @param callback the callback method's key
     * @param at the client sites that register
     * @param about the mechanism
     */
    record Row(String jar, String register, int argument, String callback, String at, String about) {

        private static Row parse(final String line) {
            final String[] columns = line.split("\t", -1);
            if (columns.length != COLUMNS
                    || columns[0].isBlank()
                    || columns[1].indexOf('#') <= 0
                    || columns[3].indexOf('#') <= 0
                    || columns[4].isBlank()
                    || columns[5].isBlank()) {
                throw new IllegalStateException("not a registration row of " + LIST + ": " + line);
            }
            final int argument;
            try {
                argument = Integer.parseInt(columns[2]);
            } catch (final NumberFormatException e) {
                throw new IllegalStateException("not an argument index in " + LIST + ": " + line, e);
            }
            if (argument < 0) {
                throw new IllegalStateException("negative argument index in " + LIST + ": " + line);
            }
            return new Row(columns[0], columns[1], argument, columns[3], columns[4], columns[5]);
        }
    }

    /**
     * The reached registering call sites with the callbacks they register, and the edges the plugin added, by
     * registering call site: the callback methods each site enters. Read by {@link CallGraphDump}, which marks every
     * reached registering client site (whether or not its argument gave an edge) and is to leave callbacks only these
     * edges enter out of the main reach.
     */
    static final class Edges {

        private final Map<Invoke, Set<JMethod>> registered = new HashMap<>();
        private final Map<Invoke, Set<JMethod>> bySite = new HashMap<>();
        private int size;

        private Edges() {}

        private void register(final Invoke site, final JMethod callback) {
            this.registered.computeIfAbsent(site, call -> new HashSet<>()).add(callback);
        }

        private void add(final Invoke site, final JMethod callback) {
            if (this.bySite.computeIfAbsent(site, call -> new HashSet<>()).add(callback)) {
                this.size++;
            }
        }

        /**
         * Returns the callbacks a reached call site registers: the abstract or listed callback methods, not the
         * dispatched targets; at a call of the foreign function API the JDK method it calls.
         *
         * @param site the call site
         * @return the callbacks, empty when the site is not a reached registering call
         */
        Set<JMethod> registered(final Invoke site) {
            return this.registered.getOrDefault(site, Set.of());
        }

        /**
         * Returns the reached registering call sites.
         *
         * @return a copy of the sites
         */
        Set<Invoke> registeringSites() {
            return Set.copyOf(this.registered.keySet());
        }

        /**
         * Returns whether the plugin added an edge from the call site to the callee.
         *
         * @param site the call site
         * @param callee the callee
         * @return true for an upcall edge
         */
        boolean contains(final Invoke site, final JMethod callee) {
            final Set<JMethod> callbacks = this.bySite.get(site);
            return callbacks != null && callbacks.contains(callee);
        }
    }

    /** A callback of a registering method's argument. */
    record Callback(int argument, JMethod method) {}

    /**
     * A reached registration: the call site and the callback its argument's objects get, or null for every one.
     *
     * @param creation the invokedynamic call whose captured receivers the objects are, or null
     * @param leading the type every object the registration really gets is an instance of ({@link
     *     ForeignUpcalls.Upcall#leading}) while it holds ({@link #narrows}), or null if unknown
     */
    private record Watch(
            CSCallSite site,
            @Nullable JMethod callback,
            @Nullable Invoke creation,
            ForeignUpcalls.@Nullable Leading leading) {}

    /** A lambda object bound at a call. */
    private record LambdaEntry(CSCallSite site, Invoke creation) {}

    /**
     * What a creation of a lambda passes to the lambda's implementation, entered under a context, or watches.
     *
     * @param variable the captured variable of the creating method
     * @param parameter the parameter it is passed to; null when its objects are the receivers of a watch
     * @param watch the watch of the receivers; null for a parameter
     */
    private record Capture(
            Var variable,
            @Nullable CSVar parameter,
            @Nullable Watch watch) {}
}
