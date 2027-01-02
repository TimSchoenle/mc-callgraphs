package de.timscho.mccallgraphs.solve;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.ClassLiteral;
import pascal.taie.ir.exp.IntLiteral;
import pascal.taie.ir.exp.InvokeSpecial;
import pascal.taie.ir.exp.NewArray;
import pascal.taie.ir.exp.NewInstance;
import pascal.taie.ir.exp.RValue;
import pascal.taie.ir.exp.StringLiteral;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.proginfo.ExceptionEntry;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.AssignLiteral;
import pascal.taie.ir.stmt.Binary;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Catch;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.DefinitionStmt;
import pascal.taie.ir.stmt.FieldStmt;
import pascal.taie.ir.stmt.Goto;
import pascal.taie.ir.stmt.If;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Nop;
import pascal.taie.ir.stmt.Return;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.ir.stmt.StoreField;
import pascal.taie.ir.stmt.SwitchStmt;
import pascal.taie.ir.stmt.Throw;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.Type;

/**
 * The value of a class's private static final {@code serialPersistentFields}, as the JDK 25
 * {@code ObjectStreamClass#getDeclaredSerialFields} reads it after the class is initialised, when the class's static
 * initialiser gives the field a value the analysis can read: an empty array, or a new array whose elements are new
 * {@code ObjectStreamField}s constructed with a constant name. Any other shape is unread and keeps the caller's wide
 * rule (every non-static field of the class).
 *
 * <p>A value is read only when all of these hold, which together make the value the one the JDK sees:
 * <ul>
 *   <li>The field has exactly one store in the methods of its class, inside {@code <clinit>}, and that store lies on
 *       every path from the initialiser's entry to a normal return (exception edges included); a path that completes
 *       abruptly fails the class's initialisation, after which the JDK's {@code f.get(null)} throws an {@code Error}
 *       its {@code catch (Exception)} does not catch, so no class descriptor and no reflector exist.</li>
 *   <li>Every statement the initialiser can run before that store runs no code of another class that could look up
 *       the class's descriptor while the field is still null (which would give the default fields): only the
 *       {@code ObjectStreamField} constructor and {@code Class#desiredAssertionStatus} are called, only
 *       {@code ObjectStreamField} is instantiated, and the only static fields of another class read are the
 *       {@code TYPE} constants of {@code java.lang}, whose classes the VM initialises at start-up. The same holds
 *       for every statement of the static initialiser of each supertype (all known), which the JVM runs after it
 *       marks the class as being initialised. With option {@code serial-fields-closure} those statements may run
 *       any code whose call closure cannot look the descriptor up ({@link InitialiserClosure}).</li>
 *   <li>The class is not a record (whose {@code serialPersistentFields} the JDK ignores); the caller checks it.</li>
 *   <li>The stored value is defined once: a new array of constant length zero, or a load of a static final field of
 *       the same class all of whose stores (in {@code <clinit>}) are such empty arrays and that is stored on every
 *       path to the load. An empty array has no element to change.</li>
 *   <li>Or a new array, defined once, used only as the base of element stores and by the one field store; each stored
 *       element is defined only by {@code new ObjectStreamField}, and every constructor call on that variable passes
 *       a string constant as the name. The names are the union over all element stores, a superset of the entries at
 *       any time. No method of the class's nest (the class, its outermost class and every class named after that one
 *       with a {@code $}) loads the field, so no code changes the array's elements later.</li>
 * </ul>
 * Premise, as for the other static final fields this plugin reads: no reflection, method handle, {@code Unsafe} or
 * native code writes the field or the array's elements.
 */
final class SerialPersistentFields {

    /**
     * One entry of the array: the name of its {@code ObjectStreamField}, and its type when the constructor got a class
     * constant (else null: the entry may then name a declared field of that name of any type).
     */
    record Entry(String name, @Nullable Type type) {}

    private static final String FIELD_CLASS = "java.io.ObjectStreamField";
    private static final String FIELD_ARRAY = FIELD_CLASS + "[]";
    private static final String CONSTRUCTOR = "<init>";
    private static final String CLASS = "java.lang.Class";
    private static final String ASSERTION_STATUS = "desiredAssertionStatus";
    private static final String LANG_PACKAGE = "java.lang.";
    private static final String PRIMITIVE_CLASS = "TYPE";

    private static final System.Logger LOG = System.getLogger(SerialPersistentFields.class.getName());

    /** The statements that run no code and initialise no class (control flow, copies, literals, array stores). */
    private static final Set<Class<?>> PLAIN = Set.of(
            AssignLiteral.class,
            Copy.class,
            Cast.class,
            Binary.class,
            If.class,
            Goto.class,
            StoreArray.class,
            Throw.class,
            Catch.class,
            Nop.class,
            Return.class);

