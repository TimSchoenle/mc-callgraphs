package de.timscho.mccallgraphs.solve;

import java.io.ObjectInput;
import java.io.ObjectInputStream;
import java.util.HashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.reflection.UnresolvedReflection;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.TypeSystem;

/**
 * The reached calls whose result a serialization stream decides, marked as calls the analysis does not wholly know
 * ({@link UnresolvedReflection}) with option {@code serial-fills-created}. A stream names the classes of its objects by
 * data, so a run can make an object of any serializable class it can load, and the analysis has only those whose names it
 * found. {@code ObjectInputStream#resolveClass} and {@code #resolveProxyClass} are in the solver's own list already, as
 * the look-ups they are; the places that hand such an object on are not, and a reader who asks there would take their
 * objects for all. The mark says "at least these".
 *
 * <p>Marked are:
 * <ul>
 *   <li>each call of a method {@code read...} of {@code ObjectInput}, {@code ObjectInputStream} or a subclass that
 *       returns an {@code Object} (in the JDK's code and in any caller's), and of {@code GetField#get} for an object;</li>
 *   <li>the constructor call in {@code ObjectStreamClass#newInstance()}, which makes the object;</li>
 *   <li>the field reflector's store, whose object and value both come from the stream ({@link #add});</li>
 *   <li>each {@code Method#invoke} and {@code newInstance} whose body does not show the method or class it uses
 *       ({@link ReflectiveOrigins}). Without the option the wrongly filled fields brought nearly every class to such a
 *       call; with it the call has what the look-ups gave, and a look-up may have been answered only in part.</li>
 * </ul>
 */
final class StreamOpenCalls {

    private static final String OBJECT = Object.class.getName();
    private static final String GET_FIELD = ObjectInputStream.GetField.class.getName();
    private static final String CONSTRUCTOR = java.lang.reflect.Constructor.class.getName();

    private final Solver solver;
    private final TypeSystem types;
    private final @Nullable ClassType input;
    private final Set<Invoke> calls = new HashSet<>();
    private final Set<Invoke> actions = new HashSet<>();

    private int unshown;

    StreamOpenCalls(final Solver solver) {
        this.solver = solver;
        this.types = solver.getTypeSystem();
        this.input = this.types.getClassType(ObjectInput.class.getName());
    }

    /** Takes a reached call if a stream decides its result. */
    void reached(final Invoke call) {
        if (!call.isDynamic() && this.isDecidedByStream(call)) {
            this.calls.add(call);
        }
        if (ReflectiveOrigins.isAction(call)) {
            this.actions.add(call);
        }
    }

    /** Takes a reached call. */
    void add(final Invoke call) {
        this.calls.add(call);
    }

    private boolean isDecidedByStream(final Invoke call) {
        final String name = call.getMethodRef().getName();
        final JClass owner = call.getMethodRef().getDeclaringClass();
        if (name.startsWith("read")) {
            return call.getMethodRef().getReturnType().getName().equals(OBJECT)
                    && this.input != null
                    && this.types.isSubtype(this.input, owner.getType());
        }
        if (name.equals("get")) {
            return call.getMethodRef().getReturnType().getName().equals(OBJECT)
                    && owner.getName().equals(GET_FIELD);
        }
        return name.equals("newInstance")
                && owner.getName().equals(CONSTRUCTOR)
                && call.getContainer().getSignature().equals(DeserializationPlugin.NEW_INSTANCE);
    }

    /** Adds the calls to the solver's list, which its reflection model has stored when the analysis finishes. */
    void store() {
        final Set<Invoke> known = this.solver.getResult().getResult(UnresolvedReflection.KEY, Set.of());
        final Set<Invoke> all = new HashSet<>(known);
        all.addAll(this.calls);
        final Set<Invoke> lookups = Set.copyOf(all);
        for (final Invoke action : this.actions) {
            if (!ReflectiveOrigins.isShown(action, lookups) && all.add(action)) {
                this.unshown++;
            }
        }
        this.solver.getResult().storeResult(UnresolvedReflection.KEY, Set.copyOf(all));
    }

    /** What was marked, for the log; complete after {@link #store()}. */
    String summary() {
        return this.calls.size() + " calls marked whose result a stream decides, " + this.unshown + " of "
                + this.actions.size() + " reflective calls marked whose body does not show what they run";
    }
}
