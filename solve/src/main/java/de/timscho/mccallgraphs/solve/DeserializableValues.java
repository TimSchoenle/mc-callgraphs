package de.timscho.mccallgraphs.solve;

import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.flowgraph.FlowKind;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.cs.element.Pointer;
import pascal.taie.analysis.pta.core.cs.element.PointerDescriptor;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.PointerFlowEdge;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.core.solver.Transfer;
import pascal.taie.analysis.pta.plugin.invokedynamic.LambdaAnalysis;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.Var;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.TypeSystem;

/**
 * The values the serialization field reflector model of {@link VarHandlePlugin} stores into a field under option
 * {@code serial-stores-deserializable} ({@link CallGraphRun#SERIAL_STORES_DESERIALIZABLE_OPTION}): only objects that
 * {@code ObjectInputStream#readObject0} can return. Each stored variable of the reflector, per context, flows into a
 * kept pointer through a filter, and the kept pointer flows into the fields as the variable did before.
 *
 * <p>Why the filter keeps every value a real deserialization stores (JDK 25.0.5, {@code java.io}):
 * <ul>
 *   <li>The reflector's only store is {@code FieldReflector#setObjFieldValues(Object, Object[], boolean)}
 *       ({@code UNSAFE.putReference(obj, key, vals[offsets[i]])}). Its callers are {@code setObjFieldValues} and
 *       {@code checkObjectFieldValueTypes} of the reflector (the latter a dry run that stores nothing), called only by
 *       {@code ObjectStreamClass#setObjFieldValues} and {@code #checkObjFieldValueTypes}, which only
 *       {@code ObjectInputStream$FieldValues#defaultSetFieldValues} and {@code #defaultCheckFieldValues} call with
 *       the private array {@code objValues}. That array is created in the {@code FieldValues} constructor and its
 *       elements are written only there, each with {@code readObject0(Object.class, f.isUnshared())}. All of these
 *       are private or package-private members of a package {@code java.base} does not open, so code outside
 *       {@code java.base} cannot call them or write those arrays by core reflection or a method handle (the JDK's
 *       strong encapsulation, which the profile's {@code reflection-encapsulated-*} rules hold too; a JVM started with
 *       {@code --add-opens java.base/java.io} would break this).</li>
 *   <li>{@code readObject0} returns {@code null} ({@code TC_NULL}); a back reference ({@code TC_REFERENCE}:
 *       {@code readHandle}, an entry of the handle table, which holds only the objects the cases below assigned, and
 *       never the private {@code unsharedMarker}, which it refuses); a {@code Class} ({@code readClass}); an
 *       {@code ObjectStreamClass} ({@code readClassDesc}); and, each through {@code checkResolve}, a {@code String}
 *       ({@code readString}), an array ({@code readArray}: {@code Array.newInstance} of any component type), an
 *       enum constant ({@code readEnum}: {@code Enum.valueOf}) or an ordinary object ({@code readOrdinaryObject}).
 *       {@code TC_EXCEPTION} and the block data and reset codes return no object.</li>
 *   <li>{@code readOrdinaryObject} refuses {@code String}, {@code Class} and {@code ObjectStreamClass} descriptors
 *       and creates the object with {@code desc.newInstance()}, which needs the constructor the descriptor sets only
 *       for a class that is {@code Serializable} (its serialization constructor, which allocates that class) or
 *       {@code Externalizable} (its public no-argument constructor), or with the canonical constructor of a record
 *       ({@code readRecord}), set only for a serializable record. It returns that object or the result of the
 *       class's {@code readResolve} ({@code ObjectStreamClass#invokeReadResolve}), which may be of any class.</li>
 *   <li>{@code checkResolve} returns its argument, or the result of {@code resolveObject}, which
 *       {@code ObjectInputStream} itself answers with its argument; a subclass that overrides it may return any
 *       object.</li>
 * </ul>
 * So every stored value is null, an array, an instance of a class that is {@code Serializable} (which
 * {@code Externalizable}, {@code String}, {@code Class}, {@code ObjectStreamClass}, every enum, record and proxy class
 * are), a result of {@code invokeReadResolve} or a result of a subclass's {@code resolveObject}. The filter keeps an
 * object of the analysis when:
 * <ul>
 *   <li>it is an array, or its class is a subtype of {@code Serializable} or may be one through a supertype the
 *       analysis does not know, or {@code Serializable} itself is unknown (as {@link VarHandlePlugin} counts a class
 *       serializable for the fields it moves);</li>
 *   <li>its class is an interface, an abstract class, or not final while the object stands for any subtype of it
 *       ({@link SerializationHooksPlugin#standsForAnySubtype}): such an object may stand for a serializable class;</li>
 *   <li>or a return variable of {@code ObjectStreamClass#invokeReadResolve(Object)}, or of a {@code resolveObject(Object)}
 *       declared by a proper subclass of {@code ObjectInputStream}, holds it in some context ({@link #resolved}),
 *       whichever comes first: an object such a variable receives after it passed the filter's edge is added to the
 *       kept pointers of the variables that hold it.</li>
 * </ul>
 * A lambda object of the analysis ({@link LambdaAnalysis#isLambdaObj}) passes only by the last rule. Its class is a
 * hidden class the lambda metafactory defines, which a stream cannot name ({@code resolveClass} looks the name up with
 * {@code Class.forName}, which never finds a hidden class), so {@code readOrdinaryObject} never creates one; a lambda
 * comes back from a stream only as the result of {@code SerializedLambda#readResolve}. The filter therefore rests on
 * the analysis modelling the results of the reached {@code readResolve} and {@code resolveObject} methods (the
 * readResolve hooks: {@link SerializationHooksPlugin}), as every other reader of a deserialized object does.
 *
 * <p>The objects that {@code ObjectStreamClass#newInstance} creates in the analysis are typed by the class the
 * reflective model allocates; the filter reads that type as {@link VarHandlePlugin} reads the type of the object whose
 * fields it moves.
 */