    private SerialPersistentFields() {}

    /**
     * The entries of a class's {@code serialPersistentFields} (the private static final field itself), or empty when
     * the analysis cannot read its value, including when building the IR of a method it inspects fails. With
     * {@code closure} (option {@code serial-fields-closure}) the code before the store is judged by
     * {@link InitialiserClosure} ({@link #closureRefusal}) instead of the list of harmless statements.
     */
    static Optional<List<Entry>> read(final JField field, final ClassHierarchy hierarchy, final boolean closure) {
        try {
            return readValue(field, hierarchy, closure);
        } catch (final RuntimeException failure) {
            // Building a method's IR (JMethod#getIR) throws unchecked exceptions of the front end on bytecode it cannot
            // translate. The value then stays unread and the caller keeps the wide rule (every field), which is sound,
            // instead of failing the whole analysis for one class. Any other unchecked failure of this reader lands
            // here too and costs only precision; each is logged with its stack trace, not swallowed.
            LOG.log(
                    System.Logger.Level.WARNING,
                    () -> "serialPersistentFields of "
                            + field.getDeclaringClass().getName() + " not read, every field kept",
                    failure);
            return Optional.empty();
        }
    }

    /** The entries of {@link #read}, which may throw when building the IR of an inspected method fails. */
    private static Optional<List<Entry>> readValue(
            final JField field, final ClassHierarchy hierarchy, final boolean closure) {
        final JClass owner = field.getDeclaringClass();
        final JMethod init = owner.getClinit();
        final StoreField store = onlyInitialiserStore(field);
        if (init == null || store == null) {
            return Optional.empty();
        }
        final IR ir = init.getIR();
        if (closure ? closureRefusal(ir, store, field, hierarchy) != null : !runsFirst(ir, store, owner)) {
            return Optional.empty();
        }
        final Var value = store.getRValue();
        final DefinitionStmt<?, ?> definition = onlyDefinition(ir, value);
        if (definition == null) {
            return Optional.empty();
        }
        if (isEmpty(definition, ir, owner)) {
            return Optional.of(List.of());
        }
        if (definition instanceof New created && created.getRValue() instanceof NewArray) {
            return entries(ir, value, store, field, hierarchy);
        }
        return Optional.empty();
    }

    /** Whether the stored value's one definition is an empty array, made in place or read from an empty field. */
    private static boolean isEmpty(final DefinitionStmt<?, ?> definition, final IR ir, final JClass owner) {
        return isEmptyArray(definition) || (definition instanceof LoadField load && holdsEmptyArray(load, ir, owner));
    }

    /**
     * Whether the store lies on every path from the initialiser's entry to a normal return, and every statement on the
     * way to it is one that runs no code of another class ({@link #isHarmless}), nor do the initialisers of its
     * supertypes ({@link #hasHarmlessSupertypes}).
     */
    private static boolean runsFirst(final IR ir, final Stmt store, final JClass owner) {
        for (final Stmt stmt : reachedAvoiding(ir, Set.of(store))) {
            if (stmt instanceof Return || !isHarmless(stmt, owner)) {
                return false;
            }
        }
        return hasHarmlessSupertypes(owner);
    }

    /**
     * The one store of the field when the JDK can read it: the field has the JDK's type ({@code ObjectStreamField[]},
     * else the JDK uses the default fields) and exactly one store in the methods of its class, inside its class's
     * static initialiser; null otherwise.
     */
    static @Nullable StoreField onlyInitialiserStore(final JField field) {
        final JClass owner = field.getDeclaringClass();
        final JMethod init = owner.getClinit();
        if (init == null || !field.getType().getName().equals(FIELD_ARRAY)) {
            return null;
        }
        final List<StoreField> stores = stores(owner, field);
        return stores.size() == 1 && init.getIR().getStmts().contains(stores.get(0)) ? stores.get(0) : null;
    }

