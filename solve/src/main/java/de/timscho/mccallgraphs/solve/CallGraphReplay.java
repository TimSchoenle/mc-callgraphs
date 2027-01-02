package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import pascal.taie.World;
import pascal.taie.analysis.pta.plugin.reflection.ProxyClasses;
import pascal.taie.ir.IR;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.Type;
import pascal.taie.language.type.TypeSystem;

/**
 * Resolves the ids of a {@link SolvedGraph} back to the program the solve analysed, in a JVM that holds that program's
 * world (the solve's own, or one built afresh from the same inputs, {@link CallGraphRun#replay}): a method id to its {@link JMethod} by key, a site reference to the {@link Invoke} of its container's
 * IR.
 *
 * <p>Every method is resolved and checked when the replay is created, before any use: its key must name a method its
 * class declares, and the IR fingerprint of a method the solve reached with a body must equal the exported one (a
 * method without either has the zero fingerprint). A mismatch means the world is not the one the solve saw, so the
 * replay is refused, naming the method's key.
 */
final class CallGraphReplay {

    private final SolvedGraph graph;
    private final JMethod[] methods;

    private CallGraphReplay(final SolvedGraph graph, final JMethod[] methods) {
        this.graph = graph;
        this.methods = methods;
    }

    /**
     * Resolves and checks every method of an export.
     *
     * <p>Cost: one key per declared method of each class the export names (built once per class) and one fingerprint
     * per reached method with a body, over the IR the solve already built, so the work is linear in the exported
     * methods' IR and builds no IR the solve did not; it holds one array of the export's methods.
     *
     * @param graph the export
     * @param hierarchy the class hierarchy of the world the solve analysed
     * @return the replay
     * @throws IllegalStateException if a key names no declared method or a method's IR differs from the solve's
     */
    static CallGraphReplay resolve(final SolvedGraph graph, final ClassHierarchy hierarchy) {
        final WriterStep step = WriterStep.begin("graph: methods found again");
        final SolvedGraph.Program program = graph.program();
        final String[] keys = program.methodKeys();
        final JMethod[] methods = new JMethod[keys.length];
        final Map<JClass, Map<String, JMethod>> declared = new HashMap<>();
        for (int id = 0; id < keys.length; id++) {
            final JMethod method = declaredMethod(keys[id], id, hierarchy, declared);
            requireFingerprint(program, id, method);
            methods[id] = method;
        }
        step.end();
        return new CallGraphReplay(graph, methods);
    }

    /**
     * Returns the export the replay resolves.
     *
     * @return the export
     */
    SolvedGraph graph() {
        return this.graph;
    }

    /**
     * Returns the method of an id.
     *
     * @param id the method id
     * @return the method
     */
    JMethod method(final int id) {
        return this.methods[id];
    }

    /**
     * Returns the call a site reference names in its container's IR.
     *
     * @param method the container's method id
     * @param siteRef the site reference ({@link SolvedGraph#siteRef})
     * @return the call
     * @throws IllegalArgumentException if the reference names a synthetic call, which no IR holds, a call of a
     *     container the solve did not reach, whose IR was never checked against the solve's, or no call of the
     *     container's IR
     */
    Invoke invoke(final int method, final int siteRef) {
        final String key = this.graph.program().methodKeys()[method];
        if (SolvedGraph.isSynthetic(siteRef)) {
            throw new IllegalArgumentException("the site reference " + siteRef + " in " + key
                    + " names the synthetic call " + SolvedGraph.siteIndex(siteRef) + ", which no IR holds");
        }
        if ((this.graph.program().methodFlags()[method] & SolvedGraph.REACHED) == 0) {
            throw new IllegalArgumentException("the site reference " + siteRef + " names a call in " + key
                    + ", which the solve did not reach, so its IR was never checked against the solve's");
        }
        final JMethod container = this.methods[method];
        if (container.isAbstract()) {
            throw new IllegalArgumentException(
                    "the site reference " + siteRef + " names a call in " + key + ", which has no body");
        }
        final List<Stmt> statements = container.getIR().getStmts();
        final int index = SolvedGraph.siteIndex(siteRef);
        if (index >= statements.size() || !(statements.get(index) instanceof Invoke invoke)) {
            throw new IllegalArgumentException("the statement " + index + " of " + key + " is no call of its IR");
        }
        return invoke;
    }

    /**
     * The class of a name; a class {@code java.lang.reflect.Proxy} makes at run time is found by no lookup by name, and a
     * world built afresh does not hold it: it is made from its name.
     */
    private static @Nullable JClass owner(final String name, final ClassHierarchy hierarchy) {
        final JClass known = hierarchy.getClass(name);
        return known != null
                ? known
                : ProxyClasses.byName(hierarchy, World.get().getTypeSystem(), name);
    }

