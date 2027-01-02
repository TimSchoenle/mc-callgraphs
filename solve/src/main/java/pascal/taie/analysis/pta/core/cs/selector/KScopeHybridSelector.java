package pascal.taie.analysis.pta.core.cs.selector;

import de.timscho.mccallgraphs.solve.ClientMethods;
import de.timscho.mccallgraphs.solve.EffectFreeLeaves;
import java.util.IdentityHashMap;
import java.util.Optional;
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
 * The contexts of {@link KHybridSelector} for the methods of the client jar's classes inside the run's fingerprint
 * scopes only, selected by the analysis option {@code cs:k-scopeHybrid} of a run under {@code CallGraphRun}. Every other
 * method (the rest of the client, the JDK and the libraries) is analysed once under the empty context, and an object
 * allocated outside those methods has the empty heap context, so a full analysis spends its contexts where the
 * fingerprint walks read the graph. A context only splits a method's analysis, so the graph has a subset of the edges
 * of the context-insensitive one and a superset of those of {@link KClientHybridSelector}.
 *
 * <p>When the run's option {@code context-classes} names further classes (internal name prefixes of any analysed class,
 * the JDK's and the libraries' too), their methods outside the scopes get the contexts of {@link KCallSelector}: each
 * call of such a method is analysed under its call site (appended to the caller's context), so a helper that would
 * merge every caller keeps them apart. Call sites, not receiver objects: on the measured fixtures the call sites
 * removed more context-insensitive edges with far fewer contexts. The graph is then still a subset of the
 * context-insensitive one, but no longer a superset of the {@link KClientHybridSelector} one.
 *
 * <p>The run's option {@code context-library-callbacks:true} adds the library callback callers
 * ({@code LibraryCallbacks}: library methods that dispatch on a functional or client-subtyped receiver or parameter, read
 * from their code) to the further context classes' methods: each call of {@code Optional#ifPresent} is then analysed
 * under its call site, so the consumers one client site passes in are not dispatched for another site. Its value
 * {@code client-sites} limits these contexts to call sites in client methods: a callback caller called from library code
 * (another callback caller under its own context included) takes the empty context, so a library callback context is
 * never split again under another one and, at limit one, the contexts stay bounded by the client's call sites. A
 * method that is also in the further context classes keeps their contexts at every site.
 *
 * <p>An effect-free leaf ({@link EffectFreeLeaves}: a method whose pointers have no edge out of it, such as a getter
 * of a primitive field) is analysed under the empty context wherever it lies, in the scopes or in the further context
 * classes: a context would only split pointers that flow nowhere, so every answer per method is the same, and each
 * call site has one edge to the method per caller context instead of one per receiver object or call site. The choice
 * reads the callee alone and is resolved once per method.
 *
 * <p>The class lives in the analysis's selector package because the analysis's {@code ContextSelectorFactory} loads the
 * selector of a variant {@code k-kind} by the name {@code K<Kind>Selector} in this package, with a constructor taking
 * the context limit and the heap context limit.
 */
public final class KScopeHybridSelector implements ContextSelector {

    private final ContextSelector selective;

    /**
     * Creates the selector for the client jar, the fingerprint scopes and the further context classes of the running
     * analysis.
     *
     * @param limit the limit of a method context
     * @param heapLimit the limit of a heap context
     * @throws IllegalStateException if the run has no fingerprint scopes
     */
    public KScopeHybridSelector(final int limit, final int heapLimit) {
        final Predicate<JMethod> scoped = ClientMethods.inScopesOfRunningAnalysis();
        final Optional<Predicate<JMethod>> classes = ClientMethods.inContextClassesOfRunningAnalysis();
        final Optional<Predicate<JMethod>> callbacks = ClientMethods.libraryCallbacksOfRunningAnalysis();
        if (callbacks.isPresent() && ClientMethods.libraryCallbacksAtClientSitesOnly()) {
            this.selective = new ScopesAndCallSites(
                    limit,
                    heapLimit,
                    scoped,
                    classes.orElse(method -> false),
                    callbacks.get(),
                    ClientMethods.ofRunningAnalysis());
            return;
        }
        final Optional<Predicate<JMethod>> further = either(classes, callbacks);
        if (further.isEmpty()) {
            final CalleeKinds kinds = new CalleeKinds(scoped, method -> false, method -> false);
            this.selective = new SelectiveSelector(
                    new KHybridSelector(limit, heapLimit),
                    method -> kinds.of(method) == CalleeKind.SCOPED,
                    obj -> obj.getContainerMethod().filter(scoped).isPresent());
        } else {
            this.selective =
                    new ScopesAndCallSites(limit, heapLimit, scoped, further.get(), method -> false, method -> false);
        }
    }

    /** The methods either predicate selects, empty when neither is present; the named classes are tested first. */
    private static Optional<Predicate<JMethod>> either(
            final Optional<Predicate<JMethod>> first, final Optional<Predicate<JMethod>> second) {
        if (first.isEmpty()) {
            return second;
        }
        return second.isEmpty() ? first : Optional.of(first.get().or(second.get()));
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
     * Without further context classes or library callback callers the answer of the selective selector, which chooses
     * between {@link KHybridSelector} and the empty context by the callee alone; with them false, as a call-site context
     * of an instance call depends on its call site.
     *
     * @return whether the context of an instance call is independent of its call site
     */
    @Override
    public boolean isInstanceContextCallSiteFree() {
        return this.selective.isInstanceContextCallSiteFree();
    }

    /**
     * True exactly for a callee whose instance-call context does not read the receiver object: a callee under the empty
     * context (outside the scopes, the further context classes and the callback callers, or an effect-free leaf), a
     * callback caller under {@code client-sites} and a method of the further context classes, whose call-site context
     * reads the call site alone. False for a scoped method, whose hybrid context is the receiver object. Without
     * further context classes or library callback callers this is the selective selector's answer (the
     * empty context for a method outside the scopes, {@link KHybridSelector}'s default false otherwise).
     *
     * @param callSite the context-sensitive call site
     * @param callee the callee
     * @return whether the context of this instance call is the same for every receiver object
     */
    @Override
    public boolean isInstanceContextReceiverFree(final CSCallSite callSite, final JMethod callee) {
        return this.selective.isInstanceContextReceiverFree(callSite, callee);
    }

    /**
     * The creation context of a scoped body under limit 1 and heap limit 0 (the analysis option {@code
     * lambda-creation-contexts}), none for any other body: one under the empty context stays there, and one of the
     * further context classes keeps its call-site contexts.
     *
     * @param creation the creation of the lambda objects
     * @param callee the lambda body
     * @return the creation context, or {@code null} if the body has none
     */
    @Override
    public @Nullable Context selectLambdaBodyContext(final LambdaCreation creation, final JMethod callee) {
        return this.selective.selectLambdaBodyContext(creation, callee);
    }

    /** The contexts a callee takes. */
    private enum CalleeKind {
        /**
         * The empty context: outside the scopes, the further context classes and the callback callers, or an
         * effect-free leaf.
         */
        EMPTY,
        /** The hybrid contexts of a scoped client method. */
        SCOPED,
        /** The call-site contexts of a method of the further context classes outside the scopes. */
        FURTHER,
        /**
         * A library callback caller outside the scopes and the further context classes under the value
         * {@code client-sites} of {@code context-library-callbacks}: the call-site context at a call site in a client
         * method, the empty context at any other.
         */
        CALLBACK
    }

    /**
     * The kind of each callee, resolved once per method: the analysis selects a callee context per call edge, so the hot
     * path does one identity lookup instead of a class name lookup, a prefix scan and a walk over the callee's IR. The
     * analysis selects contexts on one thread.
     */
    private static final class CalleeKinds {

        private final Predicate<JMethod> scoped;
        private final Predicate<JMethod> further;
        private final Predicate<JMethod> callbacks;
        private final IdentityHashMap<JMethod, CalleeKind> kinds = new IdentityHashMap<>();

        CalleeKinds(
                final Predicate<JMethod> scoped, final Predicate<JMethod> further, final Predicate<JMethod> callbacks) {
            this.scoped = scoped;
            this.further = further;
            this.callbacks = callbacks;
        }

        CalleeKind of(final JMethod callee) {
            CalleeKind kind = this.kinds.get(callee);
            if (kind == null) {
                kind = this.classify(callee);
                this.kinds.put(callee, kind);
            }
            return kind;
        }

        /**
         * The kind by the scopes, the further classes and the callback callers, the IR read only for a method that would
         * take contexts.
         */
        private CalleeKind classify(final JMethod callee) {
            final CalleeKind kind;
            if (this.scoped.test(callee)) {
                kind = CalleeKind.SCOPED;
            } else if (this.further.test(callee)) {
                kind = CalleeKind.FURTHER;
            } else if (this.callbacks.test(callee)) {
                kind = CalleeKind.CALLBACK;
            } else {
                return CalleeKind.EMPTY;
            }
            return EffectFreeLeaves.isEffectFreeLeaf(callee) ? CalleeKind.EMPTY : kind;
        }
    }

    /**
     * Hybrid contexts ({@link KHybridSelector}'s rules) for the scoped client methods, call-site contexts
     * ({@link KCallSelector}'s rule) for the methods of the further context classes, and for the library callback callers
     * of {@code client-sites} at a call site in a client method (the empty context at any other), the empty context for
     * every other method and for every effect-free leaf; heap contexts by the allocating method alike. Every context
     * comes from this
     * selector's one factory: the analysis compares contexts by identity, so two factories would make one context two
     * (a call-site context out of an empty caller context and the same one out of a longer caller context truncated to
     * the limit).
     */
    private static final class ScopesAndCallSites extends KLimitingSelector<Object> {

        private final Predicate<JMethod> contextual;
        private final Predicate<JMethod> client;
        private final IdentityHashMap<JMethod, Boolean> clientCallers = new IdentityHashMap<>();
        private final CalleeKinds kinds;

        /**
         * Creates the selector.
         *
         * @param limit the limit of a method context
         * @param heapLimit the limit of a heap context
         * @param scoped the scoped client methods
         * @param further the methods of the further context classes, call-site contexts at every call site
         * @param callbacks the library callback callers that take call-site contexts at client call sites only
         * @param client the client methods, whose call sites give a callback caller its context
         */
        ScopesAndCallSites(
                final int limit,
                final int heapLimit,
                final Predicate<JMethod> scoped,
                final Predicate<JMethod> further,
                final Predicate<JMethod> callbacks,
                final Predicate<JMethod> client) {
            super(limit, heapLimit);
            this.contextual = scoped.or(further).or(callbacks);
            this.client = client;
            this.kinds = new CalleeKinds(scoped, further, callbacks);
        }

        @Override
        public Context selectContext(final CSCallSite callSite, final JMethod callee) {
            return switch (this.kinds.of(callee)) {
                case SCOPED -> this.hybridStatic(callSite);
                case FURTHER -> this.callSiteContext(callSite);
                case CALLBACK -> this.clientSiteContext(callSite);
                case EMPTY -> this.getEmptyContext();
            };
        }

        @Override
        public Context selectContext(final CSCallSite callSite, final CSObj recv, final JMethod callee) {
            return switch (this.kinds.of(callee)) {
                case SCOPED -> this.factory.append(recv.getContext(), recv.getObject(), this.limit);
                case FURTHER -> this.callSiteContext(callSite);
                case CALLBACK -> this.clientSiteContext(callSite);
                case EMPTY -> this.getEmptyContext();
            };
        }

        /** {@link KCallSelector}'s context: the call site appended to the caller's context. */
        private Context callSiteContext(final CSCallSite callSite) {
            return this.factory.append(callSite.getContext(), callSite.getCallSite(), this.limit);
        }

        /**
         * The call-site context at a call site in a client method, the empty context at a call site in library code; the
         * caller's side is resolved once per method, like the callee kinds.
         */
        private Context clientSiteContext(final CSCallSite callSite) {
            final JMethod caller = callSite.getCallSite().getContainer();
            Boolean inClient = this.clientCallers.get(caller);
            if (inClient == null) {
                inClient = this.client.test(caller);
                this.clientCallers.put(caller, inClient);
            }
            return inClient ? this.callSiteContext(callSite) : this.getEmptyContext();
        }

        /** {@link KHybridSelector}'s static context: the caller's, or the call site out of an empty one. */
        private Context hybridStatic(final CSCallSite callSite) {
            final Context caller = callSite.getContext();
            return caller.getLength() == 0 ? this.factory.append(caller, callSite.getCallSite(), this.limit) : caller;
        }

        @Override
        public Context selectHeapContext(final CSMethod method, final Obj obj) {
            return obj.getContainerMethod().filter(this.contextual).isPresent()
                    ? super.selectHeapContext(method, obj)
                    : this.getEmptyContext();
        }

        @Override
        public boolean isInstanceContextCallSiteFree() {
            return false;
        }

        /** Only a scoped callee's context, the receiver object appended to its heap context, reads the receiver. */
        @Override
        public boolean isInstanceContextReceiverFree(final CSCallSite callSite, final JMethod callee) {
            return this.kinds.of(callee) != CalleeKind.SCOPED;
        }

        /**
         * Only a scoped body has a creation context (under limit 1 and heap limit 0): a body under the empty context
         * stays there, and one of the further context classes keeps its call-site contexts.
         */
        @Override
        public @Nullable Context selectLambdaBodyContext(final LambdaCreation creation, final JMethod callee) {
            return this.kinds.of(callee) == CalleeKind.SCOPED ? this.lambdaCreationContext(creation) : null;
        }
    }
}
