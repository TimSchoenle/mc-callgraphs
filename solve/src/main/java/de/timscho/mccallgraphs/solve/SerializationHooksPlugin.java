package de.timscho.mccallgraphs.solve;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.graph.flowgraph.FlowKind;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.heap.MergedArrayObjs;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.PointerFlowEdge;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.core.solver.Transfer;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadArray;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ArrayType;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.ReferenceType;
import pascal.taie.language.type.Type;

/**
 * Analysis plugin of the serialization hooks {@code ObjectStreamClass} calls through a reflective
 * {@code Method#invoke} on a {@code Method} it looked up by name on the class of the object being written or read
 * ({@link SerializationHooks}: {@code writeObject}, {@code writeReplace}, {@code readObject}, {@code readObjectNoData},
 * {@code readResolve}). The analysis cannot resolve that {@code Method}, so without the plugin no hook is reached, even
 * for an object the program allocates and writes to an {@code ObjectOutputStream}.
 *
 * <p>When the analysis reaches a hook invoker, its {@code Method#invoke} call gets an edge to each method the hook is
 * on each object of the invoker's object parameter, typed by the object's class, with the object as the receiver, the
 * invoker's stream as the argument of {@code writeObject} and {@code readObject}, and the result of
 * {@code writeReplace} and {@code readResolve} as the invoker's (so a replacement is written in the object's place).
 * {@code Externalizable#writeExternal} and {@code #readExternal} need no model: the stream calls them by an ordinary
 * interface call. An object typed by an interface or an abstract class gets the hooks of every concrete subclass, and
 * so does a mock object of a declared type that is not final ({@link #standsForAnySubtype}). A
 * lambda object at {@code invokeWriteReplace} has its captured values written in its place, as the
 * {@code SerializedLambda} its generated {@code writeReplace} returns does. A serializable lambda reaches the stream
 * through the casts to its added interfaces. The Tai-e fork types it by a class that implements them, so it passes
 * those casts; a lambda object whose type lacks an added interface (a phantom marker, a creation that cannot link) is
 * filtered out there, and the plugin passes it across ({@link LambdaInterfaceCasts}).
 *
 * <p>The plugin is on in the module's profile ({@code profiles/client.properties}). The objects deserialization creates
 * come from the opt-in {@link DeserializationPlugin}; the read hooks reach them through this plugin.
 */
public final class SerializationHooksPlugin implements Plugin {

    private static final String HOOK_CLASS = Method.class.getName();
    private static final String HOOK_CALL = "java.lang.Object invoke(java.lang.Object,java.lang.Object[])";
    /** The fork's option that merges reflective arrays ({@link MergedArrayObjs}); negative while it is off. */
    private static final String ARRAY_MERGE = "reflective-array-merge";

    private static final System.Logger LOG = System.getLogger(SerializationHooksPlugin.class.getName());

    private @Nullable Solver solver;

    /** The reached hook invokers, by their object parameter. */
    private final Map<CSVar, List<HookWatch>> hookWatches = new HashMap<>();

    /**
     * The casts, array stores and loads from merged arrays a lambda object may pass ({@link LambdaInterfaceCasts}), by
     * the reached method that has them.
     */
    private final Map<JMethod, List<Stmt>> lambdaSites = new HashMap<>();

    /**
     * The reached casts a lambda object may pass, by their operand under the method's context: the casts to a type
     * that an interface seen so far implements ({@link LambdaInterfaceCasts#mayPass}).
     */
    private final Map<CSVar, List<CastWatch>> castWatches = new HashMap<>();

    /**
     * The reached array loads a lambda object may pass, by their array under the method's context, with the loaded
     * variable and its type: the analysis filters a load from a merged array by that type, as a cast.
     */
    private final Map<CSVar, List<CastWatch>> loadWatches = new HashMap<>();

    /** Per type of a loaded variable, what passes the lambda objects to it that the analysis's filter drops. */
    private final Map<Type, Transfer> loadedLambdas = new HashMap<>();

    /**
     * The reached casts (and loads) to a type that no interface seen so far implements: no lambda object passes them, so
     * their operands' objects are not scanned until a newly seen interface implements their type
     * ({@link #watchNewCasts}).
     */
    private List<DormantCast> dormantCasts = new ArrayList<>();

