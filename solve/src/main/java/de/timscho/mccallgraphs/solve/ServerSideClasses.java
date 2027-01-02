package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.InvokeSpecial;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.Type;

/**
 * The client classes no object of which exists under the no-server premise ({@link NoServerPlugin}): those whose every
 * constructor needs the server. A constructor needs the server when it declares a parameter of the server class or a
 * subclass of it, or when every constructor it calls on {@code this} ({@code this(...)} or {@code super(...)}) needs
 * the server. So a subclass of such a class needs it too, as every constructor of the subclass calls one of the
 * superclass.
 *
 * <p>Premise: no server object exists in the session, and the client constructs no object of a class with a server
 * argument that is not a server object (null): the client builds such an object only on the integrated server, from
 * its server. Under it every construction of such a class is impossible, so no object of it can be the receiver of an
 * entry. Derived from the analysed program alone: a constructor without code the analysis can read, a constructor
 * call on {@code this} that does not resolve, and a class outside the client never need the server.
 */
final class ServerSideClasses {

    private final ClassHierarchy hierarchy;
    private final JClass server;
    private final ClientClasses client;
    private final Map<JClass, Boolean> classes = new HashMap<>();
    private final Map<JMethod, Boolean> constructors = new HashMap<>();
    private final NavigableMap<String, List<String>> found = new TreeMap<>(CallGraphText.BYTE_ORDER);

    /**
     * Creates the classes of a program.
     *
     * @param hierarchy the analysed program's class hierarchy
     * @param server the server class, the server getter's return type
     * @param client the client's classes
     */
    ServerSideClasses(final ClassHierarchy hierarchy, final JClass server, final ClientClasses client) {
        this.hierarchy = hierarchy;
        this.server = server;
        this.client = client;
    }

    /**
     * Returns whether no object of a class exists under the premise.
     *
     * @param type the class
     * @return whether it is a client class whose every constructor needs the server
     */
    boolean contains(final JClass type) {
        final Boolean known = this.classes.get(type);
        if (known != null) {
            return known;
        }
        final List<String> keys = new ArrayList<>();
        boolean every = this.client.contains(type);
        for (final JMethod method : type.getDeclaredMethods()) {
            if (every && method.isConstructor()) {
                every = this.needsServer(method);
                keys.add(CallGraphDump.key(method));
            }
        }
        final boolean result = every && !keys.isEmpty();
        if (result) {
            this.found.put(type.getName().replace('.', '/'), List.copyOf(keys));
        }
        this.classes.put(type, result);
        return result;
    }

    /** The classes {@link #contains} found so far, by name, each with the keys of its constructors. */
    NavigableMap<String, List<String>> found() {
        return Collections.unmodifiableNavigableMap(this.found);
    }

    /** Whether a constructor needs the server; a constructor call chain met again (no valid class file) does not. */
    private boolean needsServer(final JMethod constructor) {
        final Boolean known = this.constructors.get(constructor);
        if (known != null) {
            return known;
        }
        this.constructors.put(constructor, Boolean.FALSE);
        final boolean result = this.client.contains(constructor.getDeclaringClass())
                && (this.takesServer(constructor) || this.delegatesToServer(constructor));
        this.constructors.put(constructor, result);
        return result;
    }

    private boolean takesServer(final JMethod constructor) {
        for (final Type parameter : constructor.getParamTypes()) {
            if (parameter instanceof ClassType type
                    && type.getJClass() != null
                    && this.hierarchy.isSubclass(this.server, type.getJClass())) {
                return true;
            }
        }
        return false;
    }

    /** Whether the constructor calls a constructor on this, and every one it calls needs the server. */
    private boolean delegatesToServer(final JMethod constructor) {
        if (constructor.isAbstract() || constructor.isNative()) {
            return false;
        }
        final IR body = constructor.getIR();
        boolean any = false;
        for (final Stmt stmt : body.getStmts()) {
            if (stmt instanceof Invoke invoke
                    && invoke.getInvokeExp() instanceof InvokeSpecial special
                    && special.getBase().equals(body.getThis())
                    && special.getMethodRef().getName().equals(constructor.getName())) {
                final JMethod target = special.getMethodRef().resolveNullable();
                if (target == null || !this.needsServer(target)) {
                    return false;
                }
                any = true;
            }
        }
        return any;
    }
}
