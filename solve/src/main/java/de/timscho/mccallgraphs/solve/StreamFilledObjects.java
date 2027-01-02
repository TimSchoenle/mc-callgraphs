package de.timscho.mccallgraphs.solve;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.InvokeSpecial;
import pascal.taie.ir.exp.LValue;
import pascal.taie.ir.exp.NullLiteral;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.AssignLiteral;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.JumpStmt;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreField;
import pascal.taie.ir.stmt.SwitchStmt;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;

/**
 * The variables of the analysed JDK's own code that make the objects a serialization stream fills field by field:
 * option {@code serial-fills-created} ({@link CallGraphRun#SERIAL_FILLS_CREATED_OPTION}) of {@link VarHandlePlugin}'s
 * serialization field reflector model. The reflector's store takes its object from a parameter; this class follows that
 * parameter back through the bodies of package {@code java.io} to where the object comes from. The model then writes only
 * into objects one of the found variables holds.
 *
 * <p>In the bodies of JDK 21 and 25 the way back ends in {@code ObjectStreamClass#newInstance()}:
 * {@code readOrdinaryObject} hands its result (or null) to {@code readSerialData}, which hands it to
 * {@code FieldValues#defaultSetFieldValues} directly, or keeps it in a new {@code SerialCallbackContext} that
 * {@code defaultReadObject} takes it from. JDK 25 has a second way:
 * {@code ObjectStreamReflection#defaultReadObject}, which {@code ReflectionFactory} hands out as a method handle, fills
 * any object its caller names: it is made for libraries that bring their own stream and allocate the object themselves.
 * No call of it is written in {@code java.io}, so its parameter is itself a found variable, with every object it holds.
 *
 * <p>Nothing is assumed about these bodies. Each step below is taken only when the code has its shape; where a value
 * comes from anything else, the variable that holds it is itself a found variable, and with it every object the analysis
 * lets it hold. A changed JDK can therefore make the result wider, never lose an object:
 * <ul>
 *   <li>a copy, a cast and null are followed; of several definitions only those that reach the use count;</li>
 *   <li>a parameter is followed to every call of its method in {@code java.io}, if only that package can call the method
 *       (it or its class is private or package-private); one no call is found for is a found variable;</li>
 *   <li>a result of {@code ObjectStreamClass#newInstance()} makes that method's return variables found variables;</li>
 *   <li>a result of {@code SerialCallbackContext#getObj()} on the stream's own {@code curContext} is followed to the
 *       constructor calls of the contexts that {@code java.io} stores in that field ({@link #contextObjects}).</li>
 * </ul>
 * This rests on what {@link DeserializableValues} rests on: {@code java.base} does not open {@code java.io}, so no code
 * outside the package calls its private and package-private members or writes its private fields.
 */
final class StreamFilledObjects {

    private static final String PACKAGE = "java.io";
    private static final String DESCRIPTOR = PACKAGE + ".ObjectStreamClass";
    private static final String CONTEXT = PACKAGE + ".SerialCallbackContext";
    private static final String STREAM = PACKAGE + ".ObjectInputStream";

    /** Every statement of the package's bodies that calls a method, by the method's name. */
    private final Map<String, List<Invoke>> calls = new HashMap<>();

    /** Every statement of the package's bodies that stores into a field, by the field. */
    private final Map<JField, List<StoreField>> stores = new HashMap<>();

    private final ClassHierarchy hierarchy;
    private final Set<Var> found = new LinkedHashSet<>();
    private final Set<Use> followed = new HashSet<>();

    /** A variable as a statement of its method uses it. */
    private record Use(Var variable, Stmt at) {}

    private StreamFilledObjects(final ClassHierarchy hierarchy) {
        this.hierarchy = hierarchy;
        hierarchy
                .allClasses()
                .filter(type -> packageOf(type.getName()).equals(PACKAGE))
                .flatMap(type -> type.getDeclaredMethods().stream())
                .filter(method -> !method.isAbstract() && !method.isNative())
                .forEach(this::index);
    }

