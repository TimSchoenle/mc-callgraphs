package pascal.taie.analysis.pta.core.cs.selector;

import de.timscho.mccallgraphs.solve.ClientMethods;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.context.LambdaCreation;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.language.classes.JMethod;

/**
 * The contexts of {@link KHybridSelector} for the methods of the client jar's classes only, selected by the analysis
 * option {@code cs:k-clientHybrid} of a run under {@code CallGraphRun}. A method of the JDK or a library (which the
 * analysis counts as an application class when it is on {@code -cp}) is analysed once under the empty context, and an
 * object allocated outside the client has the empty heap context (which matters only with a heap limit above 0), so a
 * full analysis spends its contexts on the client's code.
 *
 * <p>The class lives in the analysis's selector package because the analysis's {@code ContextSelectorFactory} loads the
 * selector of a variant {@code k-kind} by the name {@code K<Kind>Selector} in this package, with a constructor taking
 * the context limit and the heap context limit.
 */
public final class KClientHybridSelector implements ContextSelector {

    private final ContextSelector selective;

    /**
     * Creates the selector for the client jar of the running analysis.
     *
     * @param limit the limit of a method context
     * @param heapLimit the limit of a heap context
     */
    public KClientHybridSelector(final int limit, final int heapLimit) {
        final Predicate<JMethod> client = ClientMethods.ofRunningAnalysis();
        this.selective = new SelectiveSelector(
                new KHybridSelector(limit, heapLimit),
                client,
                obj -> obj.getContainerMethod().filter(client).isPresent());
    }

    @Override
    public Context getEmptyContext() {
        return this.selective.getEmptyContext();
    }

    @Override
    public Context selectContext(final CSCallSite callSite, final JMethod callee) {
        return this.selective.selectContext(callSite, callee);
    }

    @Override
    public Context selectContext(final CSCallSite callSite, final CSObj recv, final JMethod callee) {
        return this.selective.selectContext(callSite, recv, callee);
    }

    @Override
    public Context selectHeapContext(final CSMethod method, final Obj obj) {
        return this.selective.selectHeapContext(method, obj);
    }

    /**
     * Returns the answer of the selective selector, which chooses between {@link KHybridSelector} and the empty context
     * by the callee alone.
     *
     * @return whether the context of an instance call is independent of its call site
     */
    @Override
    public boolean isInstanceContextCallSiteFree() {
        return this.selective.isInstanceContextCallSiteFree();
    }

    /**
     * Returns the answer of the selective selector: the creation context of a client method under limit 1 and heap
     * limit 0, none otherwise.
     *
     * @param creation the creation of the lambda objects
     * @param callee the lambda body
     * @return the creation context, or {@code null} if the body has none
     */
    @Override
    public @Nullable Context selectLambdaBodyContext(final LambdaCreation creation, final JMethod callee) {
        return this.selective.selectLambdaBodyContext(creation, callee);
    }
}
