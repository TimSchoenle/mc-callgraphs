package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.context.TrieContext;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.ContextSensitiveElements;
import pascal.taie.analysis.pta.core.cs.selector.ContextSelector;
import pascal.taie.analysis.pta.core.cs.selector.KClientHybridSelector;
import pascal.taie.analysis.pta.core.cs.selector.KHybridSelector;
import pascal.taie.analysis.pta.core.cs.selector.KScopeHybridSelector;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.ir.exp.InvokeStatic;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.type.NullType;

/**
 * The hybrid selectors' claim that the context of an instance call never depends on its call site, which lets the
 * analysis select the callee context of a receiver object once for all call sites.
 */
class HybridSelectorCallSiteFreeTest {

    private static final int LIMIT = 1;

    private static final int HEAP_LIMIT = 0;

    @TempDir
    private Path root;

    @Test
    void hybridInstanceContextIsTheSameForTwoCallSitesOfOneReceiver() {
        final KHybridSelector selector = new KHybridSelector(LIMIT, HEAP_LIMIT);
        final MockObj receiver = new MockObj(() -> "d", "receiver", NullType.NULL, null, false);
        final CSObj recv = ContextSensitiveElements.obj(receiver, selector.getEmptyContext());
        // Two call sites that differ in their statement and in their context: the static selection tells them apart.
        final CSCallSite underEmpty = ContextSensitiveElements.callSite(
                new Invoke(null, new InvokeStatic(null, List.of())), selector.getEmptyContext());
        final Context caller = new TrieContext.Factory<Object>().make("caller");
        final CSCallSite underCaller =
                ContextSensitiveElements.callSite(new Invoke(null, new InvokeStatic(null, List.of())), caller);
        assertThat(selector.selectContext(underEmpty, null)).isNotEqualTo(selector.selectContext(underCaller, null));

        final Context first = selector.selectContext(underEmpty, recv, null);
        final Context second = selector.selectContext(underCaller, recv, null);

        assertThat(second).isEqualTo(first);
        assertThat(first.getLength()).isEqualTo(1);
        assertThat(first.getElementAt(0)).isSameAs(receiver);
        assertThat(selector.isInstanceContextCallSiteFree()).isTrue();
    }

    @Test
    void scopeAndClientSelectorsAnswerAsTheirHybridDelegate() throws IOException {
        final Path client = this.root.resolve("client.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(client))) {
            zip.putNextEntry(new ZipEntry("a/B.class"));
            zip.closeEntry();
        }
        final boolean delegate = new KHybridSelector(LIMIT, HEAP_LIMIT).isInstanceContextCallSiteFree();

        final ContextSelector scope = underRun(client, "", () -> new KScopeHybridSelector(LIMIT, HEAP_LIMIT));
        final ContextSelector clientOnly = underRun(client, "", () -> new KClientHybridSelector(LIMIT, HEAP_LIMIT));

        assertThat(delegate).isTrue();
        assertThat(scope.isInstanceContextCallSiteFree()).isEqualTo(delegate);
        assertThat(clientOnly.isInstanceContextCallSiteFree()).isEqualTo(delegate);

        final ContextSelector further =
                underRun(client, "java/lang/invoke/", () -> new KScopeHybridSelector(LIMIT, HEAP_LIMIT));
        assertThat(further.isInstanceContextCallSiteFree())
                .as("with further context classes, whose instance calls take call-site contexts, the call site counts")
                .isFalse();
    }

    /**
     * Creates a selector while the run's client and scope properties name the jar and its one class, and the further
     * context classes property holds the given prefixes.
     */
    private static ContextSelector underRun(
            final Path client, final String contextClasses, final Supplier<ContextSelector> selector) {
        final String oldClient = System.getProperty(CallGraphRun.CLIENT);
        final String oldScopes = System.getProperty(CallGraphRun.SCOPES);
        final String oldContextClasses = System.getProperty(CallGraphRun.CONTEXT_CLASSES);
        System.setProperty(CallGraphRun.CLIENT, client.toString());
        System.setProperty(CallGraphRun.SCOPES, "a/B");
        System.setProperty(CallGraphRun.CONTEXT_CLASSES, contextClasses);
        try {
            return selector.get();
        } finally {
            restore(CallGraphRun.CLIENT, oldClient);
            restore(CallGraphRun.SCOPES, oldScopes);
            restore(CallGraphRun.CONTEXT_CLASSES, oldContextClasses);
        }
    }

    private static void restore(final String name, final String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }
}