    /**
     * The variables that make the objects a store of the reflector fills.
     *
     * @param hierarchy the analysed world's classes
     * @param object the object argument of the store
     * @param store the store
     * @return the variables: every object the store fills in a run is one of them held
     */
    static Set<Var> sources(final ClassHierarchy hierarchy, final Var object, final Invoke store) {
        final StreamFilledObjects reading = new StreamFilledObjects(hierarchy);
        reading.follow(object, store);
        return Set.copyOf(reading.found);
    }

    private void index(final JMethod method) {
        for (final Stmt stmt : method.getIR().getStmts()) {
            if (stmt instanceof Invoke call && !call.isDynamic()) {
                this.calls
                        .computeIfAbsent(call.getMethodRef().getName(), key -> new ArrayList<>())
                        .add(call);
            } else if (stmt instanceof StoreField store) {
                final JField field = store.getFieldRef().resolveNullable();
                if (field != null) {
                    this.stores.computeIfAbsent(field, key -> new ArrayList<>()).add(store);
                }
            }
        }
    }

    /** Follows the value a variable has at a statement back to the variables it comes from. */
    private void follow(final Var variable, final Stmt at) {
        if (isNull(variable) || !this.followed.add(new Use(variable, at))) {
            return;
        }
        final IR ir = variable.getMethod().getIR();
        final List<Stmt> reaching = reaching(ir, variable, at);
        final boolean entered = reaches(ir, 0, variable, at.getIndex());
        if (entered && !ir.isParam(variable)) {
            // A receiver, or a variable the reading below does not explain on some path.
            this.found.add(variable);
        } else if (entered) {
            this.followParameter(ir, variable);
        }
        for (final Stmt definition : reaching) {
            this.followDefinition(variable, definition);
        }
    }

    private void followDefinition(final Var variable, final Stmt definition) {
        if (definition instanceof Copy copy) {
            this.follow(copy.getRValue(), definition);
        } else if (definition instanceof Cast cast) {
            this.follow(cast.getRValue().getValue(), definition);
        } else if (definition instanceof AssignLiteral literal && literal.getRValue() instanceof NullLiteral) {
            return;
        } else if (definition instanceof Invoke call && this.followResult(call)) {
            return;
        } else {
            this.found.add(variable);
        }
    }

    /** Follows a call's result, if it is one of the two methods this class knows; returns whether it did. */
    private boolean followResult(final Invoke call) {
        final JMethod callee = call.isDynamic() ? null : call.getMethodRef().resolveNullable();
        if (callee == null) {
            return false;
        }
        final String owner = callee.getDeclaringClass().getName();
        if (owner.equals(DESCRIPTOR) && callee.getName().equals("newInstance") && callee.getParamCount() == 0) {
            // Overridden by no one: the class's constructors are not visible outside the package.
            this.found.addAll(callee.getIR().getReturnVars());
            return true;
        }
        if (!owner.equals(CONTEXT) || !callee.getName().equals("getObj")) {
            return false;
        }
        final List<Invoke> made = this.contextObjects(call, callee);
        if (made == null) {
            return false;
        }
        for (final Invoke constructor : made) {
            this.follow(constructor.getInvokeExp().getArg(0), constructor);
        }
        return true;
    }

    /**
     * The constructor calls whose first argument {@code getObj()} may return at a call of it, or null when the code has
     * another shape than this: the context is loaded from the stream's {@code curContext}; what the package stores there
     * is null, the field's own earlier value, or a new context; and a context's object is stored only by its constructor,
     * from the first parameter, and returned by {@code getObj()} unchanged.
     */
    private @Nullable List<Invoke> contextObjects(final Invoke call, final JMethod getObj) {
        final JField object = this.returnedField(getObj);
        if (object == null || !this.isStoredByConstructorOnly(object)) {
            return null;
        }
        final Var context = ((InvokeInstanceExp) call.getInvokeExp()).getBase();
        final JField current = loadedField(context, call);
        if (current == null
                || !current.isPrivate()
                || !current.getDeclaringClass().getName().equals(STREAM)) {
            return null;
        }
        final List<Invoke> made = new ArrayList<>();
        for (final StoreField store : this.stores.getOrDefault(current, List.of())) {
            if (isNull(store.getRValue())) {
                continue;
            }
            final List<Invoke> stored = constructorsStored(store, current);
            if (stored == null) {
                return null;
            }
            made.addAll(stored);
        }
        return made;
    }