final class DeserializableValues {

    /** The descriptor of the pointer that holds the kept values of one stored variable in one context. */
    private static final PointerDescriptor KEPT = () -> "SerialKeptValues";

    private static final String READ_RESOLVE_INVOKER =
            "<" + ObjectStreamClass.class.getName() + ": java.lang.Object invokeReadResolve(java.lang.Object)>";
    private static final String RESOLVE_OBJECT = "java.lang.Object resolveObject(java.lang.Object)";

    private final Solver solver;
    private final TypeSystem types;
    private final @Nullable ClassType serializable;
    private final @Nullable ClassType inputStream;
    private final Transfer filter;

    /** Per class, whether its own type (not standing for a subtype) admits it ({@link #classAdmits}). */
    private final Map<JClass, Boolean> admitted = new HashMap<>();

    /** The return variables of the reached {@code readResolve} invoker and {@code resolveObject} overrides. */
    private final Set<Var> resolveReturns = new HashSet<>();

    /** The objects those variables hold, in any context. */
    private final Set<CSObj> resolved = new HashSet<>();

    /** The kept pointer of each stored variable in a context. */
    private final Map<CSVar, Pointer> kept = new HashMap<>();

    /** The stored variables with their kept pointers, in the order they were made. */
    private final List<Holder> holders = new ArrayList<>();

    /** A stored variable in its context and its kept pointer. */
    private record Holder(CSVar source, Pointer kept) {}

    /**
     * Creates the filter of one analysis.
     *
     * @param solver the analysis's solver
     */
    DeserializableValues(final Solver solver) {
        this.solver = solver;
        this.types = solver.getTypeSystem();
        this.serializable = this.types.getClassType(Serializable.class.getName());
        this.inputStream = this.types.getClassType(ObjectInputStream.class.getName());
        this.filter = (edge, objects) -> {
            final PointsToSet passing = this.solver.makePointsToSet();
            for (final CSObj object : objects) {
                if (this.keeps(object)) {
                    passing.addObject(object);
                }
            }
            return passing;
        };
    }

