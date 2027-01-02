package de.timscho.mccallgraphs.solve;

import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.stream.Collectors;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.context.LambdaCreation;
import pascal.taie.analysis.pta.core.heap.ConstantObj;
import pascal.taie.analysis.pta.core.heap.MergedObj;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.heap.NewObj;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.plugin.reflection.LazyMembers;
import pascal.taie.ir.exp.ReferenceLiteral;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.annotation.Annotation;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.Type;

/**
 * The deterministic text of an analysis context, as format T's {@code contexts.txt} stores it: the context's elements
 * in order, each written from what identifies it in the analysed program (an allocation site by its method key and
 * statement index, a type by its name, a call site by its method key and statement index, a lambda's creation by its
 * site and the text of its context), never by object identity, hash or the analysis's own numbering. Two runs on the same inputs therefore write the same texts. A tab, line feed,
 * carriage return, backslash or {@code |} inside an element is escaped with a backslash, and elements are separated
 * by {@code " | "}, so distinct element lists have distinct texts. An element of a kind without such a text is
 * refused rather than written by its identity.
 *
 * <p>A call site is written as its container's method key and, in brackets, the text a {@link Sites} gives it. A call
 * of the container's IR is its statement index ({@link #IR_INDEXES}); a call the solver or a plugin added has no index
 * of its own (Tai-e gives it -1), so the solved export names it by what it stands for ({@code SolvedExport}): two added
 * calls of one method would otherwise write one text for two contexts.
 */
final class ContextText {

    /** Writes a call site's part inside the brackets after its container's method key. */
    @FunctionalInterface
    interface Sites {

        /**
         * Returns the text of a call site within its container.
         *
         * @param site the call site
         * @return its text
         * @throws IllegalStateException if the site has no deterministic text
         */
        String of(Invoke site);

        /** The text of an allocation statement of a method inside the brackets. */
        default String at(final Optional<JMethod> container, final Stmt statement) {
            return place(statement);
        }
    }

    /**
     * Every call site by its statement index, an added call by Tai-e's index -1: the text of a measurement or a test,
     * where added calls of one method may share a text.
     */
    static final Sites IR_INDEXES = site -> place(site);

    /**
     * The index of a statement in its body. A statement the solver or a plugin added has the index -1; the bytecode index of the
     * call it stands for, if it knows one, tells it from the others of its method.
     */
    static String place(final Stmt statement) {
        return statement.getIndex() >= 0 || statement.getBytecodeIndex() < 0
                ? Integer.toString(statement.getIndex())
                : statement.getIndex() + "@" + statement.getBytecodeIndex();
    }

    /** The text of each context met; contexts are interned by the analysis, so identity is equality. */
    private final IdentityHashMap<Context, String> texts = new IdentityHashMap<>();

    private final Sites sites;

    /** Creates the texts with every call site written by its statement index ({@link #IR_INDEXES}). */
    ContextText() {
        this(IR_INDEXES);
    }

    /**
     * Creates the texts with the call sites written as a sites text gives them.
     *
     * @param sites the text of a call site within its container
     */
    ContextText(final Sites sites) {
        this.sites = sites;
    }

    /**
     * Returns the text of a context; the empty context is {@code []}.
     *
     * @param context the context
     * @return its text, never empty, without tab or line break
     * @throws IllegalStateException if an element has no deterministic text
     */
    String of(final Context context) {
        return this.texts.computeIfAbsent(context, key -> text(key, this.sites));
    }

    private static String text(final Context context, final Sites sites) {
        final StringJoiner elements = new StringJoiner(" | ", "[", "]");
        for (int index = 0; index < context.getLength(); index++) {
            elements.add(element(context.getElementAt(index), sites));
        }
        return elements.toString();
    }

    private static String element(final Object element, final Sites sites) {
        if (element instanceof Obj obj) {
            return object(obj, sites);
        }
        if (element instanceof Type type) {
            return "type " + escape(type.getName());
        }
        if (element instanceof Invoke invoke) {
            return "site " + site(invoke, sites);
        }
        if (element instanceof LambdaCreation creation) {
            return creation(creation, sites);
        }
        throw new IllegalStateException(
                "a context element of kind " + element.getClass().getName() + " has no deterministic text");
    }

    /**
     * The deterministic text of the creation of a lambda (analysis option {@code lambda-creation-contexts}): the
     * invokedynamic by its method key and statement index, and the context of the captured variables by its text. That
     * text is escaped again, so its element separators stay distinct from those of the context the creation is an
     * element of.
     */
    private static String creation(final LambdaCreation creation, final Sites sites) {
        return "creation " + site(creation.site(), sites) + " in " + escape(text(creation.context(), sites));
    }

    /** A call site: its container's method key and, in brackets, its text within the container. */
    private static String site(final Invoke site, final Sites sites) {
        return escape(CallGraphDump.key(site.getContainer())) + "[" + escape(sites.of(site)) + "]";
    }

    /**
     * The deterministic text of an object, as a context element writes it, with every call site by its statement index
     * ({@link #IR_INDEXES}).
     *
     * @param obj the object
     * @return its text
     * @throws IllegalStateException if the object or its allocation has no deterministic text
     */
    static String object(final Obj obj) {
        return object(obj, IR_INDEXES);
    }

