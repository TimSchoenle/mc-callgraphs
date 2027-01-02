package de.timscho.mccallgraphs.solve;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.ConditionExp;
import pascal.taie.ir.exp.InstanceOfExp;
import pascal.taie.ir.exp.IntLiteral;
import pascal.taie.ir.exp.LValue;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.proginfo.ExceptionEntry;
import pascal.taie.ir.stmt.AssignStmt;
import pascal.taie.ir.stmt.If;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.JumpStmt;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.SwitchStmt;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.Type;
import pascal.taie.language.type.TypeSystem;

/**
 * The call sites of a method that no execution the analysis sees reaches because an {@code instanceof} test that guards them is false
 * at the analysis' fixpoint: {@code b = x instanceof T} is false when {@code x} points to no object whose type is a
 * subtype of {@code T}, and also when {@code x} is null, so every branch that needs {@code b} to be true never runs.
 * This is the shape javac gives {@code if (level instanceof ServerLevel serverLevel) { ... }}: the cast after the test
 * and every call in the branch are dead when no object of {@code ServerLevel} reaches {@code level}.
 *
 * <p>The rule trusts the points-to sets, which miss objects (a class named at run time, a service provider, a native
 * result), so its sites are no proof and the graph's reader does not prune them. It is narrower than that trust: a test counts as
 * false only when its operand points to at least one object (a value the analysis sees no object of at all may come
 * from code it does not model), none of them of the tested type, the tested type is a class the program declares, and
 * every type of those objects is known. A test result variable counts only when it is no parameter and every
 * definition of it is such a test. A branch is cut only where an {@code if} compares that variable with an integer
 * constant or with another such variable, so its outcome follows from the value 0. The dead sites are then the calls
 * the method's control flow does not reach from its first statement without the cut edges: a statement continues to
 * the next one when it can fall through, to each jump target, and to the handler of each exception entry whose range
 * holds it, its bounds both counted.
 */
final class FalseInstanceOf {

    private FalseInstanceOf() {}

    /**
     * Returns the calls of a method body that no execution the analysis sees reaches under the false {@code instanceof} tests.
     *
     * @param ir the method body
     * @param result the pointers of the analysis at the fixpoint, read under every context of a variable
     * @param types the type system of the analysed program
     * @return the calls behind false tests; empty if the body holds no false test that decides a branch
     */
    static Set<Invoke> deadCalls(final IR ir, final CSManager result, final TypeSystem types) {
        final Set<Var> falseTests = falseTestResults(ir, result, types);
        if (falseTests.isEmpty()) {
            return Set.of();
        }
        final List<Stmt> stmts = ir.getStmts();
        final Branch[] branches = new Branch[stmts.size()];
        boolean decided = false;
        for (final Stmt stmt : stmts) {
            if (stmt instanceof If test) {
                final Branch branch = outcome(test.getCondition(), falseTests);
                branches[stmt.getIndex()] = branch;
                decided |= branch != Branch.BOTH;
            }
        }
        if (!decided) {
            return Set.of();
        }
        final BitSet reached = reached(ir, branches);
        final Set<Invoke> dead = new HashSet<>();
        for (final Stmt stmt : stmts) {
            if (stmt instanceof Invoke invoke && !reached.get(stmt.getIndex())) {
                dead.add(invoke);
            }
        }
        return dead;
    }

    /** Which edges of an {@code if} can be taken. */
    private enum Branch {
        /** Both: its outcome is not decided. */
        BOTH,
        /** Only the jump to its target: its condition always holds. */
        JUMP,
        /** Only the fall-through: its condition never holds. */
        FALL
    }

    /**
     * The variables of a body that always hold 0: not a parameter or {@code this}, and every definition a false test.
     */
    private static Set<Var> falseTestResults(final IR ir, final CSManager result, final TypeSystem types) {
        final Set<Var> candidates = new HashSet<>();
        final Set<Var> spoiled = new HashSet<>();
        for (final Stmt stmt : ir.getStmts()) {
            final LValue def = stmt.getDef().orElse(null);
            if (def instanceof Var variable) {
                if (stmt instanceof AssignStmt<?, ?> assign
                        && assign.getRValue() instanceof InstanceOfExp test
                        && isFalse(test, result, types)) {
                    candidates.add(variable);
                } else {
                    spoiled.add(variable);
                }
            }
        }
        candidates.removeAll(spoiled);
        candidates.removeIf(ir::isThisOrParam);
        return candidates;
    }

    /**
     * Whether a test is false on every value its operand can hold: the operand points to at least one object, the tested
     * type is a declared class, and no object is of a subtype of it or of a type the program does not declare.
     */
    private static boolean isFalse(final InstanceOfExp test, final CSManager result, final TypeSystem types) {
        if (!(test.getCheckedType() instanceof ClassType checked) || !isDecidable(checked, types)) {
            return false;
        }
        boolean pointsToObject = false;
        for (final CSVar variable : result.getCSVarsOf(test.getValue())) {
            final @Nullable PointsToSet objects = variable.getPointsToSet();
            if (objects == null) {
                continue;
            }
            for (final CSObj object : objects) {
                if (!isOutside(object, checked, types)) {
                    return false;
                }
                pointsToObject = true;
            }
        }
        return pointsToObject;
    }

