package de.timscho.mccallgraphs.solve;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.InvokeSpecial;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.Type;

/**
 * The library methods whose callees depend on what their caller hands in (callback callers), read from the analysed
 * code: the analysis option {@code context-library-callbacks:true} of {@code cs:k-scopeHybrid} gives each call of such a
 * method a call-site context, so the callbacks one client call site passes in are dispatched under that site alone
 * instead of together with every other caller's. Its value {@code client-sites} gives that context only at a call site
 * in a client method; a call from library code takes the empty context.
 *
 * <p>A method is a callback caller when it is declared outside the client jar, has a body, and makes a dispatched call
 * (virtual or interface, not {@code invokespecial}, not of a final or private method) on a variable handed in: its
 * receiver {@code this} or one of its parameters, directly or through copies and casts inside the method. The called
 * method's declaring type must be a callback type: a functional interface (an interface with exactly one abstract
 * method besides the public methods of {@code Object}, the type a lambda object of the analysis has) or a type with a
 * subtype in the client jar ({@code java.lang.Object} excluded, whose subtypes are every class), and the called method
 * must not be {@code equals}, {@code hashCode} or {@code toString}. Examples: {@code Optional#ifPresent} (calls
 * {@code accept} on its {@code Consumer} parameter), {@code Iterable#forEach}, {@code Map#computeIfAbsent}, Netty's
 * {@code SimpleChannelInboundHandler#channelRead} (calls {@code channelRead0} on its receiver, a type the client's
 * connection extends).
 *
 * <p>One step only. A method that passes a callback on to another library method without calling it (a stream stage
 * that stores it in a field, a wrapper that forwards it) is no callback caller: under contexts of length one its
 * callee's context is the forwarding call site, which merges every caller of the forwarder anyway, and a stored
 * callback lies in an object whose heap context is empty. The rule is resolved once per method, on demand.
 *
 * <p>Not thread-safe; the analysis selects contexts on one thread.
 */
public final class LibraryCallbacks implements Predicate<JMethod> {

    private static final String OBJECT = "java.lang.Object";

    private final Predicate<JMethod> client;
    private final Predicate<JClass> clientClass;
    private final ClassHierarchy hierarchy;
    private final IdentityHashMap<JMethod, Boolean> callers = new IdentityHashMap<>();
    private final IdentityHashMap<JClass, Boolean> callbackTypes = new IdentityHashMap<>();
    private Set<JClass> clientSupertypes = Set.of();
    private boolean supertypesRead;

    /**
     * Creates the rule over an analysed program.
     *
     * @param clientClass whether a class is declared by the client jar
     * @param hierarchy the analysed program's class hierarchy
     */
    public LibraryCallbacks(final Predicate<JClass> clientClass, final ClassHierarchy hierarchy) {
        this.clientClass = clientClass;
        this.client = method -> clientClass.test(method.getDeclaringClass());
        this.hierarchy = hierarchy;
    }

    /**
     * Returns whether a method is a callback caller (this class's rule).
     *
     * @param method an analysed method
     * @return whether its dispatched calls on what its caller hands in reach a callback type
     */
    @Override
    public boolean test(final JMethod method) {
        Boolean known = this.callers.get(method);
        if (known == null) {
            known = this.isCallbackCaller(method);
            this.callers.put(method, known);
        }
        return known;
    }

    private boolean isCallbackCaller(final JMethod method) {
        if (this.client.test(method) || method.isAbstract() || method.isNative()) {
            return false;
        }
        final IR ir = method.getIR();
        final Set<Var> handed = handedIn(ir);
        for (final Stmt stmt : ir.getStmts()) {
            if (stmt instanceof Invoke invoke
                    && invoke.getInvokeExp() instanceof InvokeInstanceExp call
                    && !(call instanceof InvokeSpecial)
                    && handed.contains(call.getBase())
                    && this.dispatchesToCallback(call.getMethodRef())) {
                return true;
            }
        }
        return false;
    }

