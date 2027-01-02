package pascal.taie.analysis.pta.core.cs.element;

import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.ir.stmt.Invoke;

/**
 * Context-sensitive elements built without a solver, for the tests of a context selector. The analysis creates them
 * through its {@code CSManager} only; their constructors are package-private, so this class lives in their package.
 */
public final class ContextSensitiveElements {

    private ContextSensitiveElements() {}

    /**
     * Returns a call site under a context, with no container method.
     *
     * @param callSite the call site
     * @param context the context of the call site
     * @return the context-sensitive call site
     */
    public static CSCallSite callSite(final Invoke callSite, final Context context) {
        return new CSCallSite(callSite, context, null);
    }

    /**
     * Returns an object under a heap context.
     *
     * @param obj the object
     * @param heapContext the heap context of the object
     * @return the context-sensitive object
     */
    public static CSObj obj(final Obj obj, final Context heapContext) {
        return new CSObj(obj, heapContext, 0);
    }
}
