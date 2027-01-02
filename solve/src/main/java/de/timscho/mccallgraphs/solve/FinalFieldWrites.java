package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.cs.element.InstanceField;
import pascal.taie.analysis.pta.core.cs.element.Pointer;
import pascal.taie.analysis.pta.core.heap.ConstantObj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.reflection.MemberObjs;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.StringLiteral;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;

/**
 * The writes the analysis sees into the final instance fields a precision rule rests on: {@link UpcallPlugin} narrows
 * the objects bound to a handle read from such a field ({@link ForeignUpcalls.Leading}) because the class files write
 * the field once, with a downcall handle. Bytecode is not the only writer of a final instance field: {@code Field#set}
 * after {@code setAccessible(true)}, a setter or {@code VarHandle} of a trusted lookup, and {@code Unsafe} write one
 * too. So the narrowing holds only while the analysis sees no such write that may target the field, and ends for good
 * (the plugin then dispatches what it left out) when one appears.
 *
 * <p>The writes are reported by the models that make them: {@link VarHandlePlugin} for every store it adds into a field
 * of an object (an {@code Unsafe} access by a named field offset, a coarse one of unknown offset into each reference
 * field of the object, a {@code VarHandle} access, the serialization reflector), and {@link UpcallPlugin} for each
 * reached call of a reflective writer ({@link #FIELD_WRITERS}, {@link #NAMED_WRITERS}). A write the analysis does not
 * see at all is outside the guard, as it is outside every other fact: a write by native or JNI code, and a
 * {@code Field#set} (or another writer) reached by a {@code MethodHandle} invocation, which the analysis does not
 * model. These are the analysis's existing model limits.
 *
 * <p>One instance per analysis, shared through the result holder of the solver ({@link #of}).
 */
final class FinalFieldWrites {

    /**
     * The writers that take a {@code Field} object, by signature, with the index of the argument that holds it ({@code
     * -1}: the receiver). {@code Field#set} writes a final instance field once {@code setAccessible(true)} succeeded,
     * and so does a handle of {@code unreflectSetter} (JDK 25 {@code MethodHandles.Lookup#unreflectField}: refused only
     * for a trusted final field, else returned for an accessible field or by a trusted lookup); a {@code VarHandle} of
     * {@code unreflectVarHandle} writes one when the lookup is trusted ({@code getFieldVarHandleCommon}: {@code
     * allowedModes == TRUSTED && !isTrustedFinalField()}).
     */
    static final List<Writer> FIELD_WRITERS = List.of(
            new Writer("<java.lang.reflect.Field: void set(java.lang.Object,java.lang.Object)>", -1),
            new Writer(
                    "<java.lang.invoke.MethodHandles$Lookup: java.lang.invoke.MethodHandle"
                            + " unreflectSetter(java.lang.reflect.Field)>",
                    0),
            new Writer(
                    "<java.lang.invoke.MethodHandles$Lookup: java.lang.invoke.VarHandle"
                            + " unreflectVarHandle(java.lang.reflect.Field)>",
                    0));

    /**
     * The writers that name a field by its class and name, with the index of the name argument. A trusted lookup skips
     * the access check that refuses a setter of a final field (JDK 25 {@code MethodHandles.Lookup#checkAccess}: {@code
     * if (allowedModes == TRUSTED) return;} before "unexpected set of a final field"), and its {@code VarHandle} of a
     * final field that is not trusted writes it.
     */
    static final List<Writer> NAMED_WRITERS = List.of(
            new Writer(
                    "<java.lang.invoke.MethodHandles$Lookup: java.lang.invoke.MethodHandle"
                            + " findSetter(java.lang.Class,java.lang.String,java.lang.Class)>",
                    1),
            new Writer(
                    "<java.lang.invoke.MethodHandles$Lookup: java.lang.invoke.VarHandle"
                            + " findVarHandle(java.lang.Class,java.lang.String,java.lang.Class)>",
                    1));

    private static final String KEY = FinalFieldWrites.class.getName();

    private static final Map<String, Writer> FIELD_BY_SIGNATURE = bySignature(FIELD_WRITERS);
    private static final Map<String, Writer> NAMED_BY_SIGNATURE = bySignature(NAMED_WRITERS);

    private final Solver solver;
    private final Set<JField> guarded = new HashSet<>();
    private final Set<JField> written = new HashSet<>();
    private final List<Consumer<JField>> listeners = new ArrayList<>();

    /** The variables that hold the {@code Field} objects of a reached writer call, with that call. */
    private final Map<CSVar, Invoke> fieldArguments = new HashMap<>();

    /** The variables that hold the field names of a reached writer call that names the field by a variable. */
    private final Set<CSVar> nameArguments = new HashSet<>();

    private FinalFieldWrites(final Solver solver) {
        this.solver = solver;
    }

    /**
     * A reflective writer method.
     *
     * @param signature the method's signature as the analysis prints it
     * @param argument the index of the argument that names the field, {@code -1} for the receiver
     */
    record Writer(String signature, int argument) {}

    /** The instance of an analysis; the first plugin that asks creates it. Asked at the start, not before. */
    static FinalFieldWrites of(final Solver solver) {
        return solver.getResult().getResult(KEY, () -> new FinalFieldWrites(solver));
    }

    private static Map<String, Writer> bySignature(final List<Writer> writers) {
        final Map<String, Writer> map = new HashMap<>();
        writers.forEach(writer -> map.put(writer.signature(), writer));
        return Map.copyOf(map);
    }