    /**
     * Whether a test of a class can be decided by the objects its operand points to. Not for an interface (a lambda's
     * hidden class may implement marker interfaces the model does not give it), a phantom class or one with a phantom
     * ancestor, and a Throwable: the analysis does not model implicit or native exceptions.
     */
    private static boolean isDecidable(final ClassType checked, final TypeSystem types) {
        final pascal.taie.language.classes.@Nullable JClass declared = checked.getJClass();
        return declared != null
                && !declared.isInterface()
                && !hasPhantomAncestor(declared)
                && !types.isSubtype(types.throwableType(), checked);
    }

    /**
     * Whether an object is known to be of no subtype of the tested class: a real object, or an entry receiver, of a
     * type whose subtyping is known.
     */
    private static boolean isOutside(final CSObj object, final ClassType checked, final TypeSystem types) {
        // A mock object other than an entry receiver (a parameter's or the thread model's) stands for a value of any
        // subtype of its type, so it decides nothing; an entry receiver is made per concrete class.
        if (object.getObject() instanceof MockObj mock && !CallGraphEntries.isReceiver(mock)) {
            return false;
        }
        final Type type = object.getObject().getType();
        return type != null && hasKnownSubtyping(type) && !types.isSubtype(checked, type);
    }

    /** Whether the subtyping of a type is known: no class type, or a declared class with no phantom ancestor. */
    private static boolean hasKnownSubtyping(final Type type) {
        return !(type instanceof ClassType declared)
                || (declared.getJClass() != null && !hasPhantomAncestor(declared.getJClass()));
    }

    /** Whether a class, or any of its superclasses or superinterfaces, is phantom: its subtyping is then unknown. */
    private static boolean hasPhantomAncestor(final pascal.taie.language.classes.JClass type) {
        if (type.isPhantom()) {
            return true;
        }
        final pascal.taie.language.classes.@Nullable JClass parent = type.getSuperClass();
        if (parent != null && hasPhantomAncestor(parent)) {
            return true;
        }
        for (final pascal.taie.language.classes.JClass implemented : type.getInterfaces()) {
            if (hasPhantomAncestor(implemented)) {
                return true;
            }
        }
        return false;
    }

    /** The edges of an {@code if} that can be taken when each of the given variables holds 0. */
    private static Branch outcome(final ConditionExp condition, final Set<Var> falseTests) {
        final Integer left = zeroOrConstant(condition.getOperand1(), falseTests);
        final Integer right = zeroOrConstant(condition.getOperand2(), falseTests);
        final boolean testFirst = falseTests.contains(condition.getOperand1());
        final boolean testSecond = falseTests.contains(condition.getOperand2());
        if (left == null || right == null || (!testFirst && !testSecond)) {
            return Branch.BOTH;
        }
        final boolean holds = switch (condition.getOperator()) {
            case EQ -> left.intValue() == right.intValue();
            case NE -> left.intValue() != right.intValue();
            case LT -> left < right;
            case GT -> left > right;
            case LE -> left <= right;
            case GE -> left >= right;
        };
        return holds ? Branch.JUMP : Branch.FALL;
    }

    /** 0 for a variable of a false test, the value of an integer constant variable, else null. */
    private static @Nullable Integer zeroOrConstant(final Var operand, final Set<Var> falseTests) {
        if (falseTests.contains(operand)) {
            return 0;
        }
        if (operand.isConst() && operand.getConstValue() instanceof IntLiteral literal) {
            return literal.getValue();
        }
        return null;
    }

    /** The statements reachable from the first one when the decided edges of the branches are cut. */
    private static BitSet reached(final IR ir, final Branch[] branches) {
        final List<Stmt> stmts = ir.getStmts();
        final BitSet reached = new BitSet(stmts.size());
        final Deque<Stmt> work = new ArrayDeque<>();
        if (!stmts.isEmpty()) {
            reached.set(0);
            work.add(stmts.get(0));
        }
        final List<ExceptionEntry> entries = ir.getExceptionEntries();
        while (!work.isEmpty()) {
            final Stmt stmt = work.poll();
            final Branch branch = branches[stmt.getIndex()] == null ? Branch.BOTH : branches[stmt.getIndex()];
            visitFlow(stmt, branch, stmts, reached, work);
            visitHandlers(stmt.getIndex(), entries, reached, work);
        }
        return reached;
    }

    /** Visits the statements a statement passes control to: the next one, its jump targets and its default target. */
    private static void visitFlow(
            final Stmt stmt,
            final Branch branch,
            final List<Stmt> stmts,
            final BitSet reached,
            final Deque<Stmt> work) {
        final int index = stmt.getIndex();
        if (stmt.canFallThrough() && branch != Branch.JUMP && index + 1 < stmts.size()) {
            visit(stmts.get(index + 1), reached, work);
        }
        if (stmt instanceof JumpStmt jump && branch != Branch.FALL) {
            jump.getTargets().forEach(target -> visit(target, reached, work));
        }
        if (stmt instanceof SwitchStmt choice) {
            // Tai-e's switch lists its case targets only; the default target is apart.
            visit(choice.getDefaultTarget(), reached, work);
        }
    }

    /** Visits the handler of each exception entry whose range holds a statement, its bounds both counted. */
    private static void visitHandlers(
            final int index, final List<ExceptionEntry> entries, final BitSet reached, final Deque<Stmt> work) {
        for (final ExceptionEntry entry : entries) {
            if (entry.start().getIndex() <= index && index <= entry.end().getIndex()) {
                visit(entry.handler(), reached, work);
            }
        }
    }

    private static void visit(final Stmt stmt, final BitSet reached, final Deque<Stmt> work) {
        if (!reached.get(stmt.getIndex())) {
            reached.set(stmt.getIndex());
            work.add(stmt);
        }
    }
}