    /** The receiver and the parameters, and every variable a copy or a cast of one of them assigns. */
    private static Set<Var> handedIn(final IR ir) {
        final Set<Var> handed = new HashSet<>(ir.getParams());
        if (ir.getThis() != null) {
            handed.add(ir.getThis());
        }
        boolean grown = true;
        while (grown) {
            grown = false;
            for (final Stmt stmt : ir.getStmts()) {
                final Var from;
                final Var to;
                if (stmt instanceof Copy copy) {
                    from = copy.getRValue();
                    to = copy.getLValue();
                } else if (stmt instanceof Cast cast) {
                    from = cast.getRValue().getValue();
                    to = cast.getLValue();
                } else {
                    continue;
                }
                if (handed.contains(from) && handed.add(to)) {
                    grown = true;
                }
            }
        }
        return handed;
    }

    private boolean dispatchesToCallback(final MethodRef ref) {
        if (isObjectMethod(ref)) {
            return false;
        }
        final JMethod target = ref.resolveNullable();
        if (target != null && (target.isFinal() || target.isPrivate() || target.isStatic())) {
            return false;
        }
        return this.isCallbackType(ref.getDeclaringClass());
    }

    /** Whether a call names {@code equals(Object)}, {@code hashCode()} or {@code toString()}. */
    private static boolean isObjectMethod(final MethodRef ref) {
        final List<Type> parameters = ref.getParameterTypes();
        final boolean objectParameter =
                parameters.size() == 1 && OBJECT.equals(parameters.get(0).getName());
        return switch (ref.getName()) {
            case "hashCode", "toString" -> parameters.isEmpty();
            case "equals" -> objectParameter;
            default -> false;
        };
    }

    /**
     * Returns whether a type is a callback type: a functional interface, or a type other than {@code java.lang.Object}
     * with a subtype in the client jar.
     *
     * @param type the declaring type of a dispatched call
     * @return whether the call may run code the client hands in
     */
    boolean isCallbackType(final JClass type) {
        Boolean known = this.callbackTypes.get(type);
        if (known == null) {
            known = !OBJECT.equals(type.getName())
                    && (isFunctionalInterface(type) || this.clientSupertypes().contains(type));
            this.callbackTypes.put(type, known);
        }
        return known;
    }

    /** Every proper or improper supertype of a client class, read once over the hierarchy. */
    private Set<JClass> clientSupertypes() {
        if (!this.supertypesRead) {
            final Set<JClass> supertypes = Collections.newSetFromMap(new IdentityHashMap<>());
            final Deque<JClass> work = new ArrayDeque<>();
            this.hierarchy.allClasses().filter(this.clientClass).forEach(work::add);
            while (!work.isEmpty()) {
                final JClass next = work.poll();
                if (supertypes.add(next)) {
                    if (next.getSuperClass() != null) {
                        work.add(next.getSuperClass());
                    }
                    work.addAll(next.getInterfaces());
                }
            }
            this.clientSupertypes = supertypes;
            this.supertypesRead = true;
        }
        return this.clientSupertypes;
    }

    /**
     * Returns whether a type is an interface with exactly one abstract method besides the public methods of
     * {@code Object}: the methods are read from the interface and its superinterfaces, nearest first, so a default
     * method hides an abstract one of the same subsignature further up.
     *
     * @param type a type
     * @return whether a lambda object may have it as its type
     */
    static boolean isFunctionalInterface(final JClass type) {
        if (!type.isInterface()) {
            return false;
        }
        final Map<String, Boolean> abstractBySubsignature = new HashMap<>();
        final Deque<JClass> work = new ArrayDeque<>(List.of(type));
        final Set<JClass> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        while (!work.isEmpty()) {
            final JClass next = work.poll();
            if (!seen.add(next)) {
                continue;
            }
            for (final JMethod method : next.getDeclaredMethods()) {
                if (!method.isStatic() && !method.isPrivate()) {
                    abstractBySubsignature.putIfAbsent(method.getSubsignature().toString(), method.isAbstract());
                }
            }
            work.addAll(next.getInterfaces());
        }
        abstractBySubsignature.remove("boolean equals(java.lang.Object)");
        abstractBySubsignature.remove("int hashCode()");
        abstractBySubsignature.remove("java.lang.String toString()");
        return abstractBySubsignature.values().stream()
                        .filter(Boolean::booleanValue)
                        .count()
                == 1;
    }
}