    /** The reached array stores a lambda object may pass, by their array and by their value under the context. */
    private final Map<CSVar, List<StoreWatch>> storeWatches = new HashMap<>();

    /**
     * The hook targets on an object of exactly its class, by hook and class: the same for every such object of the
     * class.
     */
    private final Map<SerializationHooks, Map<JClass, List<JMethod>>> exactTargetsByHook =
            new EnumMap<>(SerializationHooks.class);

    /**
     * The hook targets on an object whose class's targets are those of each concrete subclass ({@link #expands}: an
     * interface, an abstract class, or a class that is not final for an object that stands for any subtype), by hook
     * and class.
     */
    private final Map<SerializationHooks, Map<JClass, List<JMethod>>> anySubtypeTargetsByHook =
            new EnumMap<>(SerializationHooks.class);

    /** Which lambda object passes which cast; set with the solver. */
    private @Nullable LambdaInterfaceCasts lambdaPasses;

    /**
     * A reached cast a lambda object may pass: its result under the method's context and its cast type; of an array
     * load, the loaded variable and that variable's type.
     */
    private record CastWatch(CSVar result, Type type) {}

    /**
     * A reached cast or array load not watched yet ({@link #dormantCasts}): its operand (a load's array) under the
     * method's context, its watch and whether it is a load.
     */
    private record DormantCast(CSVar operand, CastWatch watch, boolean load) {}

    /** A reached array store a lambda object may pass: its array and its value under the method's context. */
    private static final class StoreWatch {

        private final CSVar array;

        private final CSVar value;

        /**
         * Whether the value's objects held a lambda object that may pass beyond its type
         * ({@link LambdaInterfaceCasts#mayPassBeyondType}) when they were last checked: at the registration all of
         * them, then each new object at its event. Never taken back, since a points-to set only grows.
         */
        private boolean lambdaSeen;

        private StoreWatch(final CSVar array, final CSVar value) {
            this.array = array;
            this.value = value;
        }
    }

    /**
     * A reached hook invoker: the hook, the invoker's reflective {@code Method#invoke} call under the invoker's context,
     * and the invoker.
     */
    private record HookWatch(SerializationHooks hooks, CSCallSite site, JMethod invoker) {}

    private int hookEdges;
    private int expandedObjects;
    private int lambdaObjects;
    private int lambdaCastObjects;
    private int lambdaStoreObjects;
    private int castWatchCount;
    private int activeCastWatchCount;
    private int storeWatchCount;
    private int loadWatchCount;

    /** Whether the solve has merged array objects, the only arrays whose loads the analysis filters. */
    private boolean mergesArrays;

    /** The time spent watching the lambda casts and stores, for the cost line at the finish. */
    private long lambdaWatchNanos;

    /** The time spent finding the hook targets of the objects' classes, for the cost line at the finish. */
    private long targetNanos;

    /** Creates the plugin; the analysis instantiates it by name. */
    public SerializationHooksPlugin() {
        // The analysis sets the solver before any other call.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
        // Here, not at the start: a plugin started before this one (the entry points) reaches methods already.
        this.lambdaPasses = new LambdaInterfaceCasts(solver.getTypeSystem());
        this.mergesArrays =
                solver.getOptions().has(ARRAY_MERGE) && solver.getOptions().getInt(ARRAY_MERGE) >= 0;
    }

    /**
     * Finds the lambda casts, stores and loads of a newly reached method, notes the interfaces its lambda creations add
     * ({@link LambdaInterfaceCasts#noteCreations}) and watches the dormant casts they can pass; the analysis calls it
     * before its contexts.
     */
    @Override
    public void onNewMethod(final JMethod method) {
        final long start = System.nanoTime();
        final List<Stmt> sites = LambdaInterfaceCasts.candidates(method, this.mergesArrays);
        if (!sites.isEmpty()) {
            this.lambdaSites.put(method, sites);
        }
        Objects.requireNonNull(this.lambdaPasses, "set with the solver").noteCreations(method);
        this.watchNewCasts();
        this.lambdaWatchNanos += System.nanoTime() - start;
    }

