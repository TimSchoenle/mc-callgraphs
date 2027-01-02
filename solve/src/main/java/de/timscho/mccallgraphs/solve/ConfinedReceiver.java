package de.timscho.mccallgraphs.solve;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.InstanceFieldAccess;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.InvokeSpecial;
import pascal.taie.ir.exp.NewInstance;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Catch;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.JumpStmt;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreField;
import pascal.taie.ir.stmt.SwitchStmt;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;

/**
 * The proof that an instance method reads a field of an object nothing else has a reference to: then no reflection, no
 * {@code Unsafe} and no {@code VarHandle} can have written the field, whatever the analysis sees of such writers, as each
 * of them needs the object. Only the bytecode that had the object wrote it.
 *
 * <p>The proof has two halves. The class files give the first ({@link #keeps}): the constructors of the method's class,
 * and the method before its reads, use {@code this} only to read and write fields of it and to call methods that keep
 * it as well, so they pass it to nobody. The second is about who calls the method: every call must be one of a new
 * object that its method has used for nothing else ({@link #isFresh}). Which calls there are is the analysis's to say,
 * so {@link UpcallPlugin} asks for each call edge into the method.
 */
final class ConfinedReceiver {

    private static final String OBJECT = "java.lang.Object";

    private final ClassHierarchy hierarchy;
    private final JClass type;
    private final Set<JMethod> read = new HashSet<>();

    private ConfinedReceiver(final ClassHierarchy hierarchy, final JClass type) {
        this.hierarchy = hierarchy;
        this.type = type;
    }

    /**
     * Whether no reference to a new object of exactly a method's class gets out of its constructors, nor out of the
     * method before it reads a field of the object.
     *
     * @param hierarchy the analysed program
     * @param method an instance method of the class
     * @param reads the statements of the method that read the field
     * @return whether every read is one of {@code this} and the object is confined up to it
     */
    static boolean keeps(final ClassHierarchy hierarchy, final JMethod method, final List<LoadField> reads) {
        if (method.isStatic() || method.isConstructor()) {
            return false;
        }
        final ConfinedReceiver reading = new ConfinedReceiver(hierarchy, method.getDeclaringClass());
        final IR ir = method.getIR();
        final Var receiver = ir.getThis();
        return receiver != null
                && reads.stream()
                        .allMatch(read -> read.getFieldAccess() instanceof InstanceFieldAccess access
                                && access.getBase().equals(receiver))
                && reading.isWhole()
                && !reading.hasFinalizer()
                && reading.type.getDeclaredMethods().stream()
                        .filter(JMethod::isConstructor)
                        .allMatch(reading::keptBy)
                && before(ir, reads).stream().allMatch(stmt -> reading.keptAt(receiver, stmt));
    }

    /**
     * Whether a call edge is a call of a method on an object its caller has just made and uses for nothing else: the
     * receiver variable holds one new object of exactly the method's class, is used by its constructor call and by this
     * call only, and the code from the {@code new} to the call is entered at the {@code new} alone, so that each object
     * is the receiver of one call at most.
     *
     * @param kind the kind of the edge
     * @param call the call of the edge
     * @param callee the method of the edge
     * @return whether the call passes such an object
     */
    static boolean isFresh(final CallKind kind, final Invoke call, final JMethod callee) {
        if (kind == CallKind.OTHER
                || call.isDynamic()
                || !(call.getInvokeExp() instanceof InvokeInstanceExp exp)
                || !call.getMethodRef().getSubsignature().equals(callee.getSubsignature())
                || exp.getArgs().contains(exp.getBase())) {
            return false;
        }
        final IR ir = call.getContainer().getIR();
        final Var receiver = exp.getBase();
        final New made = made(ir, receiver, callee.getDeclaringClass());
        return made != null
                && made.getIndex() < call.getIndex()
                && ir.stmts()
                        .filter(stmt -> stmt.getUses().contains(receiver))
                        .allMatch(stmt -> stmt.equals(call) || constructs(stmt, receiver))
                && !isEntered(ir, made.getIndex(), call.getIndex());
    }

    /** The single definition of a variable, if it makes an object of exactly a class; else null. */
    private static @Nullable New made(final IR ir, final Var variable, final JClass type) {
        final List<Stmt> definitions = definitions(ir, variable);
        return !ir.isParam(variable)
                        && !variable.equals(ir.getThis())
                        && definitions.size() == 1
                        && definitions.getFirst() instanceof New made
                        && made.getRValue() instanceof NewInstance instance
                        && instance.getType().getJClass().equals(type)
                ? made
                : null;
    }

    private static List<Stmt> definitions(final IR ir, final Var variable) {
        return ir.stmts()
                .filter(stmt -> stmt.getDef().filter(variable::equals).isPresent())
                .toList();
    }

    /** Whether a statement is the call of a constructor on a variable that does not pass the variable's object itself. */
    private static boolean constructs(final Stmt stmt, final Var variable) {
        return stmt instanceof Invoke invoke
                && invoke.getInvokeExp() instanceof InvokeSpecial special
                && special.getMethodRef().getName().equals("<init>")
                && special.getBase().equals(variable)
                && !special.getArgs().contains(variable);
    }

