package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import pascal.taie.analysis.pta.core.heap.Descriptor;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.PointerFlowEdge;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.classes.Subsignature;
import pascal.taie.language.type.ReferenceType;

/**
 * Opt-in analysis plugin of the objects Java deserialization creates by reflection, which the analysis cannot resolve:
 * {@code ObjectStreamClass#newInstance} calls a constructor the JDK's {@code ReflectionFactory} generates, and
 * {@code ObjectInputStream#readRecord} calls a record's canonical constructor through a method handle. Without the
 * plugin neither returns an object, so no {@code readObject}, {@code readObjectNoData}, {@code readExternal} or
 * {@code readResolve} hook gets a receiver from a stream and no field of a deserialized object is written.
 *
 * <p>When the analysis reaches {@code newInstance}, its return values point to one object of every class in
 * {@link DeserializableClasses#ordinary()}, and its call of {@code Constructor#newInstance} gets an edge to each
 * constructor the JDK runs on such an object, with the object as the receiver. When it reaches {@code readRecord}, its
 * return values point to one object of every record class in {@link DeserializableClasses#records()}, and its call of
 * {@code MethodHandle#invokeExact} gets an edge to each record's canonical constructor, with the object as the receiver
 * and every element of the stream's object value array ({@code invokeExact}'s second argument) passed to each
 * reference parameter its type admits. The objects are typed by their class, so they reach only where the stream code
 * dispatches on them or casts them; {@link VarHandlePlugin}'s model of the serialization field reflector writes the
 * stream's values into their serializable fields. The objects are created whatever stream the code reads: the classes a
 * stream names are resolved by name at run time, so no descriptor narrows them.
 *
 * <p>The hooks {@code ObjectStreamClass} calls on the objects through a reflective {@code Method#invoke}
 * ({@code readObject}, {@code readObjectNoData}, {@code readResolve}) are the default {@link SerializationHooksPlugin}'s
 * edges. {@code SerializedLambda#readResolve} calls its capturing class's {@code $deserializeLambda$} reflectively too;
 * its call gets an edge to every such method of the hierarchy. Each instantiated class is initialized, with its
 * superclasses, as the allocation does at run time.
 *
 * <p>The plugin is off in the module's profile ({@code profiles/client.properties}). It is switched on by naming
 * {@code de.timscho.mccallgraphs.solve.DeserializationPlugin} in the {@code plugins:[...]} option, before
 * {@code CallGraphDump}.
 */
public final class DeserializationPlugin implements Plugin {

    /** The method that instantiates a non-record class from a stream. */
    static final String NEW_INSTANCE = "<java.io.ObjectStreamClass: java.lang.Object newInstance()>";

    /** The method that instantiates a record class from a stream. */
    static final String READ_RECORD =
            "<java.io.ObjectInputStream: java.lang.Object readRecord(java.io.ObjectStreamClass)>";

    /** The hook of a serialized lambda, which calls its capturing class's {@code $deserializeLambda$} reflectively. */
    static final String LAMBDA_READ_RESOLVE = "<java.lang.invoke.SerializedLambda: java.lang.Object readResolve()>";

    /** The method javac generates in each class that captures a serializable lambda. */
    private static final Subsignature DESERIALIZE_LAMBDA =
            Subsignature.get("java.lang.Object $deserializeLambda$(java.lang.invoke.SerializedLambda)");

    private static final String CONSTRUCTOR_CALL = "newInstance";
    private static final String HANDLE_CALL = "invokeExact";
    private static final String HOOK_CALL = "invoke";
    private static final Descriptor DESERIALIZED = () -> "DeserializedObj";
    private static final System.Logger LOG = System.getLogger(DeserializationPlugin.class.getName());

    private @Nullable Solver solver;
    private @Nullable DeserializableClasses classes;

    /** The reference parameters of the record constructors called, by the object value array passed to them. */
    private final Map<CSVar, List<CSVar>> recordParameters = new HashMap<>();

    private int edges;
    private int lambdaEdges;

    /** Creates the plugin; the analysis instantiates it by name. */
    public DeserializationPlugin() {
        // The analysis sets the solver before any other call.
    }

    /**
     * Returns whether a mock object is one this plugin creates: an object of exactly its type, which is the class the
     * stream instantiates.
     *
     * @param object the mock object
     * @return whether it stands for an object deserialization creates
     */
    static boolean isDeserialized(final MockObj object) {
        return DESERIALIZED.equals(object.getDescriptor());
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
    }

    @Override
    public void onNewCSMethod(final CSMethod csMethod) {
        final String signature = csMethod.getMethod().getSignature();
        if (signature.equals(NEW_INSTANCE)) {
            this.instantiate(csMethod, this.classes().ordinary(), call(csMethod.getMethod(), CONSTRUCTOR_CALL), null);
        } else if (signature.equals(READ_RECORD)) {
            final Invoke site = call(csMethod.getMethod(), HANDLE_CALL);
            final CSVar values = CallGraphDump.require(this.solver)
                    .getCSManager()
                    .getCSVar(csMethod.getContext(), site.getInvokeExp().getArg(1));
            this.instantiate(csMethod, this.classes().records(), site, values);
        } else if (signature.equals(LAMBDA_READ_RESOLVE)) {
            this.deserializeLambdas(csMethod);
        }
    }

    @Override
    public void onNewPointsToSet(final CSVar csVar, final PointsToSet pts) {
        final List<CSVar> parameters = this.recordParameters.get(csVar);
        if (parameters != null) {
            this.passElements(pts, parameters);
        }
    }