    @Override
    public void onNewCSMethod(final CSMethod csMethod) {
        this.watchLambdaSites(csMethod);
        final @Nullable SerializationHooks hooks =
                SerializationHooks.ofInvoker(csMethod.getMethod().getSignature());
        if (hooks != null) {
            this.watchHooks(csMethod, hooks);
        }
    }

    @Override
    public void onNewPointsToSet(final CSVar csVar, final PointsToSet pts) {
        final List<HookWatch> watches = this.hookWatches.get(csVar);
        if (watches != null) {
            for (final HookWatch watch : watches) {
                this.callHooks(watch, pts);
            }
        }
        final List<CastWatch> casts = this.castWatches.getOrDefault(csVar, List.of());
        final List<StoreWatch> stores = this.storeWatches.getOrDefault(csVar, List.of());
        final List<CastWatch> loads = this.loadWatches.getOrDefault(csVar, List.of());
        if (casts.isEmpty() && stores.isEmpty() && loads.isEmpty()) {
            return;
        }
        final long start = System.nanoTime();
        for (final CastWatch cast : casts) {
            this.passLambdas(cast, pts);
        }
        for (final StoreWatch store : stores) {
            this.storeLambdas(store, csVar, pts);
        }
        for (final CastWatch load : loads) {
            this.loadLambdas(load, pts);
        }
        this.watchNewCasts();
        this.lambdaWatchNanos += System.nanoTime() - start;
    }

    /**
     * Refuses a JDK whose {@code ObjectStreamClass} lacks one of the hook invokers: the model would add no edge for
     * that hook, silently.
     */
    @Override
    public void onStart() {
        final Solver current = CallGraphDump.require(this.solver);
        for (final SerializationHooks hooks : SerializationHooks.values()) {
            if (current.getHierarchy().getMethod(hooks.invoker()) == null) {
                throw new IllegalStateException("the serialization hook model expects the JDK method " + hooks.invoker()
                        + ", which the analysed class path lacks");
            }
        }
    }

    @Override
    public void onFinish() {
        LOG.log(
                System.Logger.Level.INFO,
                "serialization hooks: hook edges {0}, target lookups expanded to subtypes {1}, lambda objects replaced {2},"
                        + " methods with lambda casts, stores or loads {3}, cast watches {4}, store watches {5},"
                        + " lambda objects passed at casts {6} and at stores {7}, lambda watch time {8} ms,"
                        + " cast watches scanning {9}, hook target time {10} ms, merged array load watches {11}",
                this.hookEdges,
                this.expandedObjects,
                this.lambdaObjects,
                this.lambdaSites.size(),
                this.castWatchCount,
                this.storeWatchCount,
                this.lambdaCastObjects,
                this.lambdaStoreObjects,
                this.lambdaWatchNanos / 1_000_000L,
                this.activeCastWatchCount,
                this.targetNanos / 1_000_000L,
                this.loadWatchCount);
    }

    /**
     * The hook targets on an object typed by the class ({@link #expandedTargets}), computed once per class and kind of
     * object.
     */
    private List<JMethod> targets(final SerializationHooks hooks, final JClass type, final boolean anySubtype) {
        final boolean expanded = expands(type, anySubtype);
        if (expanded) {
            this.expandedObjects++;
        }
        final long start = System.nanoTime();
        final ClassHierarchy hierarchy = CallGraphDump.require(this.solver).getHierarchy();
        final List<JMethod> targets = (expanded ? this.anySubtypeTargetsByHook : this.exactTargetsByHook)
                .computeIfAbsent(hooks, key -> new HashMap<>())
                .computeIfAbsent(type, key -> expandedTargets(hooks, key, anySubtype, hierarchy));
        this.targetNanos += System.nanoTime() - start;
        return targets;
    }