    /** The targets of a jump; those of a switch leave its default out. */
    private static Stream<Stmt> targets(final JumpStmt jump) {
        return jump instanceof SwitchStmt choice
                ? Stream.concat(choice.getTargets().stream(), Stream.of(choice.getDefaultTarget()))
                : jump.getTargets().stream();
    }

    /**
     * Whether a jump or an exception handler enters the statements after {@code from}, up to {@code to}. A handler is
     * known by its {@link Catch}: the exception table of the body lacks some ranges that end with the code.
     */
    private static boolean isEntered(final IR ir, final int from, final int to) {
        return ir.stmts()
                        .filter(JumpStmt.class::isInstance)
                        .flatMap(stmt -> targets((JumpStmt) stmt))
                        .anyMatch(target -> target.getIndex() > from && target.getIndex() <= to)
                || ir.stmts()
                        .filter(Catch.class::isInstance)
                        .anyMatch(handler -> handler.getIndex() > from && handler.getIndex() <= to);
    }

    /** The statements that may run before one of some statements, and these themselves. */
    private static Set<Stmt> before(final IR ir, final List<? extends Stmt> ends) {
        final List<Stmt> stmts = ir.getStmts();
        final Set<Stmt> found = new HashSet<>(ends);
        final Deque<Stmt> pending = new ArrayDeque<>(ends);
        while (!pending.isEmpty()) {
            final Stmt next = pending.pop();
            for (final Stmt stmt : stmts) {
                if (mayRunNext(stmt, next) && found.add(stmt)) {
                    pending.push(stmt);
                }
            }
        }
        return found;
    }

    /**
     * Whether a statement may run right after another: the following one, a jump's target or a handler. A handler counts
     * as one of every statement, as the exception table of the body lacks some ranges that end with the code.
     */
    private static boolean mayRunNext(final Stmt stmt, final Stmt next) {
        return next instanceof Catch
                || (stmt.canFallThrough() && stmt.getIndex() + 1 == next.getIndex())
                || (stmt instanceof JumpStmt jump && targets(jump).anyMatch(next::equals));
    }

    /**
     * Whether every class and interface above the class has a class file. Without one the program shows neither what its
     * constructor does nor which method a call on an object of the class runs.
     */
    private boolean isWhole() {
        final Set<JClass> seen = new HashSet<>(Set.of(this.type));
        final Deque<JClass> pending = new ArrayDeque<>(seen);
        while (!pending.isEmpty()) {
            final JClass next = pending.pop();
            if (next.isPhantom()) {
                return false;
            }
            Stream.concat(Stream.ofNullable(next.getSuperClass()), next.getInterfaces().stream())
                    .filter(seen::add)
                    .forEach(pending::push);
        }
        return true;
    }

    /** Whether the virtual machine hands the objects of the class to a finalizer thread. */
    private boolean hasFinalizer() {
        for (JClass declaring = this.type; declaring != null; declaring = declaring.getSuperClass()) {
            if (!declaring.getName().equals(OBJECT)
                    && declaring.getDeclaredMethods().stream()
                            .anyMatch(method -> method.getName().equals("finalize") && method.getParamCount() == 0)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a method, run on an object of exactly the class, passes the object to nobody. */
    private boolean keptBy(final JMethod method) {
        if (method.isAbstract() || method.isNative()) {
            return false;
        }
        if (!this.read.add(method)) {
            // Read, or being read further up: what it does with the object is judged there.
            return true;
        }
        final IR ir = method.getIR();
        final Var receiver = ir.getThis();
        return receiver != null && ir.stmts().allMatch(stmt -> this.keptAt(receiver, stmt));
    }

    /**
     * Whether a statement passes {@code this} to nobody: it does not use it, reads or writes a field of it (and does not
     * store {@code this} itself), or calls a method on it that keeps it. Every other use counts as passing it on.
     */
    private boolean keptAt(final Var receiver, final Stmt stmt) {
        if (stmt.getDef().filter(receiver::equals).isPresent()) {
            return false;
        }
        if (!stmt.getUses().contains(receiver) || stmt instanceof LoadField) {
            return true;
        }
        if (stmt instanceof StoreField store) {
            return !store.getRValue().equals(receiver);
        }
        return stmt instanceof Invoke invoke
                && invoke.getInvokeExp() instanceof InvokeInstanceExp exp
                && exp.getBase().equals(receiver)
                && !exp.getArgs().contains(receiver)
                && this.keptByCallee(invoke, exp);
    }

    /**
     * Whether the method a call on {@code this} runs passes the object to nobody. An {@code invokespecial} that names
     * another class than the caller's own or its direct superclass is not read: the virtual machine looks such a method
     * up from the direct superclass, not from the class named (JVMS 6.5 {@code invokespecial}).
     */
    private boolean keptByCallee(final Invoke invoke, final InvokeInstanceExp exp) {
        final JClass caller = invoke.getContainer().getDeclaringClass();
        final JClass named = invoke.getMethodRef().getDeclaringClass();
        if (exp instanceof InvokeSpecial && !named.equals(caller) && !named.equals(caller.getSuperClass())) {
            return false;
        }
        final JMethod callee = exp instanceof InvokeSpecial
                ? invoke.getMethodRef().resolveNullable()
                : this.hierarchy.dispatch(this.type, invoke.getMethodRef());
        return callee != null && this.keptBy(callee);
    }
}
