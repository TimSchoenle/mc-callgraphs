package pascal.taie.frontend.java.ir;

import java.util.BitSet;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.language.classes.JMethod;

/** Short names for Tai-e's bytecode index and mark; an inserted cast has no index, as before. */
public final class BytecodeIndexes {
    private BytecodeIndexes() {}

    public static BitSet addedCasts(final JMethod method) {
        final BitSet added = new BitSet();
        method.getIR()
                .stmts()
                .filter(s -> s instanceof Cast cast && cast.isInserted())
                .forEach(s -> added.set(s.getIndex()));
        return added;
    }

    public static int[] of(final JMethod method) {
        return method.getIR()
                .stmts()
                .mapToInt(s -> s instanceof Cast cast && cast.isInserted() ? -1 : s.getBytecodeIndex())
                .toArray();
    }
}