    /**
     * Whether an object stands for an object of any subtype of its type rather than of exactly its type: a mock object
     * the analysis types by a declared type (an entry method's parameter object, a field or element object below it,
     * and any other mock object), except the mock objects whose type is the class of the object they stand for (the
     * entry receivers {@link CallGraphEntries} creates, one per concrete class, the objects of
     * {@link DeserializationPlugin}, and the object Tai-e's reflection model creates at a resolved {@code newInstance},
     * typed by the class it resolved; the model keeps its descriptor {@code ReflectiveObj} private, so its text is
     * matched) and the static field base of {@link VarHandlePlugin}, which stands for no object of a subtype. An
     * allocated object or a constant is of exactly its type. A mock object of an unknown kind counts as any subtype:
     * missing a hook of a subclass loses edges, expanding one only adds some.
     *
     * <p>Accepted gap: the reflection model resolves {@code getClass()} on an object of a declared type to that type,
     * so a reflective object instantiated from it misses the hooks of the subclasses, as it already misses their
     * constructors. Expanding the reflective objects instead multiplied the hook edges of the fixtures sixfold (746 to
     * 4,646) and reached hooks of classes nothing writes.
     */
    static boolean standsForAnySubtype(final Obj object) {
        return object instanceof MockObj mock
                && !CallGraphEntries.isReceiver(mock)
                && !DeserializationPlugin.isDeserialized(mock)
                && !VarHandlePlugin.isStaticBase(mock)
                && !"ReflectiveObj".equals(mock.getDescriptor().string());
    }

    /**
     * Whether the hook targets on an object typed by the class are those of each concrete subclass: for an interface or
     * an abstract class, which has no objects of its own, and for a class that is not final when the object stands for
     * any subtype.
     */
    private static boolean expands(final JClass type, final boolean anySubtype) {
        return type.isInterface() || type.isAbstract() || (anySubtype && !type.isFinal());
    }

    /**
     * The hook targets on an object typed by the class. An object typed by an interface or an abstract class (a mock
     * object of a declared type), and an object that stands for any subtype ({@link #standsForAnySubtype}) typed by a
     * class that is not final, stands for an object of any concrete subclass, so it gets the targets of each.
     */
    static List<JMethod> expandedTargets(
            final SerializationHooks hooks,
            final JClass type,
            final boolean anySubtype,
            final ClassHierarchy hierarchy) {
        if (!expands(type, anySubtype)) {
            return hooks.targets(type, hierarchy);
        }
        final Set<JMethod> targets = new LinkedHashSet<>();
        for (final JClass subclass : hierarchy.getAllSubclassesOf(type)) {
            if (!subclass.isInterface() && !subclass.isAbstract()) {
                targets.addAll(hooks.targets(subclass, hierarchy));
            }
        }
        return List.copyOf(targets);
    }

    /**
     * Writes a lambda object's captured values in its place: the class the lambda metafactory generates for a
     * serializable lambda has a {@code writeReplace} that returns a {@code SerializedLambda} holding them, which the
     * stream then writes with each captured value. The analysis has no such class, so at {@code invokeWriteReplace}
     * each captured value of the creating {@code invokedynamic} (read under the lambda object's context, as
     * {@link LambdaAnalysis} reads it) flows to the invoker's result, which the stream writes in the object's place.
     */
    private void replaceLambda(final HookWatch watch, final CSObj object) {
        final @Nullable Var result = watch.site().getCallSite().getLValue();
        if (watch.hooks() != SerializationHooks.WRITE_REPLACE
                || result == null
                || !(object.getObject() instanceof MockObj mock)
                || !(mock.getAllocation() instanceof Invoke creation)) {
            return;
        }
        this.lambdaObjects++;
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        for (final Var captured : creation.getInvokeExp().getArgs()) {
            if (captured.getType() instanceof ReferenceType) {
                current.addPFGEdge(new PointerFlowEdge(
                        FlowKind.OTHER,
                        manager.getCSVar(object.getContext(), captured),
                        manager.getCSVar(watch.site().getContext(), result)));
            }
        }
    }

    /** Registers a reached hook invoker and calls its hooks on the objects its object parameter already has. */
    private void watchHooks(final CSMethod csMethod, final SerializationHooks hooks) {
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final JMethod invoker = csMethod.getMethod();
        final HookWatch watch =
                new HookWatch(hooks, manager.getCSCallSite(csMethod.getContext(), call(invoker)), invoker);
        final CSVar object =
                manager.getCSVar(csMethod.getContext(), invoker.getIR().getParam(0));
        this.hookWatches.computeIfAbsent(object, key -> new ArrayList<>()).add(watch);
        this.callHooks(watch, current.getPointsToSetOf(object));
    }