    /**
     * Option {@code serial-fields-closure}: why the code the JVM runs before the store may look up the class's
     * descriptor while the field is null, or null when it cannot. The store must lie on every path from the
     * initialiser's entry to a normal return, every supertype must be known, and the statements before the store and
     * those of every supertype's initialiser must pass {@link InitialiserClosure}.
     */
    private static @Nullable String closureRefusal(
            final IR ir, final Stmt store, final JField field, final ClassHierarchy hierarchy) {
        final JClass owner = field.getDeclaringClass();
        final List<Stmt> statements = new ArrayList<>();
        for (final Stmt stmt : reachedAvoiding(ir, Set.of(store))) {
            if (stmt instanceof Return) {
                return "a return before the store";
            }
            statements.add(stmt);
        }
        if (VarHandlePlugin.hasUnknownSupertype(owner, new HashSet<>())) {
            return "an unknown supertype";
        }
        final Set<JClass> supertypes = new HashSet<>();
        addSupertypes(owner, supertypes);
        for (final JClass supertype : supertypes) {
            final JMethod init = supertype.getClinit();
            if (init != null) {
                statements.addAll(init.getIR().getStmts());
            }
        }
        return InitialiserClosure.refusal(hierarchy, field, statements);
    }

    /**
     * Option {@code serial-fields-closure}, for the report of a run: why the analysis does not read the value of a
     * class's {@code serialPersistentFields} through the static initialiser's order, or null when the order allows the
     * read (the value's shape may still leave it unread).
     */
    static @Nullable String closureRefusal(final JField field, final ClassHierarchy hierarchy) {
        final JMethod init = field.getDeclaringClass().getClinit();
        final StoreField store = onlyInitialiserStore(field);
        if (init == null || store == null) {
            return "no single store in the static initialiser";
        }
        return closureRefusal(init.getIR(), store, field, hierarchy);
    }

