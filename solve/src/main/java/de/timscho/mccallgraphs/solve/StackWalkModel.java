package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.graph.callgraph.OtherEdge;
import pascal.taie.analysis.graph.flowgraph.FlowKind;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.heap.Descriptor;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.PointerFlowEdge;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.Var;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ArrayType;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.PrimitiveType;

/**
 * The stack walk of {@link StackWalker#walk}, part of {@link UpcallPlugin}. The walker's native method {@code
 * callStackWalk} enters its Java method {@code doStackWalk} on the same object, which applies the caller's function to
 * the stream of frames, and returns what that returns. So every reached call of the native has an edge to {@code
 * doStackWalk} on each receiver object, what it returns is the call's result, and what it throws leaves the call. All
 * its parameters are numbers. The Java code allocates the frames and their array itself; the virtual machine only fills
 * them in, so the frames and stack trace elements it fills point to a string, a class and a method type of unknown
 * value.
 *
 * <p>Not modelled: the locals, operands and monitors of {@code LiveStackFrame}, which no public option asks for.
 */
final class StackWalkModel {

    private static final String WALKER = "java.lang.StackStreamFactory$AbstractStackWalker";
    private static final String CLASS_FRAME = "java.lang.ClassFrameInfo";
    private static final String FRAME = "java.lang.StackFrameInfo";
    private static final String ELEMENT = "java.lang.StackTraceElement";

    /** The types of the values the virtual machine writes into a frame or a stack trace element. */
    private static final List<String> FILLED =
            List.of("java.lang.String", "java.lang.Class", "java.lang.invoke.MethodType");

    private static final Descriptor FILLED_BY_VM = () -> "VmFilledObj";

    private final Solver solver;
    private final @Nullable JMethod callStackWalk;
    private final @Nullable JMethod doStackWalk;

    /** The methods that return the class of a frame. */
    private final Set<JMethod> frameClass = new HashSet<>();

    /** Per native that fills an object: the parameter that holds it or its array, or -1 for the receiver. */
    private final Map<JMethod, Integer> filling = new HashMap<>();

    private final Map<CSVar, List<CSCallSite>> walkers = new HashMap<>();
    private final Set<CSVar> filled = new HashSet<>();

    /**
     * Finds the JDK's methods.
     *
     * @param solver the running solver
     * @throws IllegalStateException if the analysed JDK has the classes but not the methods the model expects
     */
    StackWalkModel(final Solver solver) {
        this.solver = solver;
        final ClassHierarchy hierarchy = solver.getHierarchy();
        final JClass walker = hierarchy.getClass(WALKER);
        if (walker == null) {
            // Nothing of the program names a stack walker.
            this.callStackWalk = null;
            this.doStackWalk = null;
        } else {
            this.callStackWalk = method(walker, "callStackWalk");
            this.doStackWalk = method(walker, "doStackWalk");
            if (!this.callStackWalk.isNative()
                    || !this.doStackWalk.getParamTypes().stream().allMatch(PrimitiveType.class::isInstance)) {
                throw new IllegalStateException("the stack walk model does not know this JDK's " + WALKER);
            }
        }
        for (final String frame : List.of(CLASS_FRAME, FRAME)) {
            final JClass type = hierarchy.getClass(frame);
            if (type != null) {
                this.frameClass.add(method(type, "declaringClass"));
            }
        }
        final JClass frame = hierarchy.getClass(FRAME);
        if (frame != null) {
            this.filling.put(method(frame, "expandStackFrameInfo"), -1);
        }
        final JClass element = hierarchy.getClass(ELEMENT);
        if (element != null) {
            this.filling.put(method(element, "initStackTraceElement"), 0);
            this.filling.put(method(element, "initStackTraceElements"), 0);
        }
    }

    private static JMethod method(final JClass type, final String name) {
        final List<JMethod> methods = type.getDeclaredMethods().stream()
                .filter(method -> method.getName().equals(name))
                .toList();
        if (methods.size() != 1) {
            throw new IllegalStateException("the stack walk model expects one method " + name + " of " + type.getName()
                    + ", the analysed JDK has " + methods.size());
        }
        return methods.getFirst();
    }

    void onNewContextMethod(final CSMethod csMethod) {
        final JMethod method = csMethod.getMethod();
        final CSManager manager = this.solver.getCSManager();
        if (this.frameClass.contains(method)) {
            for (final Var result : method.getIR().getReturnVars()) {
                this.solver.addVarPointsTo(csMethod.getContext(), result, this.value("java.lang.Class"));
            }
        }
        final Integer parameter = this.filling.get(method);
        if (parameter != null) {
            final CSVar holder = manager.getCSVar(
                    csMethod.getContext(),
                    parameter < 0 ? method.getIR().getThis() : method.getIR().getParam(parameter));
            if (this.filled.add(holder)) {
                this.fill(this.solver.getPointsToSetOf(holder));
            }
        }
    }