    /**
     * The deterministic text of an object, as a context element writes it.
     *
     * @param obj the object
     * @param sites the text of a call site within its container
     * @return its text
     * @throws IllegalStateException if the object or its allocation has no deterministic text
     */
    static String object(final Obj obj, final Sites sites) {
        final String type = escape(obj.getType().getName());
        if (obj instanceof NewObj created) {
            return "new " + type + " at " + method(created.getContainerMethod()) + "["
                    + sites.at(created.getContainerMethod(), created.getAllocation()) + "]";
        }
        if (obj instanceof MockObj mock) {
            return "mock " + escape(mock.getDescriptor().string()) + " " + type + " at "
                    + method(mock.getContainerMethod()) + " " + mockAllocation(mock, sites);
        }
        if (obj instanceof ConstantObj constant) {
            return "constant " + type + " " + allocation(constant.getAllocation(), sites);
        }
        if (obj instanceof MergedObj merged) {
            return "merged " + type + " " + represented(merged, sites);
        }
        throw new IllegalStateException(
                "an object of kind " + obj.getClass().getName() + " has no deterministic context text");
    }

    /**
     * The objects a merged object stands for, each by its own text and sorted by it: the analysis keeps them in a hash
     * set, whose iteration order differs between runs. The {@code ", "} between the objects is not escaped inside their
     * texts: the heap model merges objects per type, and the only two merged objects of one type (the merged strings
     * and the merged string constants) differ in the kind word their first object text starts with.
     */
    private static String represented(final MergedObj merged, final Sites sites) {
        return merged.getAllocation().stream()
                .map(part -> object(part, sites))
                .sorted()
                .collect(Collectors.joining(", ", "{", "}"));
    }

    /**
     * The deterministic text of a mock object's allocation: a lazy member placeholder's by {@link #placeholder}, an
     * annotation's by the element it is attached to ({@link AnnotationSites}), any other by {@link #allocation}.
     *
     * @param mock the mock object
     * @param sites the text of a call site within its container
     * @return its allocation's text
     * @throws IllegalStateException if the allocation has only an identity text, or is an annotation that no element
     *     of the world holds
     */
    static String mockAllocation(final MockObj mock, final Sites sites) {
        if (LazyMembers.isPlaceholder(mock)) {
            return placeholder(mock, sites);
        }
        if (mock.getAllocation() instanceof Annotation annotation) {
            return escape(AnnotationSites.text(annotation));
        }
        return mock.getAllocation() instanceof Stmt statement && !(statement instanceof Invoke)
                ? "[" + sites.at(mock.getContainerMethod(), statement) + "]"
                : allocation(mock.getAllocation(), sites);
    }

    /**
     * The deterministic text of a lazy member placeholder of Tai-e (option {@code reflection-members-lazy}), which
     * stands for the members one member-retrieving call site found in one call context: the site by its method key and
     * statement index, its API by name and the call context by its text (the text {@link #of} interns), all built from
     * program elements here rather than from Tai-e's own texts. The context text is escaped again, so its element
     * separators stay distinct from those of a context the placeholder is an element of.
     */
    private static String placeholder(final Obj placeholder, final Sites sites) {
        final Invoke site = LazyMembers.site(placeholder);
        return "LazyMembers{" + site(site, sites) + "."
                + escape(site.getMethodRef().getName()) + " in " + escape(text(LazyMembers.context(placeholder), sites))
                + "}";
    }

    private static String method(final Optional<JMethod> method) {
        return method.map(container -> escape(CallGraphDump.key(container))).orElse("-");
    }

    /**
     * The deterministic text of an allocation of the analysis.
     *
     * @param allocation the allocation
     * @param sites the text of a call site within its container
     * @return its text
     * @throws IllegalStateException if the allocation has only an identity text
     */
    static String allocation(final Object allocation, final Sites sites) {
        if (allocation instanceof Invoke invoke) {
            return site(invoke, sites);
        }
        if (allocation instanceof Stmt statement) {
            return "[" + statement.getIndex() + "]";
        }
        if (allocation instanceof JMethod method) {
            return escape(CallGraphDump.key(method));
        }
        if (allocation instanceof Type type) {
            return escape(type.getName());
        }
        if (allocation instanceof String || allocation instanceof ReferenceLiteral || describesItself(allocation)) {
            return escape(allocation.toString());
        }
        throw new IllegalStateException(
                "an allocation of kind " + allocation.getClass().getName() + " has no deterministic context text");
    }

    /**
     * Whether an allocation of the analysis (such as the declared parameter of an entry method) writes its own text,
     * built from program elements, rather than {@link Object#toString}'s identity hash.
     */
    private static boolean describesItself(final Object allocation) {
        try {
            return allocation.getClass().getMethod("toString").getDeclaringClass() != Object.class;
        } catch (final NoSuchMethodException e) {
            throw new IllegalStateException("every class has toString", e);
        }
    }

    /** Escapes the characters that would break a line of format T or the element separator. */
    static String escape(final String text) {
        final StringBuilder escaped = new StringBuilder(text.length());
        for (int index = 0; index < text.length(); index++) {
            final char character = text.charAt(index);
            switch (character) {
                case '\t' -> escaped.append("\\t");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\\' -> escaped.append("\\\\");
                case '|' -> escaped.append("\\|");
                default -> escaped.append(character);
            }
        }
        return escaped.toString();
    }
}