    /** The constructor calls of the new objects a store puts into the field, or null if it may store anything else but null and the field's own earlier value. */
    private static @Nullable List<Invoke> constructorsStored(final StoreField store, final JField current) {
        final Var stored = store.getRValue();
        final IR ir = stored.getMethod().getIR();
        if (reaches(ir, 0, stored, store.getIndex())) {
            return null;
        }
        final List<Invoke> made = new ArrayList<>();
        for (final Stmt definition : reaching(ir, stored, store)) {
            if (definition instanceof AssignLiteral literal && literal.getRValue() instanceof NullLiteral) {
                continue;
            }
            if (definition instanceof LoadField load
                    && current.equals(load.getFieldRef().resolveNullable())) {
                continue;
            }
            final Invoke constructor = definition instanceof New ? constructorOf(ir, stored, definition) : null;
            if (constructor == null) {
                return null;
            }
            made.add(constructor);
        }
        return made;
    }

    /** The field of the receiver a method returns on every path, or null. */
    private @Nullable JField returnedField(final JMethod method) {
        final IR ir = method.getIR();
        final Set<JField> fields = new HashSet<>();
        for (final Stmt stmt : ir.getStmts()) {
            for (final Var returned : ir.getReturnVars()) {
                if (defines(stmt, returned)) {
                    final JField field = stmt instanceof LoadField load && !load.isStatic()
                            ? load.getFieldRef().resolveNullable()
                            : null;
                    if (field == null) {
                        return null;
                    }
                    fields.add(field);
                }
            }
        }
        return fields.size() == 1 ? fields.iterator().next() : null;
    }

    /** Whether a private field is stored only by constructors of its class, each time from their first parameter. */
    private boolean isStoredByConstructorOnly(final JField field) {
        return field.isPrivate()
                && this.stores.getOrDefault(field, List.of()).stream().allMatch(store -> {
                    final JMethod method = store.getRValue().getMethod();
                    final IR ir = method.getIR();
                    return method.isConstructor()
                            && method.getDeclaringClass().equals(field.getDeclaringClass())
                            && !ir.getParams().isEmpty()
                            && store.getRValue().equals(ir.getParam(0))
                            && reaching(ir, store.getRValue(), store).isEmpty();
                });
    }

    /** The field a variable was loaded from at every definition that reaches a statement, or null. */
    private static @Nullable JField loadedField(final Var variable, final Stmt at) {
        final IR ir = variable.getMethod().getIR();
        final List<Stmt> definitions = reaching(ir, variable, at);
        if (definitions.size() != 1 || reaches(ir, 0, variable, at.getIndex())) {
            return null;
        }
        return definitions.getFirst() instanceof LoadField load
                ? load.getFieldRef().resolveNullable()
                : null;
    }

    /** The one constructor call on the object a statement allocates into a variable, or null. */
    private static @Nullable Invoke constructorOf(final IR ir, final Var variable, final Stmt allocation) {
        final List<Invoke> constructors = ir.invokes(false)
                .filter(call -> call.getInvokeExp() instanceof InvokeSpecial special
                        && special.getBase().equals(variable)
                        && call.getMethodRef().getName().equals("<init>")
                        && reaches(ir, allocation.getIndex() + 1, variable, call.getIndex()))
                .toList();
        return constructors.size() == 1
                        && constructors.getFirst().getInvokeExp().getArgCount() > 0
                ? constructors.getFirst()
                : null;
    }