    /**
     * Adds the edge from the invoker's reflective call to each hook target of each object, with the object as the
     * receiver, the invoker's stream as the argument of a hook that takes it, and the hook's result as the call's.
     */
    private void callHooks(final HookWatch watch, final @Nullable PointsToSet objects) {
        if (objects == null) {
            return;
        }
        for (final CSObj object : objects) {
            if (LambdaAnalysis.isLambdaObj(object.getObject())) {
                this.replaceLambda(watch, object);
            } else if (object.getObject().getType() instanceof ClassType type && type.getJClass() != null) {
                final boolean anySubtype = standsForAnySubtype(object.getObject());
                for (final JMethod target : this.targets(watch.hooks(), type.getJClass(), anySubtype)) {
                    this.callHook(watch, object, target);
                }
            }
        }
    }

    /** Adds the edge from the invoker's reflective call to one hook target of one object, with its flows. */
    private void callHook(final HookWatch watch, final CSObj object, final JMethod target) {
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final Context context = watch.site().getContext();
        final Context calleeContext = current.getContextSelector().selectContext(watch.site(), object, target);
        current.addVarPointsTo(calleeContext, target.getIR().getThis(), object);
        current.addCallEdge(new Edge<>(CallKind.OTHER, watch.site(), manager.getCSMethod(calleeContext, target)));
        this.hookEdges++;
        if (watch.hooks().passesStream()) {
            final Var parameter = target.getIR().getParam(0);
            current.addPFGEdge(
                    new PointerFlowEdge(
                            FlowKind.OTHER,
                            manager.getCSVar(context, watch.invoker().getIR().getParam(1)),
                            manager.getCSVar(calleeContext, parameter)),
                    parameter.getType());
        }
        final @Nullable Var result = watch.site().getCallSite().getLValue();
        if (watch.hooks().returnsResult() && result != null) {
            for (final Var returned : target.getIR().getReturnVars()) {
                current.addPFGEdge(new PointerFlowEdge(
                        FlowKind.RETURN, manager.getCSVar(calleeContext, returned), manager.getCSVar(context, result)));
            }
        }
    }

    /**
     * Registers the lambda casts, stores and loads of a reached method under its context and passes the objects already
     * there.
     */
    private void watchLambdaSites(final CSMethod csMethod) {
        final List<Stmt> sites = this.lambdaSites.get(csMethod.getMethod());
        if (sites == null) {
            return;
        }
        final long start = System.nanoTime();
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final Context context = csMethod.getContext();
        for (final Stmt site : sites) {
            if (site instanceof Cast cast) {
                final CSVar operand = manager.getCSVar(context, cast.getRValue().getValue());
                final CastWatch watch = new CastWatch(
                        manager.getCSVar(context, cast.getLValue()),
                        cast.getRValue().getCastType());
                this.castWatchCount++;
                this.watchOrKeep(new DormantCast(operand, watch, false));
            } else if (site instanceof LoadArray load) {
                final CastWatch watch = new CastWatch(
                        manager.getCSVar(context, load.getLValue()),
                        load.getLValue().getType());
                final CSVar array =
                        manager.getCSVar(context, load.getArrayAccess().getBase());
                this.watchOrKeep(new DormantCast(array, watch, true));
            } else if (site instanceof StoreArray store) {
                this.watchStore(
                        manager.getCSVar(context, store.getArrayAccess().getBase()),
                        manager.getCSVar(context, store.getRValue()));
            }
        }
        this.watchNewCasts();
        this.lambdaWatchNanos += System.nanoTime() - start;
    }

    /**
     * Watches the store of the value into the array (one variable for {@code a[i] = a}): stores the lambda objects the
     * value already has and those it receives from now on. Package-private for the test of the store watches.
     */
    void watchStore(final CSVar array, final CSVar value) {
        final StoreWatch watch = new StoreWatch(array, value);
        this.storeWatches.computeIfAbsent(array, key -> new ArrayList<>()).add(watch);
        if (!value.equals(array)) {
            this.storeWatches.computeIfAbsent(value, key -> new ArrayList<>()).add(watch);
        }
        this.storeWatchCount++;
        final Solver current = CallGraphDump.require(this.solver);
        this.storeLambdas(watch, value, current.getPointsToSetOf(value));
        // The solver gives a variable without a set an empty one, which the export tells apart from none: both
        // variables of a watched store have a set, also while the watch scans nothing.
        current.getPointsToSetOf(array);
    }