    @Override
    public void onFinish() {
        final DeserializableClasses known = this.classes;
        LOG.log(
                System.Logger.Level.INFO,
                "deserialization: instantiated classes {0}, record classes {1}, constructor edges {2}, lambda edges {3}",
                known == null ? 0 : known.ordinary().size(),
                known == null ? 0 : known.records().size(),
                this.edges,
                this.lambdaEdges);
    }

    /**
     * Adds the edges from {@code SerializedLambda#readResolve}'s reflective call to every static
     * {@code $deserializeLambda$} of the hierarchy (the capturing class is a field value the analysis cannot resolve),
     * with the serialized lambda as the argument and the result as the call's.
     */
    private void deserializeLambdas(final CSMethod csMethod) {
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final Context context = csMethod.getContext();
        final JMethod method = csMethod.getMethod();
        final Invoke site = call(method, HOOK_CALL);
        final CSCallSite csSite = manager.getCSCallSite(context, site);
        final List<JMethod> targets = current.getHierarchy()
                .allClasses()
                .map(type -> type.getDeclaredMethod(DESERIALIZE_LAMBDA))
                .filter(target -> target != null && target.isStatic() && !target.isAbstract())
                .sorted(Comparator.comparing(JMethod::getSignature))
                .toList();
        for (final JMethod target : targets) {
            final Context calleeContext = current.getContextSelector().selectContext(csSite, target);
            current.addCallEdge(new Edge<>(CallKind.OTHER, csSite, manager.getCSMethod(calleeContext, target)));
            this.lambdaEdges++;
            current.addPFGEdge(new PointerFlowEdge(
                    FlowKind.OTHER,
                    manager.getCSVar(context, method.getIR().getThis()),
                    manager.getCSVar(calleeContext, target.getIR().getParam(0))));
            final @Nullable Var result = site.getLValue();
            if (result != null) {
                for (final Var returned : target.getIR().getReturnVars()) {
                    current.addPFGEdge(new PointerFlowEdge(
                            FlowKind.RETURN,
                            manager.getCSVar(calleeContext, returned),
                            manager.getCSVar(context, result)));
                }
            }
        }
    }

    private DeserializableClasses classes() {
        DeserializableClasses known = this.classes;
        if (known == null) {
            known = DeserializableClasses.of(CallGraphDump.require(this.solver).getHierarchy());
            this.classes = known;
        }
        return known;
    }

    /** The one call of the named method in the JDK method, which the model hangs its constructor edges on. */
    private static Invoke call(final JMethod method, final String name) {
        final List<Invoke> calls = method.getIR()
                .invokes(false)
                .filter(invoke -> invoke.getMethodRef().getName().equals(name))
                .toList();
        if (calls.size() != 1) {
            throw new IllegalStateException("the deserialization model expects one call of " + name + " in "
                    + method.getSignature() + ", found " + calls.size());
        }
        return calls.getFirst();
    }

    /**
     * Points the method's return values to one object of each class, and adds the edges from the site to the
     * constructors that run on it; for a record, also registers the constructors' reference parameters to receive the
     * elements of the object value array.
     */
    private void instantiate(
            final CSMethod csMethod,
            final List<DeserializableClasses.Instantiation> instantiations,
            final Invoke site,
            final @Nullable CSVar values) {
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final Context context = csMethod.getContext();
        final JMethod method = csMethod.getMethod();
        final CSCallSite csSite = manager.getCSCallSite(context, site);
        final List<CSVar> parameters = new ArrayList<>();
        for (final DeserializableClasses.Instantiation instantiation : instantiations) {
            // The serialization constructor allocates the class, which initializes it and its superclasses; the
            // constructor edge alone initializes only the constructor's declaring class.
            current.initializeClass(instantiation.type());
            final Obj object = current.getHeapModel()
                    .getMockObj(
                            DESERIALIZED,
                            instantiation.type(),
                            instantiation.type().getType(),
                            method);
            final CSObj csObj = manager.getCSObj(current.getContextSelector().getEmptyContext(), object);
            for (final Var result : method.getIR().getReturnVars()) {
                current.addVarPointsTo(context, result, csObj);
            }
            for (final JMethod constructor : instantiation.constructors()) {
                final Context calleeContext = current.getContextSelector().selectContext(csSite, csObj, constructor);
                current.addVarPointsTo(calleeContext, constructor.getIR().getThis(), csObj);
                current.addCallEdge(
                        new Edge<>(CallKind.OTHER, csSite, manager.getCSMethod(calleeContext, constructor)));
                this.edges++;
                for (final Var parameter : constructor.getIR().getParams()) {
                    if (parameter.getType() instanceof ReferenceType) {
                        parameters.add(manager.getCSVar(calleeContext, parameter));
                    }
                }
            }
        }
        if (values != null && !parameters.isEmpty()) {
            this.recordParameters
                    .computeIfAbsent(values, key -> new ArrayList<>())
                    .addAll(parameters);
            this.passElements(current.getPointsToSetOf(values), parameters);
        }
    }

    /** Adds the flow from the elements of each array object of the set to each parameter, filtered by its type. */
    private void passElements(final @Nullable PointsToSet arrays, final List<CSVar> parameters) {
        if (arrays == null) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        for (final CSObj array : arrays) {
            for (final CSVar parameter : parameters) {
                current.addPFGEdge(
                        new PointerFlowEdge(
                                FlowKind.OTHER, current.getCSManager().getArrayIndex(array), parameter),
                        parameter.getVar().getType());
            }
        }
    }
}
