package pascal.taie.frontend.java.ir;

import java.util.BitSet;
import pascal.taie.ir.IR;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.language.classes.JMethod;

/** Short names for Tai-e's bytecode index and mark; an inserted cast has no index, as before. */
public final class BytecodeIndexes {
    private BytecodeIndexes() {}

    public static BitSet addedCasts(final IR ir) {
        final BitSet added = new BitSet();
        ir.stmts().filter(s -> s instanceof Cast cast && cast.isInserted()).forEach(s -> added.set(s.getIndex()));
        return added;
    }

    public static int[] of(final JMethod method) {
        return of(method.getIR());
    }

    public static int[] of(final IR ir) {
        return ir.stmts()
                .mapToInt(s -> s instanceof Cast cast && cast.isInserted() ? -1 : s.getBytecodeIndex())
                .toArray();
    }
}