    /** Watches the cast or load, or keeps it until an interface that implements its type is seen. */
    private void watchOrKeep(final DormantCast cast) {
        if (Objects.requireNonNull(this.lambdaPasses, "set with the solver")
                .mayPass(cast.watch().type())) {
            this.watch(cast);
        } else {
            this.dormantCasts.add(cast);
        }
    }

    private void watch(final DormantCast cast) {
        if (cast.load()) {
            this.watchLoad(cast.operand(), cast.watch());
        } else {
            this.watchCast(cast.operand(), cast.watch());
        }
    }

    /** Watches the load: of each merged array its array variable has or receives, see {@link #loadLambdas}. */
    private void watchLoad(final CSVar array, final CastWatch watch) {
        this.loadWatches.computeIfAbsent(array, key -> new ArrayList<>()).add(watch);
        this.loadWatchCount++;
        this.loadLambdas(watch, CallGraphDump.require(this.solver).getPointsToSetOf(array));
    }

    /**
     * Passes the lambda objects in the elements of each merged array of the set to the loaded variable, if they pass its
     * type at run time: the analysis filters such a load by that type, as the one element slot holds the elements of
     * every array the object stands for ({@link MergedArrayObjs}). The elements of any other array are loaded
     * unfiltered. It is an edge, not a copy of the objects there now, as elements may be stored later.
     */
    private void loadLambdas(final CastWatch watch, final @Nullable PointsToSet arrays) {
        if (arrays == null) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        for (final CSObj array : arrays) {
            if (MergedArrayObjs.isMerged(array.getObject())) {
                current.addPFGEdge(
                        new PointerFlowEdge(
                                FlowKind.OTHER, current.getCSManager().getArrayIndex(array), watch.result()),
                        this.loadedLambdas.computeIfAbsent(watch.type(), this::loadedLambdas));
            }
        }
    }

    /** Keeps of a set the lambda objects that pass the type at run time and not in the analysis. */
    private Transfer loadedLambdas(final Type type) {
        final LambdaInterfaceCasts passes = Objects.requireNonNull(this.lambdaPasses, "set with the solver");
        return (edge, objects) -> {
            final PointsToSet passing = CallGraphDump.require(this.solver).makePointsToSet();
            for (final CSObj object : objects) {
                if (this.isPassingLambda(object) && passes.passes(object.getObject(), type)) {
                    passing.addObject(object);
                }
            }
            return passing;
        };
    }

    /** Watches the cast: passes the lambda objects its operand already has and those it receives from now on. */
    private void watchCast(final CSVar operand, final CastWatch watch) {
        this.castWatches.computeIfAbsent(operand, key -> new ArrayList<>()).add(watch);
        this.activeCastWatchCount++;
        this.passLambdas(watch, CallGraphDump.require(this.solver).getPointsToSetOf(operand));
    }

    /**
     * Watches each dormant cast whose type an interface seen since the last call implements. Called after each step
     * that may see one, outside the loops over the watches, since watching a cast passes objects and may see more.
     */
    private void watchNewCasts() {
        final LambdaInterfaceCasts passes = Objects.requireNonNull(this.lambdaPasses, "set with the solver");
        while (!passes.takeNewInterfaces().isEmpty()) {
            final List<DormantCast> woken = new ArrayList<>();
            final List<DormantCast> still = new ArrayList<>();
            for (final DormantCast dormant : this.dormantCasts) {
                if (passes.mayPass(dormant.watch().type())) {
                    woken.add(dormant);
                } else {
                    still.add(dormant);
                }
            }
            this.dormantCasts = still;
            for (final DormantCast dormant : woken) {
                this.watch(dormant);
            }
        }
    }

