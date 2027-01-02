package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.ConditionExp;
import pascal.taie.ir.exp.IntLiteral;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.proginfo.ExceptionEntry;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.DefinitionStmt;
import pascal.taie.ir.stmt.If;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.JumpStmt;
import pascal.taie.ir.stmt.Return;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreField;
import pascal.taie.ir.stmt.Throw;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.classes.Modifier;
import pascal.taie.language.type.LongType;

/**
 * The offset fields of the JDK's {@code AtomicReferenceFieldUpdaterImpl} for option {@code unsafe-updater-fields} of
 * {@link VarHandlePlugin}, read from its bytecode: the final instance {@code long} fields of the class whose every store
 * (at least one, each in a constructor of the class) is {@code Unsafe#objectFieldOffset(Field)} of a {@code Field}
 * that {@code Class#getDeclaredField} returned and whose {@code Field#getModifiers()} passed
 * {@code Modifier#isVolatile} before the store: every path to the store passes the branch of an {@code if} that tests
 * the call's result as true, as its other branch is a straight run ending in a {@code throw} that no handler catches,
 * no jump before the test lands after it and no handler lies after it.
 *
 * <p>So each such field holds the offset of a volatile field the class of the updater declares; a field that is
 * volatile is no final field (JVMS 4.5 refuses a field with both flags). The JVM lets only a constructor of the
 * declaring class store into a final field.
 */
final class UpdaterOffsetFields {

    static final String IMPL =
            "java.util.concurrent.atomic.AtomicReferenceFieldUpdater$AtomicReferenceFieldUpdaterImpl";

    private static final String UNSAFE = "jdk.internal.misc.Unsafe";
    private static final String CLASS = "java.lang.Class";
    private static final String FIELD = "java.lang.reflect.Field";
    private static final String MODIFIER = "java.lang.reflect.Modifier";

    /**
     * The fields found, or why none is.
     *
     * @param fields the offset fields, empty when {@code mismatch} is set
     * @param mismatch why the bytecode does not have the shape, null when it has
     */
    record Result(Set<JField> fields, @Nullable String mismatch) {}

    private UpdaterOffsetFields() {}

    /** Reads the offset fields of the JDK's updater implementation of a hierarchy. */
    static Result read(final ClassHierarchy hierarchy) {
        final JClass impl = hierarchy.getClass(IMPL);
        if (impl == null || impl.isPhantom()) {
            return mismatch("no class " + IMPL);
        }
        final Set<JField> fields = new HashSet<>();
        for (final JField field : impl.getDeclaredFields()) {
            if (!field.isFinal() || field.isStatic() || !(field.getType() instanceof LongType)) {
                continue;
            }
            final String why = checkStores(impl, field);
            if (why != null) {
                return mismatch(why);
            }
            fields.add(field);
        }
        if (fields.isEmpty()) {
            return mismatch(IMPL + " declares no final long instance field");
        }
        return new Result(Set.copyOf(fields), null);
    }

    private static Result mismatch(final String why) {
        return new Result(Set.of(), why);
    }

    /** Null when every store of a field in its class has the shape; else why not. */
    private static @Nullable String checkStores(final JClass impl, final JField field) {
        int stores = 0;
        for (final JMethod method : impl.getDeclaredMethods()) {
            if (method.isAbstract() || method.isNative()) {
                continue;
            }
            final IR ir = method.getIR();
            for (final Stmt stmt : ir.getStmts()) {
                if (stmt instanceof StoreField store
                        && field.equals(store.getFieldRef().resolveNullable())) {
                    stores++;
                    if (!method.isConstructor()) {
                        return "field " + field.getName() + " is stored outside a constructor, in " + method;
                    }
                    final String why = checkStore(ir, store);
                    if (why != null) {
                        return "store of " + field.getName() + " in " + method + ": " + why;
                    }
                }
            }
        }
        return stores == 0 ? "field " + field.getName() + " has no store" : null;
    }

    /** Null when one store is {@code objectFieldOffset} of a checked volatile declared field; else why not. */
    private static @Nullable String checkStore(final IR ir, final StoreField store) {
        final Invoke offset = onlyCall(ir, store.getRValue(), UNSAFE, "objectFieldOffset");
        if (offset == null || offset.getInvokeExp().getArgCount() != 1) {
            return "the value is not only Unsafe#objectFieldOffset(Field)";
        }
        final Var field = offset.getInvokeExp().getArg(0);
        if (onlyCall(ir, field, CLASS, "getDeclaredField") == null) {
            return "the Field is not only Class#getDeclaredField";
        }
        for (final Stmt stmt : ir.getStmts()) {
            if (stmt instanceof If test && test.getIndex() < store.getIndex() && testsVolatile(ir, test, field)) {
                return guards(ir, test, store);
            }
        }
        return "no test of Modifier#isVolatile of the Field's modifiers before the store";
    }