    /**
     * Follows a new call edge into a reflective writer. A call of the writer itself gives the variable of its field
     * argument, whose objects are followed from now on ({@link #onNewPointsToSet}), or the name it passes: a constant,
     * or a variable whose objects are followed from now on; any other edge into a writer (a reflective call, a method
     * reference) passes arguments the call site does not show, so it may write any field.
     */
    void onNewCallEdge(final Edge<CSCallSite, CSMethod> edge) {
        if (this.guarded.isEmpty()) {
            return;
        }
        final JMethod callee = edge.getCallee().getMethod();
        final Writer field = FIELD_BY_SIGNATURE.get(callee.getSignature());
        final Writer named = field == null ? NAMED_BY_SIGNATURE.get(callee.getSignature()) : null;
        if (field == null && named == null) {
            return;
        }
        final Invoke site = edge.getCallSite().getCallSite();
        if (!passesItsOwnArguments(edge, site, callee)) {
            this.writtenAny();
        } else if (field != null) {
            this.fieldWriter(edge.getCallSite().getContext(), site, field);
        } else {
            this.namedWriter(edge.getCallSite().getContext(), site, Objects.requireNonNull(named));
        }
    }

    /** Whether the call site of an edge is a plain call of the writer, so that its arguments are the writer's. */
    private static boolean passesItsOwnArguments(
            final Edge<CSCallSite, CSMethod> edge, final Invoke site, final JMethod callee) {
        return edge.getKind() != CallKind.OTHER
                && !site.isDynamic()
                && site.getMethodRef().getSubsignature().equals(callee.getSubsignature());
    }

    /** Follows the {@code Field} objects of a call of a writer that takes one. */
    private void fieldWriter(final Context context, final Invoke site, final Writer writer) {
        final CSVar argument = this.solver.getCSManager().getCSVar(context, argument(site, writer));
        if (this.fieldArguments.putIfAbsent(argument, site) == null) {
            this.fieldObjects(argument, site, this.solver.getPointsToSetOf(argument));
        }
    }

    /** Reports the constant name of a call of a writer that names the field, or follows the objects of the name. */
    private void namedWriter(final Context context, final Invoke site, final Writer writer) {
        final Var name = argument(site, writer);
        if (name.isConst() && name.getConstValue() instanceof StringLiteral literal) {
            this.written(literal.getString());
            return;
        }
        final CSVar argument = this.solver.getCSManager().getCSVar(context, name);
        if (this.nameArguments.add(argument)) {
            this.names(this.solver.getPointsToSetOf(argument));
        }
    }

    /** Follows the new objects of a variable that holds the {@code Field} objects or the names of a writer call. */
    void onNewPointsToSet(final CSVar pointer, final PointsToSet objects) {
        final Invoke site = this.fieldArguments.get(pointer);
        if (site != null) {
            this.fieldObjects(pointer, site, objects);
        }
        if (this.nameArguments.contains(pointer)) {
            this.names(objects);
        }
    }

    /**
     * Reports the fields new name objects of a writer call may name: a string constant names the fields of its text;
     * any other object (a string built at run time, a mock) is a name the analysis does not know, so any field.
     */
    private void names(final PointsToSet objects) {
        for (final CSObj object : objects) {
            if (object.getObject() instanceof ConstantObj constant
                    && constant.getAllocation() instanceof StringLiteral literal) {
                this.written(literal.getString());
            } else {
                this.writtenAny();
            }
        }
    }

    /**
     * Reports the fields new {@code Field} objects of a writer call stand for ({@link MemberObjs}), a later member of a
     * placeholder when it comes; an object that stands for no member is a field the analysis does not know, so any.
     */
    private void fieldObjects(final CSVar argument, final Invoke site, final PointsToSet objects) {
        for (final CSObj object : objects) {
            if (!MemberObjs.isMemberObj(object)) {
                this.writtenAny();
                continue;
            }
            MemberObjs.forEachMember(argument.getContext(), site, object, member -> {
                if (member instanceof JField field) {
                    this.written(field);
                }
            });
        }
    }

    private static Var argument(final Invoke site, final Writer writer) {
        return writer.argument() < 0
                ? ((InvokeInstanceExp) site.getInvokeExp()).getBase()
                : site.getInvokeExp().getArg(writer.argument());
    }

    /** Marks a field as one a narrowing rests on: a write into it is reported from now on. */
    void guard(final JField field) {
        this.guarded.add(field);
    }

    /** Adds a listener that gets each guarded field once, when the analysis first sees a write that may target it. */
    void onWritten(final Consumer<JField> listener) {
        this.listeners.add(listener);
    }

    /** Whether a narrowing that rests on a field still holds: the analysis has seen no write that may target it. */
    boolean holds(final JField field) {
        return !this.written.contains(field);
    }

    /** Reports a store the analysis adds into a pointer; only an instance field matters. */
    void stored(final Pointer target) {
        if (!this.guarded.isEmpty() && target instanceof InstanceField field) {
            this.written(field.getField());
        }
    }

    /** Reports a write that may target a field. */
    void written(final JField field) {
        if (this.guarded.contains(field) && this.written.add(field)) {
            for (final Consumer<JField> listener : List.copyOf(this.listeners)) {
                listener.accept(field);
            }
        }
    }

    /** Reports a write that may target a field of a name. */
    void written(final String name) {
        for (final JField field : List.copyOf(this.guarded)) {
            if (field.getName().equals(name)) {
                this.written(field);
            }
        }
    }

    /** Reports a write that may target any field. */
    void writtenAny() {
        for (final JField field : List.copyOf(this.guarded)) {
            this.written(field);
        }
    }

    /** Whether no narrowing rests on a field, so that no write needs to be followed. */
    boolean isEmpty() {
        return this.guarded.isEmpty();
    }
}