    /**
     * Stores each lambda object of the store's value into each array object of its array whose element type it
     * passes at run time ({@link LambdaInterfaceCasts}): the analysis's store filter drops it, the run time does not.
     * The changed side contributes its new objects, the other side all of its objects; when the array and the value
     * are one variable ({@code a[i] = a}), both sides take all of its objects, as a new object can be either.
     *
     * <p>Until the value has received a lambda object that may pass ({@link StoreWatch#lambdaSeen}), an event of the
     * array scans nothing and one of the value only its new objects: the value's events give each of its objects once,
     * so an event of the array need not look for one among all of the value's objects.
     */
    private void storeLambdas(final StoreWatch watch, final CSVar changed, final @Nullable PointsToSet objects) {
        final Solver current = CallGraphDump.require(this.solver);
        final boolean valueChanged = changed.equals(watch.value);
        if (!watch.lambdaSeen && !(valueChanged && this.holdsPassingLambda(objects))) {
            return;
        }
        watch.lambdaSeen = true;
        final boolean oneVariable = watch.value.equals(watch.array);
        final @Nullable PointsToSet lambdas =
                valueChanged && !oneVariable ? objects : current.getPointsToSetOf(watch.value);
        final @Nullable PointsToSet arrays =
                changed.equals(watch.array) && !oneVariable ? objects : current.getPointsToSetOf(watch.array);
        if (lambdas != null && arrays != null) {
            this.storePassingLambdas(lambdas, arrays);
        }
    }

    /** Stores each lambda object that may pass a store beyond its type into the array objects, in the sets' order. */
    private void storePassingLambdas(final PointsToSet lambdas, final PointsToSet arrays) {
        for (final CSObj lambda : lambdas) {
            if (this.isPassingLambda(lambda)) {
                this.storeLambda(lambda, arrays);
            }
        }
    }

    /** Whether the set holds a lambda object that may pass a store beyond its type ({@link #isPassingLambda}). */
    private boolean holdsPassingLambda(final @Nullable PointsToSet objects) {
        if (objects == null) {
            return false;
        }
        for (final CSObj object : objects) {
            if (this.isPassingLambda(object)) {
                return true;
            }
        }
        return false;
    }

    private boolean isPassingLambda(final CSObj object) {
        return LambdaAnalysis.isLambdaObj(object.getObject())
                && Objects.requireNonNull(this.lambdaPasses, "set with the solver")
                        .mayPassBeyondType(object.getObject());
    }

    /**
     * Stores the lambda object into each array object whose element type it passes at run time, in the order of the
     * set; each element type is decided once ({@link LambdaInterfaceCasts#passesOf}).
     */
    private void storeLambda(final CSObj lambda, final PointsToSet arrays) {
        final Solver current = CallGraphDump.require(this.solver);
        final LambdaInterfaceCasts.Passes passes =
                Objects.requireNonNull(this.lambdaPasses, "set with the solver").passesOf(lambda.getObject());
        for (final CSObj array : arrays) {
            if (array.getObject().getType() instanceof ArrayType arrayType && passes.test(arrayType.elementType())) {
                current.addPointsTo(current.getCSManager().getArrayIndex(array), lambda);
                this.lambdaStoreObjects++;
            }
        }
    }

    /**
     * Adds each lambda object of the set that passes the cast at run time to the cast's result: the cast filter drops
     * it, the run time does not.
     */
    private void passLambdas(final CastWatch watch, final @Nullable PointsToSet objects) {
        if (objects == null) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final LambdaInterfaceCasts passes = Objects.requireNonNull(this.lambdaPasses, "set with the solver");
        for (final CSObj object : objects) {
            if (LambdaAnalysis.isLambdaObj(object.getObject()) && passes.passes(object.getObject(), watch.type())) {
                current.addPointsTo(watch.result(), object);
                this.lambdaCastObjects++;
            }
        }
    }

    /** The one reflective {@code Method#invoke} call of the invoker, which the model hangs its hook edges on. */
    private static Invoke call(final JMethod invoker) {
        final List<Invoke> calls = invoker.getIR()
                .invokes(false)
                .filter(invoke -> invoke.getMethodRef()
                                .getDeclaringClass()
                                .getName()
                                .equals(HOOK_CLASS)
                        && invoke.getMethodRef().getSubsignature().toString().equals(HOOK_CALL))
                .toList();
        if (calls.size() != 1) {
            throw new IllegalStateException("the serialization hook model expects one call of " + HOOK_CLASS + "#"
                    + HOOK_CALL + " in " + invoker.getSignature() + ", found " + calls.size());
        }
        return calls.getFirst();
    }
}
