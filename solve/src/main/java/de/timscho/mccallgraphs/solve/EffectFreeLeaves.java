package de.timscho.mccallgraphs.solve;

import pascal.taie.ir.stmt.AssignLiteral;
import pascal.taie.ir.stmt.Binary;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Catch;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.Goto;
import pascal.taie.ir.stmt.If;
import pascal.taie.ir.stmt.InstanceOf;
import pascal.taie.ir.stmt.LoadArray;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.Monitor;
import pascal.taie.ir.stmt.Nop;
import pascal.taie.ir.stmt.Return;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.SwitchStmt;
import pascal.taie.ir.stmt.Unary;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.PrimitiveType;
import pascal.taie.language.type.Type;
import pascal.taie.language.type.VoidType;

/**
 * The methods whose pointers have no edge out of the method (effect-free leaves): the scope selector of
 * {@code cs:k-scopeHybrid} analyses them once under the empty context instead of once per receiver object or call
 * site, which gives every call graph answer read per method exactly as before.
 *
 * <p>A method is an effect-free leaf when it has a body (neither abstract nor native), returns a primitive value or
 * nothing, and its IR holds only statements of these kinds: {@link Copy}, {@link Cast}, {@link LoadField} (instance
 * and static), {@link LoadArray}, {@link AssignLiteral}, {@link Binary}, {@link Unary} (negation and array length),
 * {@link InstanceOf}, {@link If}, a switch ({@link SwitchStmt}), {@link Goto}, {@link Nop}, {@link Return},
 * {@link Monitor} and {@link Catch}. Any other statement (a call of any kind, invokedynamic included, an allocation, a
 * store to an instance field, a static field or an array, a throw, a phi) makes it no leaf.
 *
 * <p>Why the empty context changes no answer per method. The pointer analysis moves objects along edges of the pointer
 * flow graph, and a context only splits a method's pointers into one copy per context. The statements above only add
 * edges into the method's own variables: a copy, a cast, a load of a field or an array element, a literal object. No
 * edge leaves the method: there is no return edge (the return value is primitive, so it holds no object; the profile
 * propagates reference types only, {@code propagate-types: [reference]}, so the analysis adds no edge for it), no store
 * (into a field, a static field or an array element), no argument of a call, no thrown object and no call edge. So the
 * objects that reach the method's variables under one merged context, the union of what each separate context would
 * receive, flow nowhere else, and every other pointer of the program holds the same objects as before. A call graph
 * edge is selected by the objects of a receiver variable: the method makes none, and no other method's receivers
 * change, so the method-level edges, the reached methods, the passages and the unresolved sites are the same. The
 * method is a leaf under every context, so a walk over the context-qualified edges reaches the same methods from it as
 * before: none. Only the context-qualified rows change: the method's one node {@code m@[]} replaces its nodes
 * {@code m@[receiver]} (or {@code m@[site]}), and each call site has one edge to it per caller context.
 *
 * <p>The analysis plugins see the same: a plugin that models statements keys on an allocation or a call (the lambda,
 * object methods, var handle, no server and native models, the reflection and serialization models), which a leaf has
 * none of; a plugin that reads a call edge's callee context only passes values into the callee (the lambda and
 * reflection models' arguments, and a return value, which is primitive here) or reads its thrown objects (none).
 */
public final class EffectFreeLeaves {

    private EffectFreeLeaves() {}

    /**
     * Returns whether a method is an effect-free leaf: a body, a primitive or void return type, and only the statement
     * kinds of this class's rule.
     *
     * @param method the method
     * @return whether no pointer of the method has an edge out of it
     */
    public static boolean isEffectFreeLeaf(final JMethod method) {
        if (method.isAbstract() || method.isNative() || !returnsNoObject(method.getReturnType())) {
            return false;
        }
        for (final Stmt stmt : method.getIR().getStmts()) {
            if (!isLocal(stmt)) {
                return false;
            }
        }
        return true;
    }

    private static boolean returnsNoObject(final Type type) {
        return type instanceof PrimitiveType || type == VoidType.VOID;
    }

    /** Whether a statement adds edges only into the method's own variables, or none. */
    private static boolean isLocal(final Stmt stmt) {
        return isLocalAssignment(stmt) || isControl(stmt);
    }

    /** Whether a statement assigns a local variable from the method's variables, a field, an element or a literal. */
    private static boolean isLocalAssignment(final Stmt stmt) {
        return stmt instanceof Copy
                || stmt instanceof Cast
                || stmt instanceof LoadField
                || stmt instanceof LoadArray
                || stmt instanceof AssignLiteral
                || stmt instanceof Binary
                || stmt instanceof Unary
                || stmt instanceof InstanceOf;
    }

    /** Whether a statement only steers control, returns, locks or binds a caught exception. */
    private static boolean isControl(final Stmt stmt) {
        return stmt instanceof If
                || stmt instanceof SwitchStmt
                || stmt instanceof Goto
                || stmt instanceof Nop
                || stmt instanceof Return
                || stmt instanceof Monitor
                || stmt instanceof Catch;
    }
}