    private static JMethod declaredMethod(
            final String key,
            final int id,
            final ClassHierarchy hierarchy,
            final Map<JClass, Map<String, JMethod>> declared) {
        final int hash = key.indexOf('#');
        if (hash <= 0) {
            throw new IllegalStateException("the method " + id + " has no key of the form owner#name(desc): " + key);
        }
        final JClass owner = owner(key.substring(0, hash).replace('/', '.'), hierarchy);
        if (owner == null) {
            throw new IllegalStateException("the world holds no class of the solve's method " + key);
        }
        final Map<String, JMethod> methods = declared.computeIfAbsent(owner, CallGraphReplay::byKey);
        JMethod method = methods.get(key);
        if (method == null && owner.isPhantom()) {
            method = phantomMethod(owner, key, hierarchy);
            if (method != null) {
                methods.put(key, method);
            }
        }
        if (method == null) {
            throw new IllegalStateException("the class " + owner.getName() + " declares no method " + key);
        }
        return method;
    }

    /**
     * The method of a phantom class a key names, made by resolving a reference to it as the solve's calls into the class
     * did: a world built afresh holds a phantom class's methods only once something resolved a call to them. Null if
     * the reference resolves to no method of that key.
     */
    private static @Nullable JMethod phantomMethod(
            final JClass owner, final String key, final ClassHierarchy hierarchy) {
        final int open = key.indexOf('(');
        final int close = key.indexOf(')', open);
        if (open < 0 || close < 0) {
            throw new IllegalStateException("the method key " + key + " has no descriptor");
        }
        final TypeSystem types = World.get().getTypeSystem();
        final List<Type> parameters = new ArrayList<>();
        int at = open + 1;
        while (at < close) {
            final int end = descriptorEnd(key, at);
            parameters.add(types.getType(typeName(key.substring(at, end))));
            at = end;
        }
        final Type result = types.getType(typeName(key.substring(close + 1)));
        final String name = key.substring(key.indexOf('#') + 1, open);
        final JMethod method = hierarchy.resolveMethod(MethodRef.get(owner, name, parameters, result, false));
        return method != null && CallGraphDump.key(method).equals(key) ? method : null;
    }

    /** The end of the field descriptor that starts at an index of a text. */
    private static int descriptorEnd(final String text, final int start) {
        int at = start;
        while (text.charAt(at) == '[') {
            at++;
        }
        return text.charAt(at) == 'L' ? text.indexOf(';', at) + 1 : at + 1;
    }

    /** The type name of a field descriptor, as the type system names it ({@code int[]}, {@code java.lang.String}). */
    private static String typeName(final String descriptor) {
        if (descriptor.startsWith("[")) {
            return typeName(descriptor.substring(1)) + "[]";
        }
        return switch (descriptor.charAt(0)) {
            case 'V' -> "void";
            case 'Z' -> "boolean";
            case 'B' -> "byte";
            case 'C' -> "char";
            case 'S' -> "short";
            case 'I' -> "int";
            case 'J' -> "long";
            case 'F' -> "float";
            case 'D' -> "double";
            case 'L' -> descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
            default -> throw new IllegalStateException("not a field descriptor: " + descriptor);
        };
    }

    private static Map<String, JMethod> byKey(final JClass owner) {
        final Map<String, JMethod> methods = new HashMap<>();
        owner.getDeclaredMethods().forEach(method -> methods.put(CallGraphDump.key(method), method));
        // A phantom class declares no methods; the solve's calls into it resolved to the phantom methods it holds.
        owner.getPhantomMethods().forEach(method -> methods.put(CallGraphDump.key(method), method));
        return methods;
    }

    /** Refuses a method whose IR fingerprint differs from the one the solve exported. */
    private static void requireFingerprint(final SolvedGraph.Program program, final int id, final JMethod method) {
        final int width = SolvedGraph.FINGERPRINT_WIDTH;
        final int[] exported = Arrays.copyOfRange(program.fingerprints(), id * width, (id + 1) * width);
        final int[] actual;
        // A native method's IR is the one the native model builds, whose calls are IR sites of the export.
        if ((program.methodFlags()[id] & SolvedGraph.REACHED) != 0 && !method.isAbstract()) {
            final IR ir = method.getIR();
            actual = SolvedExport.fingerprint(ir, ir.invokes(true).toList());
        } else {
            actual = new int[width];
        }
        if (!Arrays.equals(exported, actual)) {
            throw new IllegalStateException("the IR of " + program.methodKeys()[id]
                    + " differs from the one the solve saw: fingerprint " + Arrays.toString(actual) + ", exported "
                    + Arrays.toString(exported));
        }
    }
}
