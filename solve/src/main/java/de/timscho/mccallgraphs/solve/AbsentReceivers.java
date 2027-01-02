package de.timscho.mccallgraphs.solve;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.InstanceFieldAccess;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.NullLiteral;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.AssignLiteral;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadArray;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.NullType;
import pascal.taie.language.type.Type;

/**
 * The proof that a call without targets never runs, read from the caller's own body: no object can be its receiver. A
 * call the analysis merely found no receiver for is no such call, as the analysis misses objects (a class named at run
 * time, a service provider, a native result).
 *
 * <p>The proof rests on the premises behind {@link InstancelessClasses} (no server object exists in the session, every
 * level is client-side, the further classes the profile names) and on the local flow of one body, never on a fact of the
 * solved graph. So no gap of the graph makes a wrong proof: not a missing caller, not a missing object, and not a field
 * written by reflection, a {@code VarHandle}, {@code Unsafe} or native code, as no value of a field or a parameter is
 * followed, only its declared type is read. Every declared type that counts is a class, never an interface: the
 * verifier lets no object of another class into such a value.
 *
 * <p>A call is proved when every value that flows to its receiver inside the body is {@code null}, has a declared type
 * without an instance, or is read from, or returned by a call on, a value for which the same holds (that instruction
 * throws first).
 */
final class AbsentReceivers {

    private final Set<String> instanceless;

    /**
     * Creates the proof.
     *
     * @param instanceless the internal names of the classes without an instance ({@link InstancelessClasses}); with
     *     none, only a receiver that is always {@code null} is proved
     */
    AbsentReceivers(final Set<String> instanceless) {
        this.instanceless = Set.copyOf(instanceless);
    }

    /**
     * Returns whether no object can be the receiver of a call.
     *
     * @param call a call of a method's own body
     * @return true if the call never runs a method; false for every call without a receiver
     */
    boolean proves(final Invoke call) {
        if (!(call.getInvokeExp() instanceof InvokeInstanceExp instance)) {
            return false;
        }
        return this.holdsNoObject(instance.getBase(), call.getContainer().getIR());
    }

    /** Whether the local flow brings no object to a variable: a walk back from it meets no source of one. */
    private boolean holdsNoObject(final Var variable, final IR body) {
        final Set<Var> seen = new HashSet<>();
        final Deque<Var> open = new ArrayDeque<>();
        seen.add(variable);
        open.add(variable);
        while (!open.isEmpty()) {
            final Var next = open.remove();
            if (next.getType() instanceof NullType || this.hasNoInstance(next.getType())) {
                continue;
            }
            final List<Var> sources = sources(next, body);
            if (sources == null) {
                return false;
            }
            sources.stream().filter(seen::add).forEach(open::add);
        }
        return true;
    }

    /**
     * The variables without whose object no definition of a variable gives one; none if every definition is the null
     * literal. Null if an object may come from elsewhere: the variable is {@code this} or a parameter, has no
     * definition in the body, or one that may give an object of its own.
     */
    private static @Nullable List<Var> sources(final Var variable, final IR body) {
        if (variable.equals(body.getThis()) || body.getParams().contains(variable)) {
            return null;
        }
        final List<Stmt> definitions = body.stmts()
                .filter(stmt -> variable.equals(stmt.getDef().orElse(null)))
                .toList();
        if (definitions.isEmpty()) {
            return null;
        }
        final List<Var> sources = new ArrayList<>();
        for (final Stmt definition : definitions) {
            if (definition instanceof AssignLiteral literal && literal.getRValue() instanceof NullLiteral) {
                continue;
            }
            final Var source = source(definition);
            if (source == null) {
                return null;
            }
            sources.add(source);
        }
        return sources;
    }

    /**
     * The variable without whose object a definition gives none: the value copied or cast, or the object read from or
     * called on. Null if the definition may give an object of its own.
     */
    private static @Nullable Var source(final Stmt definition) {
        if (definition instanceof Copy copy) {
            return copy.getRValue();
        }
        if (definition instanceof Cast cast) {
            return cast.getRValue().getValue();
        }
        if (definition instanceof LoadArray load) {
            return load.getRValue().getBase();
        }
        if (definition instanceof LoadField load && load.getFieldAccess() instanceof InstanceFieldAccess access) {
            return access.getBase();
        }
        if (definition instanceof Invoke call && call.getInvokeExp() instanceof InvokeInstanceExp instance) {
            return instance.getBase();
        }
        return null;
    }

    private boolean hasNoInstance(final Type type) {
        return type instanceof ClassType known
                && this.instanceless.contains(known.getName().replace('.', '/'));
    }
}
