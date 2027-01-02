package de.timscho.mccallgraphs.solve;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import pascal.taie.ir.exp.InvokeInterface;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.ClassNames;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.classes.Subsignature;

/**
 * The library methods from which a client call leaves the Java code the analysis sees, through a library's own wrappers:
 * a native function may run any callback the client registered before, and no edge of the graph says so.
 *
 * <p>A library method leaves the code when it is native, or when its body holds a call without a callee on an interface
 * of several abstract methods that no class of the program implements: only a class defined at run time can be the
 * receiver (a binding generated from an interface, whose methods are the native functions). An interface of one abstract
 * method is left out, as lambdas implement it. From there the property goes back along the calls of library methods to
 * the very method the call names. It does not follow a call to an override (an iterator or a {@code close} that some
 * library implements natively says nothing about the others) and stops at the JDK. So the answer names wrappers only. It is no complete list of what may call back: the
 * passages of a client site are incomplete wherever any path meets such a method ({@link LibraryPassages#incomplete}),
 * the JDK's included.
 *
 * <p>Not thread-safe.
 */
final class LibraryDowncalls {

    private final Function<Integer, JMethod> methods;
    private final Predicate<JMethod> library;
    private final Predicate<JMethod> processed;
    private final BiPredicate<Integer, Invoke> hasCallee;
    private final ClassHierarchy hierarchy;
    private final LibraryPassages<Integer> wrappers;

    /**
     * Creates the search.
     *
     * @param callees the callees of a node's own calls
     * @param methods the method of a node
     * @param library whether a method is a library's: neither the client's nor the JDK's
     * @param processed whether the analysis processed a library method's body; a body it did not process is not read
     * @param hasCallee whether a call of a node's own body has a callee
     * @param hierarchy the program's classes
     */
    LibraryDowncalls(
            final Function<Integer, ? extends Collection<Integer>> callees,
            final Function<Integer, JMethod> methods,
            final Predicate<JMethod> library,
            final Predicate<JMethod> processed,
            final BiPredicate<Integer, Invoke> hasCallee,
            final ClassHierarchy hierarchy) {
        this.methods = methods;
        this.library = library;
        this.processed = processed;
        this.hasCallee = hasCallee;
        this.hierarchy = hierarchy;
        this.wrappers =
                new LibraryPassages<>(node -> this.named(node, callees.apply(node)), node -> false, this::leaves);
    }

    /** The library callees of a node that a call of its body names, not those a call only selects by its receiver. */
    private List<Integer> named(final Integer node, final Collection<Integer> callees) {
        final List<Integer> candidates =
                callees.stream().filter(this::isLibrary).toList();
        if (candidates.isEmpty()) {
            return candidates;
        }
        final Set<JMethod> named = this.methods
                .apply(node)
                .getIR()
                .invokes(false)
                .map(call -> call.getMethodRef().resolveNullable())
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return candidates.stream()
                .filter(callee -> named.contains(this.methods.apply(callee)))
                .toList();
    }

    /**
     * Returns whether a call of a callee may leave the Java code through a library's wrappers.
     *
     * @param callee the callee's node
     * @return true if it may; false for a callee of the client or of the JDK
     */
    boolean reaches(final int callee) {
        return this.isLibrary(callee) && this.wrappers.incomplete(callee);
    }

    private boolean isLibrary(final Integer node) {
        return this.library.test(this.methods.apply(node));
    }

    /** Whether a library method is native or calls a class defined at run time. */
    private boolean leaves(final Integer node) {
        final JMethod method = this.methods.apply(node);
        if (method.isNative()) {
            return true;
        }
        if (method.isAbstract() || !this.processed.test(method)) {
            return false;
        }
        return method.getIR()
                .invokes(false)
                .anyMatch(call -> this.isGenerated(call) && !this.hasCallee.test(node, call));
    }

    /** Whether a call is one on an interface no class of the program implements and no lambda can. */
    private boolean isGenerated(final Invoke call) {
        if (!(call.getInvokeExp() instanceof InvokeInterface)) {
            return false;
        }
        final JClass type = call.getMethodRef().getDeclaringClass();
        return type.isInterface()
                && this.abstractMethods(type) > 1
                && this.hierarchy.getAllSubclassesOf(type).stream().allMatch(JClass::isInterface);
    }

    /**
     * The number of methods, by name and descriptor, an interface or an interface above it declares abstract, without
     * those every object has from {@code Object}, which a lambda needs no body for.
     */
    private int abstractMethods(final JClass type) {
        final JClass object = this.hierarchy.getJREClass(ClassNames.OBJECT);
        final Set<Subsignature> declared = new HashSet<>();
        final Set<JClass> seen = new HashSet<>();
        final Deque<JClass> open = new ArrayDeque<>();
        seen.add(type);
        open.add(type);
        while (!open.isEmpty()) {
            final JClass next = open.remove();
            next.getDeclaredMethods().stream()
                    .filter(JMethod::isAbstract)
                    .map(JMethod::getSubsignature)
                    .filter(method -> object == null || object.getDeclaredMethod(method) == null)
                    .forEach(declared::add);
            next.getInterfaces().stream().filter(seen::add).forEach(open::add);
        }
        return declared.size();
    }
}