    /**
     * The pointer through which a stored variable of the reflector flows into fields: made with its filtered edge from
     * the variable on first use.
     *
     * @param manager the analysis's element manager
     * @param source the stored variable in its context
     * @return its kept pointer
     */
    Pointer keptOf(final CSManager manager, final CSVar source) {
        final Pointer existing = this.kept.get(source);
        if (existing != null) {
            return existing;
        }
        final Pointer made = manager.getMockPointer(KEPT, source, this.types.getClassType(Object.class.getName()));
        this.kept.put(source, made);
        this.holders.add(new Holder(source, made));
        this.solver.addPFGEdge(new PointerFlowEdge(FlowKind.OTHER, source, made), this.filter);
        return made;
    }

    /**
     * Watches the return variables of a newly reached method when it is the {@code readResolve} invoker or a
     * {@code resolveObject} override of a proper subclass of {@code ObjectInputStream}.
     *
     * @param method the reached method
     */
    void reached(final JMethod method) {
        if (this.isResolveSource(method)) {
            this.resolveReturns.addAll(method.getIR().getReturnVars());
        }
    }

    /**
     * Takes new objects of a variable: those of a watched return variable become resolved, and each that the filter
     * did not pass by its class is added to the kept pointers of the stored variables that already hold it.
     *
     * @param variable the variable in its context
     * @param objects its new objects
     */
    void newObjects(final CSVar variable, final PointsToSet objects) {
        if (!this.resolveReturns.contains(variable.getVar())) {
            return;
        }
        for (final CSObj object : objects) {
            if (this.resolved.add(object) && !this.keepsByClass(object.getObject())) {
                this.addToHolders(object);
            }
        }
    }

    /** Whether a method's results are results of a {@code readResolve} or of a subclass's {@code resolveObject}. */
    private boolean isResolveSource(final JMethod method) {
        if (method.getSignature().equals(READ_RESOLVE_INVOKER)) {
            return true;
        }
        final JClass declaring = method.getDeclaringClass();
        return this.inputStream != null
                && !method.isStatic()
                && method.getSubsignature().toString().equals(RESOLVE_OBJECT)
                && !declaring.getType().equals(this.inputStream)
                && this.types.isSubtype(this.inputStream, declaring.getType());
    }

    /** Whether the filter passes an object: by its class, or as a resolved result. */
    private boolean keeps(final CSObj object) {
        return this.keepsByClass(object.getObject()) || this.resolved.contains(object);
    }

    /** Whether the filter passes an object by its class alone (lambda objects never). */
    private boolean keepsByClass(final Obj object) {
        if (LambdaAnalysis.isLambdaObj(object)) {
            return false;
        }
        if (!(object.getType() instanceof ClassType type) || type.getJClass() == null) {
            // An array (deserialization creates arrays of any component type), or no class to decide by: kept.
            return true;
        }
        final JClass declared = type.getJClass();
        if (this.admitted.computeIfAbsent(declared, this::classAdmits)) {
            return true;
        }
        return SerializationHooksPlugin.standsForAnySubtype(object) && !declared.isFinal();
    }

    /**
     * Whether an object of a class passes: the class is serializable, may be through an unknown supertype, or stands
     * for its subclasses (an interface or an abstract class).
     */
    private boolean classAdmits(final JClass type) {
        return this.serializable == null
                || this.types.isSubtype(this.serializable, type.getType())
                || VarHandlePlugin.hasUnknownSupertype(type, new HashSet<>())
                || type.isInterface()
                || type.isAbstract();
    }

    /** Adds a newly resolved object to the kept pointer of each stored variable that holds it. */
    private void addToHolders(final CSObj object) {
        // By index: the solver may make further kept pointers while this runs.
        for (int index = 0; index < this.holders.size(); index++) {
            final Holder holder = this.holders.get(index);
            final @Nullable PointsToSet held = this.solver.getPointsToSetOf(holder.source());
            if (held != null && held.contains(object)) {
                this.solver.addPointsTo(holder.kept(), object);
            }
        }
    }

    /** The number of kept pointers made. */
    int keptPointers() {
        return this.holders.size();
    }

    /** The number of resolved objects seen. */
    int resolvedObjects() {
        return this.resolved.size();
    }
}