    /**
     * Whether the initialisers the JVM runs after it marks the class as being initialised and before the class's own
     * (JVMS 5.5 step 7: its superclass and superinterfaces, here every supertype) run no code of another class: every
     * supertype is known, and each statement of each supertype's static initialiser is harmless for that supertype.
     */
    private static boolean hasHarmlessSupertypes(final JClass owner) {
        if (VarHandlePlugin.hasUnknownSupertype(owner, new HashSet<>())) {
            return false;
        }
        final Set<JClass> supertypes = new HashSet<>();
        addSupertypes(owner, supertypes);
        for (final JClass supertype : supertypes) {
            final JMethod init = supertype.getClinit();
            if (init == null) {
                continue;
            }
            for (final Stmt stmt : init.getIR().getStmts()) {
                if (!isHarmless(stmt, supertype)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Adds every proper superclass and superinterface of a class, transitively. */
    private static void addSupertypes(final JClass type, final Set<JClass> supertypes) {
        final JClass parent = type.getSuperClass();
        if (parent != null && supertypes.add(parent)) {
            addSupertypes(parent, supertypes);
        }
        for (final JClass implemented : type.getInterfaces()) {
            if (supertypes.add(implemented)) {
                addSupertypes(implemented, supertypes);
            }
        }
    }

    /**
     * The statements reachable from the method's entry without passing any of the given ones; every statement inside
     * an exception entry's range also leads to its handler.
     */
    private static Set<Stmt> reachedAvoiding(final IR ir, final Set<Stmt> avoided) {
        final List<Stmt> stmts = ir.getStmts();
        final Set<Stmt> reached = new HashSet<>();
        final Deque<Stmt> pending = new ArrayDeque<>();
        if (!stmts.isEmpty()) {
            pending.add(stmts.get(0));
        }
        while (!pending.isEmpty()) {
            final Stmt stmt = pending.pop();
            if (avoided.contains(stmt) || !reached.add(stmt)) {
                continue;
            }
            pending.addAll(successors(stmt, stmts));
            for (final ExceptionEntry entry : ir.getExceptionEntries()) {
                if (entry.start().getIndex() <= stmt.getIndex()
                        && stmt.getIndex() <= entry.end().getIndex()) {
                    pending.add(entry.handler());
                }
            }
        }
        return reached;
    }

    /** The statements control passes to after one statement completes normally. */
    private static List<Stmt> successors(final Stmt stmt, final List<Stmt> stmts) {
        final List<Stmt> next = new ArrayList<>();
        switch (stmt) {
            case Goto jump -> next.add(jump.getTarget());
            case SwitchStmt branch -> next.addAll(branch.getTargets());
            case Return ignored -> {
                // The method ends.
            }
            case Throw ignored -> {
                // Only the exception entries lead on.
            }
            default -> {
                if (stmt instanceof If branch) {
                    next.add(branch.getTarget());
                }
                if (stmt.getIndex() + 1 < stmts.size()) {
                    next.add(stmts.get(stmt.getIndex() + 1));
                }
            }
        }
        if (stmt instanceof SwitchStmt branch) {
            next.add(branch.getDefaultTarget());
        }
        return next;
    }

    /**
     * Whether a statement before the store runs no code of another class: no call other than the
     * {@code ObjectStreamField} constructor and {@code Class#desiredAssertionStatus}, no instantiation other than of
     * {@code ObjectStreamField} or an array, and no static field of another class but a {@code java.lang} {@code TYPE}.
     */
    private static boolean isHarmless(final Stmt stmt, final JClass owner) {
        if (stmt instanceof New created) {
            return created.getRValue() instanceof NewArray || isFieldInstance(created);
        }
        if (stmt instanceof Invoke invoke) {
            // A bootstrap method may run any code; Tai-e gives an invokedynamic no method reference.
            return !invoke.isDynamic() && isHarmlessCall(invoke.getMethodRef());
        }
        if (stmt instanceof FieldStmt<?, ?> access) {
            return isHarmlessFieldAccess(access, owner);
        }
        return PLAIN.contains(stmt.getClass());
    }

    /** Whether an instantiation creates an {@code ObjectStreamField}. */
    private static boolean isFieldInstance(final New created) {
        return created.getRValue() instanceof NewInstance instance
                && instance.getType().getName().equals(FIELD_CLASS);
    }

    /**
     * Whether a field access initialises no other class: an instance field, a static field of the class itself, or a
     * load of a {@code java.lang} {@code TYPE} constant. A static access initialises the class that declares the
     * resolved field (JVMS 5.5), which may differ from the class the reference names (an inherited interface field).
     */
    private static boolean isHarmlessFieldAccess(final FieldStmt<?, ?> access, final JClass owner) {
        if (!access.isStatic()) {
            return true;
        }
        final JField resolved = access.getFieldRef().resolveNullable();
        if (resolved == null) {
            return false;
        }
        final JClass declaring = resolved.getDeclaringClass();
        return declaring.equals(owner)
                || (access instanceof LoadField
                        && resolved.getName().equals(PRIMITIVE_CLASS)
                        && declaring.getName().startsWith(LANG_PACKAGE));
    }

    /** Whether a call before the store is one that runs no code of the class's own users. */
    private static boolean isHarmlessCall(final MethodRef method) {
        final String owner = method.getDeclaringClass().getName();
        return (owner.equals(FIELD_CLASS) && method.getName().equals(CONSTRUCTOR))
                || (owner.equals(CLASS) && method.getName().equals(ASSERTION_STATUS));
    }

    /** The stores of a field in all methods of its class that have a body. */
    private static List<StoreField> stores(final JClass owner, final JField field) {
        final List<StoreField> stores = new ArrayList<>();
        for (final JMethod method : owner.getDeclaredMethods()) {
            if (method.isAbstract() || method.isNative()) {
                continue;
            }
            for (final Stmt stmt : method.getIR().getStmts()) {
                if (stmt instanceof StoreField store
                        && field.equals(store.getFieldRef().resolveNullable())) {
                    stores.add(store);
                }
            }
        }
        return stores;
    }

    /** The one statement defining a variable, or null when it has none or several. */
    private static @Nullable DefinitionStmt<?, ?> onlyDefinition(final IR ir, final Var variable) {
        DefinitionStmt<?, ?> only = null;
        for (final Stmt stmt : ir.getStmts()) {
            if (stmt instanceof DefinitionStmt<?, ?> definition && variable.equals(definition.getLValue())) {
                if (only != null) {
                    return null;
                }
                only = definition;
            }
        }
        return only;
    }

    /** Whether a definition creates an array of constant length zero. */
    private static boolean isEmptyArray(final DefinitionStmt<?, ?> definition) {
        return definition instanceof New created
                && created.getRValue() instanceof NewArray array
                && array.getLength().isConst()
                && array.getLength().getConstValue() instanceof IntLiteral length
                && length.getValue() == 0;
    }

    /**
     * Whether a static field load reads a static final field of the same class that holds only empty arrays: each of
     * its stores (all in this initialiser) stores a once-defined empty array, and one of them lies on every path to
     * the load (else the load could read null).
     */
    private static boolean holdsEmptyArray(final LoadField load, final IR ir, final JClass owner) {
        final JField source = load.getFieldRef().resolveNullable();
        if (!load.isStatic() || source == null || !source.getDeclaringClass().equals(owner) || !source.isFinal()) {
            return false;
        }
        final List<StoreField> stores = stores(owner, source);
        if (stores.isEmpty()) {
            return false;
        }
        for (final StoreField store : stores) {
            if (!ir.getStmts().contains(store)) {
                return false;
            }
            final DefinitionStmt<?, ?> definition = onlyDefinition(ir, store.getRValue());
            if (definition == null || !isEmptyArray(definition)) {
                return false;
            }
        }
        return !reachedAvoiding(ir, Set.copyOf(stores)).contains(load);
    }

    /**
     * The entries of a new non-empty array, when it is used only as the base of element stores and by the one field
     * store, each element is a new {@code ObjectStreamField} with a constant name, and no method of the nest loads the
     * field.
     */
    private static Optional<List<Entry>> entries(
            final IR ir, final Var array, final StoreField store, final JField field, final ClassHierarchy hierarchy) {
        final List<Entry> entries = new ArrayList<>();
        for (final Stmt stmt : ir.getStmts()) {
            if (stmt.equals(store) || !uses(stmt, array)) {
                continue;
            }
            if (!(stmt instanceof StoreArray element)
                    || !array.equals(element.getArrayAccess().getBase())
                    || array.equals(element.getRValue())
                    || array.equals(element.getArrayAccess().getIndex())
                    || !addEntries(ir, element.getRValue(), entries)) {
                return Optional.empty();
            }
        }
        if (isLoadedInNest(field, hierarchy)) {
            return Optional.empty();
        }
        return Optional.of(List.copyOf(entries));
    }

    /** Whether a statement uses a variable. */
    private static boolean uses(final Stmt stmt, final Var variable) {
        for (final RValue use : stmt.getUses()) {
            if (variable.equals(use)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Adds the entries a stored element may be: every definition of it is {@code new ObjectStreamField}, and every
     * constructor call on it passes a string constant as the name; returns false otherwise.
     */
    private static boolean addEntries(final IR ir, final Var element, final List<Entry> entries) {
        if (!isDefinedOnlyAsField(ir, element)) {
            return false;
        }
        boolean constructed = false;
        for (final Stmt stmt : ir.getStmts()) {
            if (stmt instanceof Invoke invoke
                    && invoke.getInvokeExp() instanceof InvokeSpecial call
                    && element.equals(call.getBase())
                    && call.getMethodRef().getName().equals(CONSTRUCTOR)) {
                final Entry entry = entry(call);
                if (entry == null) {
                    return false;
                }
                entries.add(entry);
                constructed = true;
            }
        }
        return constructed;
    }

    /** Whether a variable has at least one definition and every definition of it is {@code new ObjectStreamField}. */
    private static boolean isDefinedOnlyAsField(final IR ir, final Var element) {
        boolean defined = false;
        for (final Stmt stmt : ir.getStmts()) {
            if (stmt instanceof DefinitionStmt<?, ?> definition && element.equals(definition.getLValue())) {
                if (!(definition instanceof New created && isFieldInstance(created))) {
                    return false;
                }
                defined = true;
            }
        }
        return defined;
    }

    /**
     * The entry an {@code ObjectStreamField} constructor call makes: its first argument a string constant, its second
     * a class constant (else the type stays unknown); null when the name is not a constant.
     */
    private static @Nullable Entry entry(final InvokeSpecial call) {
        final List<Var> arguments = call.getArgs();
        if (arguments.isEmpty()
                || !arguments.get(0).isConst()
                || !(arguments.get(0).getConstValue() instanceof StringLiteral name)) {
            return null;
        }
        final @Nullable Type type = arguments.size() > 1
                        && arguments.get(1).isConst()
                        && arguments.get(1).getConstValue() instanceof ClassLiteral literal
                ? literal.getTypeValue()
                : null;
        return new Entry(name.getString(), type);
    }

    /**
     * Whether a method of the field's nest loads it: the class, its outermost class, and every class whose name starts
     * with the outermost class's name and a {@code $} or whose outermost class is the same.
     */
    private static boolean isLoadedInNest(final JField field, final ClassHierarchy hierarchy) {
        final JClass outermost = outermost(field.getDeclaringClass());
        final String prefix = outermost.getName() + '$';
        return hierarchy
                .allClasses()
                .filter(type -> type.equals(outermost)
                        || type.getName().startsWith(prefix)
                        || outermost(type).equals(outermost))
                .anyMatch(type -> loads(type, field));
    }

    /** The outermost class enclosing a class (the class itself when it has none). */
    private static JClass outermost(final JClass type) {
        JClass current = type;
        while (current.hasOuterClass() && current.getOuterClass() != null) {
            current = current.getOuterClass();
        }
        return current;
    }

    /** Whether a method of a class with a body loads the field. */
    private static boolean loads(final JClass type, final JField field) {
        for (final JMethod method : type.getDeclaredMethods()) {
            if (method.isAbstract() || method.isNative()) {
                continue;
            }
            for (final Stmt stmt : method.getIR().getStmts()) {
                if (stmt instanceof LoadField load
                        && field.equals(load.getFieldRef().resolveNullable())) {
                    return true;
                }
            }
        }
        return false;
    }
}