    /** Follows a parameter to the calls of its method, or takes it as found when it may be called from elsewhere. */
    private void followParameter(final IR ir, final Var parameter) {
        final JMethod method = ir.getMethod();
        final List<Invoke> callers = this.calls.getOrDefault(method.getName(), List.of()).stream()
                .filter(call -> method.equals(call.getMethodRef().resolveNullable()))
                .toList();
        if (callers.isEmpty() || !this.isOfPackageOnly(method)) {
            this.found.add(parameter);
            return;
        }
        final int position = ir.getParams().indexOf(parameter);
        for (final Invoke caller : callers) {
            this.follow(caller.getInvokeExp().getArg(position), caller);
        }
    }

    /**
     * Whether only calls the package writes on the method itself run it: it or its class is not visible outside the
     * package, and no method of the package overrides it or is overridden by it (a call would name the other).
     */
    private boolean isOfPackageOnly(final JMethod method) {
        final JClass type = method.getDeclaringClass();
        final boolean hidden = !(type.isPublic() || type.isProtected()) || !(method.isPublic() || method.isProtected());
        return hidden
                && (method.isStatic() || method.isPrivate() || method.isConstructor() || !this.isOverridden(method));
    }

    private boolean isOverridden(final JMethod method) {
        final JClass type = method.getDeclaringClass();
        for (JClass above = type.getSuperClass(); above != null; above = above.getSuperClass()) {
            if (above.getDeclaredMethod(method.getSubsignature()) != null) {
                return true;
            }
        }
        return type.getInterfaces().stream().anyMatch(one -> one.getDeclaredMethod(method.getSubsignature()) != null)
                || this.hierarchy.getAllSubclassesOf(type).stream()
                        .anyMatch(below ->
                                !below.equals(type) && below.getDeclaredMethod(method.getSubsignature()) != null);
    }

    /** The definitions of a variable whose value may still be in it at a statement. */
    static List<Stmt> reaching(final IR ir, final Var variable, final Stmt at) {
        return ir.stmts()
                .filter(stmt -> defines(stmt, variable) && reaches(ir, stmt.getIndex() + 1, variable, at.getIndex()))
                .toList();
    }

    /** Whether a statement can run after the one at an index, with no definition of the variable in between. */
    static boolean reaches(final IR ir, final int from, final Var variable, final int to) {
        final List<Stmt> stmts = ir.getStmts();
        final BitSet seen = new BitSet();
        final ArrayDeque<Integer> open = new ArrayDeque<>();
        push(from, seen, open);
        while (!open.isEmpty()) {
            final int index = open.pop();
            if (index == to) {
                return true;
            }
            if (index >= stmts.size()) {
                continue;
            }
            final Stmt stmt = stmts.get(index);
            // A definition that throws has not happened: its handler still sees the old value.
            ir.getExceptionEntries().stream()
                    .filter(entry -> entry.start().getIndex() <= index
                            && index < entry.end().getIndex())
                    .forEach(entry -> push(entry.handler().getIndex(), seen, open));
            if (defines(stmt, variable)) {
                continue;
            }
            if (stmt instanceof JumpStmt jump) {
                jump.getTargets().forEach(target -> push(target.getIndex(), seen, open));
            }
            if (stmt instanceof SwitchStmt choice) {
                push(choice.getDefaultTarget().getIndex(), seen, open);
            }
            if (stmt.canFallThrough()) {
                push(index + 1, seen, open);
            }
        }
        return false;
    }

    private static void push(final int index, final BitSet seen, final ArrayDeque<Integer> open) {
        if (!seen.get(index)) {
            seen.set(index);
            open.add(index);
        }
    }

    private static boolean defines(final Stmt stmt, final Var variable) {
        final LValue defined = stmt.getDef().orElse(null);
        return variable.equals(defined);
    }

    static boolean isNull(final Var variable) {
        return variable.isConst() && variable.getConstValue() instanceof NullLiteral;
    }

    private static String packageOf(final String className) {
        final int dot = className.lastIndexOf('.');
        return dot < 0 ? "" : className.substring(0, dot);
    }

    /** The variables as text, for the log: each with its method, sorted. */
    static String describe(final Set<Var> sources) {
        return sources.stream()
                .map(source -> source.getMethod().getSignature() + "/" + source.getName())
                .sorted()
                .collect(Collectors.joining(", "));
    }
}