    /**
     * Whether an {@code if} jumps when {@code Modifier#isVolatile} of the modifiers of a {@code Field} variable is
     * true: its condition is the call's result {@code != 0}.
     */
    private static boolean testsVolatile(final IR ir, final If test, final Var field) {
        final ConditionExp condition = test.getCondition();
        if (condition.getOperator() != ConditionExp.Op.NE || !isZero(condition.getOperand2())) {
            return false;
        }
        final Invoke volatileTest = onlyCall(ir, condition.getOperand1(), MODIFIER, "isVolatile");
        if (volatileTest == null || volatileTest.getInvokeExp().getArgCount() != 1) {
            return false;
        }
        final Invoke modifiers = onlyCall(ir, volatileTest.getInvokeExp().getArg(0), FIELD, "getModifiers");
        return modifiers != null
                && modifiers.getInvokeExp() instanceof InvokeInstanceExp call
                && call.getBase().equals(field);
    }

    private static boolean isZero(final Var variable) {
        return variable.isConst() && variable.getConstValue() instanceof IntLiteral literal && literal.getValue() == 0;
    }

    /**
     * Null when every path to a store passes the jump of a test: its fall-through is a straight run ending in a
     * {@code throw} that no handler covers, no jump before the test lands after it, no handler lies after it, and the
     * store lies after the test's target; else why not.
     */
    private static @Nullable String guards(final IR ir, final If test, final StoreField store) {
        final int at = test.getIndex();
        if (test.getTarget().getIndex() <= at
                || store.getIndex() < test.getTarget().getIndex()) {
            return "the test does not jump forward to before the store";
        }
        final List<Stmt> run = throwingRun(ir.getStmts(), test);
        if (run == null) {
            return "the test's other branch is no straight run ending in a throw";
        }
        final String handlers = handlers(ir, at, run);
        if (handlers != null) {
            return handlers;
        }
        return jumpsOver(ir.getStmts(), at) ? "a jump before the test lands after it" : null;
    }

    /**
     * The statements of a test's fall-through up to its first {@code throw}, when they lie before the test's target and
     * none of them jumps or returns; else null.
     */
    private static @Nullable List<Stmt> throwingRun(final List<Stmt> stmts, final If test) {
        final List<Stmt> run = new ArrayList<>();
        for (int i = test.getIndex() + 1; i < test.getTarget().getIndex(); i++) {
            final Stmt stmt = stmts.get(i);
            run.add(stmt);
            if (stmt instanceof Throw) {
                return run;
            }
            if (stmt instanceof JumpStmt || stmt instanceof Return) {
                return null;
            }
        }
        return null;
    }

    /** Null when no handler lies after a test and none covers a statement of a run; else why not. */
    private static @Nullable String handlers(final IR ir, final int at, final List<Stmt> run) {
        for (final ExceptionEntry entry : ir.getExceptionEntries()) {
            if (entry.handler().getIndex() > at) {
                return "a handler lies after the test";
            }
            for (final Stmt stmt : run) {
                if (entry.start().getIndex() <= stmt.getIndex()
                        && stmt.getIndex() < entry.end().getIndex()) {
                    return "a handler covers the test's other branch";
                }
            }
        }
        return null;
    }

    /** Whether a jump before a statement index lands after it. */
    private static boolean jumpsOver(final List<Stmt> stmts, final int at) {
        for (int i = 0; i < at; i++) {
            if (stmts.get(i) instanceof JumpStmt jump
                    && jump.getTargets().stream().anyMatch(target -> target.getIndex() > at)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The one call that defines a variable, when its every definition (exactly one) is a call of a method of that name
     * on that class; else null.
     */
    private static @Nullable Invoke onlyCall(final IR ir, final Var variable, final String owner, final String name) {
        Invoke found = null;
        for (final Stmt stmt : ir.getStmts()) {
            if (stmt instanceof DefinitionStmt<?, ?> definition && variable.equals(definition.getLValue())) {
                if (found != null || !(stmt instanceof Invoke invoke)) {
                    return null;
                }
                final MethodRef ref = invoke.getMethodRef();
                if (!ref.getDeclaringClass().getName().equals(owner)
                        || !ref.getName().equals(name)) {
                    return null;
                }
                found = invoke;
            }
        }
        return found;
    }

    /** Whether a field is volatile. */
    static boolean isVolatile(final JField field) {
        return Modifier.hasVolatile(field.getModifiers());
    }
}
