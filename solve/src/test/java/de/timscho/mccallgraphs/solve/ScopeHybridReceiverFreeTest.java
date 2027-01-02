package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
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
import pascal.taie.analysis.pta.core.cs.selector.KScopeHybridSelector;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.ir.exp.InvokeStatic;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.annotation.AnnotationHolder;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.classes.Modifier;
import pascal.taie.language.type.NullType;
import pascal.taie.language.type.VoidType;

/**
 * {@link KScopeHybridSelector}'s answer to the solver's question whether the context of an instance call is the same for
 * every receiver object ({@link ContextSelector#isInstanceContextReceiverFree}): for each kind of callee the answer is
 * true exactly where two different receiver objects at one call site select one context. A wrong true would let the
 * solver hand the first receiver's context to every other receiver of the callee.
 */
class ScopeHybridReceiverFreeTest {

    private static final int LIMIT = 1;

    private static final int HEAP_LIMIT = 0;

    @TempDir
    private Path root;

    @Test
    void withoutFurtherClassesOnlyAScopedCalleeDependsOnTheReceiver() throws IOException {
        final ContextSelector selector = this.selector("");

        assertDependsOnReceiver(selector, method("a.B"));
        assertThat(assertReceiverFree(selector, method("other.C")).first())
                .as("a method outside the scopes is analysed under the empty context")
                .isSameAs(selector.getEmptyContext());
    }

    @Test
    void withFurtherClassesACallSiteContextIsReceiverFreeAndAScopedCalleeIsNot() throws IOException {
        final ContextSelector selector = this.selector("lib/");

        assertDependsOnReceiver(selector, method("a.B"));
        final Selections further = assertReceiverFree(selector, method("lib.L"));
        assertThat(further.first().getLength())
                .as("a method of the further context classes takes a call-site context")
                .isPositive();
        assertThat(further.first().getElementAt(further.first().getLength() - 1))
                .isSameAs(further.callSite().getCallSite());
        assertThat(assertReceiverFree(selector, method("other.C")).first())
                .as("a method outside the scopes and the further context classes is analysed under the empty context")
                .isSameAs(selector.getEmptyContext());
    }

    /** The answer is false, and two receiver objects at one call site indeed select two contexts. */
    private static void assertDependsOnReceiver(final ContextSelector selector, final JMethod callee) {
        final Selections selections = Selections.of(selector, callee);
        assertThat(selections.first())
                .as("two receivers of %s select two contexts", callee)
                .isNotEqualTo(selections.second());
        assertThat(selector.isInstanceContextReceiverFree(selections.callSite(), callee))
                .as("%s reads the receiver", callee)
                .isFalse();
    }

    /**
     * The answer is true, and two receiver objects at one call site indeed select the one context.
     *
     * @return the two selections, for checks of the selected context
     */
    private static Selections assertReceiverFree(final ContextSelector selector, final JMethod callee) {
        final Selections selections = Selections.of(selector, callee);
        assertThat(selections.first())
                .as("two receivers of %s select one context", callee)
                .isSameAs(selections.second());
        assertThat(selector.isInstanceContextReceiverFree(selections.callSite(), callee))
                .as("%s does not read the receiver", callee)
                .isTrue();
        return selections;
    }

    /** An abstract instance method (no IR, so never an effect-free leaf) of a class of the given binary name. */
    private static JMethod method(final String className) {
        final JClass type = new JClass(null, className, (String) null);
        return new JMethod(
                type,
                "m",
                Set.of(Modifier.ABSTRACT),
                List.of(),
                VoidType.VOID,
                List.of(),
                null,
                AnnotationHolder.emptyHolder(),
                null,
                null,
                null);
    }

    /**
     * Creates the selector while the run's client jar holds {@code a/B}, the scopes name it and the further context
     * classes property holds the given prefixes.
     */
    private ContextSelector selector(final String contextClasses) throws IOException {
        final Path client = this.root.resolve("client.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(client))) {
            zip.putNextEntry(new ZipEntry("a/B.class"));
            zip.closeEntry();
        }
        final String oldClient = System.getProperty(CallGraphRun.CLIENT);
        final String oldScopes = System.getProperty(CallGraphRun.SCOPES);
        final String oldContextClasses = System.getProperty(CallGraphRun.CONTEXT_CLASSES);
        System.setProperty(CallGraphRun.CLIENT, client.toString());
        System.setProperty(CallGraphRun.SCOPES, "a/B");
        System.setProperty(CallGraphRun.CONTEXT_CLASSES, contextClasses);
        try {
            return new KScopeHybridSelector(LIMIT, HEAP_LIMIT);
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

    /** The contexts two different receiver objects select at one call site under a non-empty caller context. */
    private record Selections(CSCallSite callSite, Context first, Context second) {

        static Selections of(final ContextSelector selector, final JMethod callee) {
            final Context caller = new TrieContext.Factory<Object>().make("caller");
            final CSCallSite callSite =
                    ContextSensitiveElements.callSite(new Invoke(null, new InvokeStatic(null, List.of())), caller);
            final CSObj one = receiver(selector, "one");
            final CSObj two = receiver(selector, "two");
            return new Selections(
                    callSite,
                    selector.selectContext(callSite, one, callee),
                    selector.selectContext(callSite, two, callee));
        }

        private static CSObj receiver(final ContextSelector selector, final String name) {
            return ContextSensitiveElements.obj(
                    new MockObj(() -> "d", name, NullType.NULL, null, false), selector.getEmptyContext());
        }
    }
}