    void onNewCallEdge(final Edge<CSCallSite, CSMethod> edge) {
        if (this.callStackWalk == null || !edge.getCallee().getMethod().equals(this.callStackWalk)) {
            return;
        }
        final CSCallSite site = edge.getCallSite();
        if (!(site.getCallSite().getInvokeExp() instanceof InvokeInstanceExp call)) {
            throw new IllegalStateException("not a call on a stack walker: " + site);
        }
        final CSVar base = this.solver.getCSManager().getCSVar(site.getContext(), call.getBase());
        final List<CSCallSite> sites = this.walkers.computeIfAbsent(base, var -> new ArrayList<>());
        if (!sites.contains(site)) {
            sites.add(site);
            this.walk(site, this.solver.getPointsToSetOf(base));
        }
    }

    void onNewPointsToSet(final CSVar pointer, final PointsToSet objects) {
        final List<CSCallSite> sites = this.walkers.get(pointer);
        if (sites != null) {
            for (final CSCallSite site : List.copyOf(sites)) {
                this.walk(site, objects);
            }
        }
        if (this.filled.contains(pointer)) {
            this.fill(objects);
        }
    }

    private void walk(final CSCallSite site, final @Nullable PointsToSet objects) {
        final JMethod target = this.doStackWalk;
        if (objects == null || target == null) {
            return;
        }
        final CSManager manager = this.solver.getCSManager();
        final Var result = site.getCallSite().getLValue();
        for (final CSObj object : objects) {
            if (object.getObject().getType() instanceof ClassType type
                    && this.solver.getHierarchy().isSubclass(target.getDeclaringClass(), type.getJClass())) {
                final Context context = this.solver.getContextSelector().selectContext(site, object, target);
                this.solver.addVarPointsTo(context, target.getIR().getThis(), object);
                this.solver.addCallEdge(new WalkEdge(site, manager.getCSMethod(context, target)));
                if (result != null) {
                    for (final Var returned : target.getIR().getReturnVars()) {
                        this.solver.addPFGEdge(new PointerFlowEdge(
                                FlowKind.RETURN,
                                manager.getCSVar(context, returned),
                                manager.getCSVar(site.getContext(), result)));
                    }
                }
            }
        }
    }

    /** Points the fields the virtual machine writes of each object, or of each element of an array, to their values. */
    private void fill(final @Nullable PointsToSet objects) {
        if (objects == null) {
            return;
        }
        for (final CSObj object : objects) {
            if (object.getObject().getType() instanceof ArrayType) {
                this.fillFields(this.element(object));
            } else {
                this.fillFields(object);
            }
        }
    }

    /** Stores the one stack trace element that stands for those of any array in it, so that no later store is watched. */
    private CSObj element(final CSObj array) {
        final CSManager manager = this.solver.getCSManager();
        final CSObj element = manager.getCSObj(this.solver.getContextSelector().getEmptyContext(), this.value(ELEMENT));
        this.solver.addPointsTo(manager.getArrayIndex(array), element);
        return element;
    }

    private void fillFields(final CSObj object) {
        if (object.getObject().getType() instanceof ClassType type && this.isFilled(type.getJClass())) {
            for (JClass holder = type.getJClass(); holder != null; holder = holder.getSuperClass()) {
                for (final JField field : holder.getDeclaredFields()) {
                    if (!field.isStatic()) {
                        this.fillField(object, field);
                    }
                }
            }
        }
    }

    private boolean isFilled(final @Nullable JClass type) {
        final ClassHierarchy hierarchy = this.solver.getHierarchy();
        final JClass frame = hierarchy.getClass(FRAME);
        return type != null && (type.getName().equals(ELEMENT) || (frame != null && hierarchy.isSubclass(frame, type)));
    }

    /** A field of one of the filled types points to that type's value, one of type Object to each. */
    private void fillField(final CSObj object, final JField field) {
        for (final String type : FILLED) {
            final String declared = field.getType().getName();
            if (declared.equals(type) || declared.equals("java.lang.Object")) {
                this.solver.addPointsTo(this.solver.getCSManager().getInstanceField(object, field), this.value(type));
            }
        }
    }

    private Obj value(final String type) {
        final ClassType classType = this.solver.getTypeSystem().getClassType(type);
        return this.solver.getHeapModel().getMockObj(FILLED_BY_VM, type, classType);
    }

    /** The virtual machine's call of {@code doStackWalk}: what it throws leaves the native method. */
    private static final class WalkEdge extends OtherEdge<CSCallSite, CSMethod> {

        private WalkEdge(final CSCallSite site, final CSMethod callee) {
            super(site, callee);
        }

        @Override
        public boolean propagatesExceptions() {
            return true;
        }
    }
}
