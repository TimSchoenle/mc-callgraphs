package de.timscho.mccallgraphs.solve;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.ClassLiteral;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.StringLiteral;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.AssignLiteral;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.Stmt;

/**
 * Whether a body itself shows which class, method or constructor a reflective call of it uses: the call's receiver comes
 * on every path from a class literal, or from a look-up by a literal name that the analysis answered. Then the targets
 * the analysis has are all. A receiver from a parameter, a field, another method's result or a look-up by a computed name
 * may be one whose look-up the analysis answered only in part, so such a call has at least the targets it has.
 */
final class ReflectiveOrigins {

    private static final Set<String> MEMBER_LOOKUPS =
            Set.of("getMethod", "getDeclaredMethod", "getConstructor", "getDeclaredConstructor");

    /** The calls the analysis does not wholly know. */
    private final Set<Invoke> open;

    private final Set<Stmt> followed = new HashSet<>();

    private ReflectiveOrigins(final Set<Invoke> open) {
        this.open = open;
    }

    /** Whether a call runs a method or constructor its receiver names. */
    static boolean isAction(final Invoke call) {
        if (call.isDynamic() || !(call.getInvokeExp() instanceof InvokeInstanceExp)) {
            return false;
        }
        final String owner = call.getMethodRef().getDeclaringClass().getName();
        return switch (call.getMethodRef().getName()) {
            case "invoke" -> owner.equals("java.lang.reflect.Method");
            case "newInstance" -> owner.equals("java.lang.Class") || owner.equals("java.lang.reflect.Constructor");
            default -> false;
        };
    }

    /** Whether the body of a reflective call shows its receiver, given the calls the analysis does not wholly know. */
    static boolean isShown(final Invoke action, final Set<Invoke> open) {
        return new ReflectiveOrigins(open).isShown(base(action), action);
    }

    private boolean isShown(final Var variable, final Stmt at) {
        if (variable.isConst()) {
            return variable.getConstValue() instanceof ClassLiteral || StreamFilledObjects.isNull(variable);
        }
        final IR ir = variable.getMethod().getIR();
        if (StreamFilledObjects.reaches(ir, 0, variable, at.getIndex())) {
            return false;
        }
        final List<Stmt> definitions = StreamFilledObjects.reaching(ir, variable, at);
        return definitions.stream().allMatch(this::isShownBy);
    }

    private boolean isShownBy(final Stmt definition) {
        if (!this.followed.add(definition)) {
            return true;
        }
        return switch (definition) {
            case final Copy copy -> this.isShown(copy.getRValue(), definition);
            case final Cast cast -> this.isShown(cast.getRValue().getValue(), definition);
            case final AssignLiteral literal ->
                literal.getRValue() instanceof ClassLiteral || StreamFilledObjects.isNull(literal.getLValue());
            case final Invoke call -> this.isAnswered(call);
            default -> false;
        };
    }

    /** Whether a call is a look-up by a literal name, on a class the body shows, that the analysis knows wholly. */
    private boolean isAnswered(final Invoke call) {
        if (call.isDynamic()
                || this.open.contains(call)
                || !call.getMethodRef().getDeclaringClass().getName().equals("java.lang.Class")) {
            return false;
        }
        final String name = call.getMethodRef().getName();
        if (name.equals("forName")) {
            return isText(call.getInvokeExp().getArg(0));
        }
        return MEMBER_LOOKUPS.contains(name)
                && (name.endsWith("Constructor") || isText(call.getInvokeExp().getArg(0)))
                && this.isShown(base(call), call);
    }

    private static boolean isText(final Var argument) {
        return argument.isConst() && argument.getConstValue() instanceof StringLiteral;
    }

    private static Var base(final Invoke call) {
        return ((InvokeInstanceExp) call.getInvokeExp()).getBase();
    }
}
