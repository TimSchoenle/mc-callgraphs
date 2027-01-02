package de.timscho.mccallgraphs.solve;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.ir.exp.NewInstance;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ClassType;

/**
 * Analysis plugin of the premise that no integrated server runs in the session: no object of the server getter's
 * return type exists. The server getter is the probe profile's ({@link CallGraphRun#SERVER_GETTER}); its return type
 * names the server. Every allocation of a class instance whose class is that type or a subclass of it is dropped: the
 * variable it assigns never points to the allocated object, so nothing the server object would reach is reached
 * through it, and every receiver set loses it by points-to. Under {@link CallGraphRun#INSTANCE_OF_FOLD_OPTION} the
 * allocations of every class without an instance ({@link InstancelessClasses}) are dropped the same way.
 *
 * <p>Only allocations are dropped: an object the analysis creates without an allocation in code (an entry's receiver
 * or parameter object, a reflective allocation, a constructor reference's object) stays. The dropped sites the analysis reached are kept in the analysis
 * result under {@link #KEY}; the solved export carries them and {@link SolvedGraphDump} writes them beside the graph.
 */
public final class NoServerPlugin implements Plugin {

    /** The key of the dropped sites ({@link Sites}) in the pointer analysis result. */
    static final String KEY = NoServerPlugin.class.getName();

    private @Nullable Solver solver;
    private @Nullable JClass server;
    private Set<String> instanceless = Set.of();
    private final Sites sites = new Sites();

    /** Creates the plugin; the analysis instantiates it by name. */
    public NoServerPlugin() {
        // The analysis sets the solver before any other call.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
        this.instanceless = Set.copyOf(CallGraphRun.instancelessClasses());
    }

    @Override
    public void onStart() {
        this.serverClass();
        CallGraphDump.require(this.solver).getResult().storeResult(KEY, this.sites);
    }

    @Override
    public void onNewStmt(final Stmt stmt, final JMethod container) {
        if (stmt instanceof New allocation
                && allocation.getRValue() instanceof NewInstance instance
                && instance.getType().getJClass() != null
                && this.isInstanceless(instance.getType().getJClass())) {
            this.sites.add(container, allocation);
            CallGraphDump.require(this.solver)
                    .getLeftOut()
                    .add(this.ruleOf(instance.getType().getJClass()), container, allocation, instance.getType());
        }
    }

    /** The premise that leaves a class without an instance, by its name in the key of the run. */
    private String ruleOf(final JClass type) {
        return CallGraphDump.require(this.solver).getHierarchy().isSubclass(this.serverClass(), type)
                ? CallGraphRun.SERVER_GETTER_LINE
                : CallGraphRun.INSTANCE_OF_FOLD_OPTION;
    }

    @Override
    public void onNewCSMethod(final CSMethod method) {
        final List<New> dropped = this.sites.byMethod.get(method.getMethod());
        if (dropped == null) {
            return;
        }
        final Solver current = CallGraphDump.require(this.solver);
        final CSManager manager = current.getCSManager();
        final Context context = method.getContext();
        for (final New allocation : dropped) {
            final Obj object = current.getHeapModel().getObj(allocation);
            current.addPointerFilter(
                    manager.getCSVar(context, allocation.getLValue()), pointed -> !object.equals(pointed.getObject()));
        }
    }

    private boolean isInstanceless(final JClass type) {
        return this.instanceless.contains(type.getName().replace('.', '/'))
                || CallGraphDump.require(this.solver).getHierarchy().isSubclass(this.serverClass(), type);
    }

    /** The server class, resolved on first use: the analysis reports the entry's statements before it starts plugins. */
    private JClass serverClass() {
        JClass type = this.server;
        if (type == null) {
            type = serverType(CallGraphDump.require(this.solver).getHierarchy(), CallGraphRun.serverGetter());
            this.server = type;
        }
        return type;
    }

    /**
     * The class the server getter returns.
     *
     * @throws IllegalArgumentException if the getter is not a method key {@code owner#name(descriptor)}
     * @throws IllegalStateException if the program declares no such method, or it returns no class of the program
     */
    static JClass serverType(final ClassHierarchy hierarchy, final String getter) {
        final int hash = getter.indexOf('#');
        if (hash <= 0) {
            throw new IllegalArgumentException("not a method key owner#name(desc): " + getter);
        }
        final JClass owner = hierarchy.getClass(getter.substring(0, hash).replace('/', '.'));
        if (owner != null) {
            for (final JMethod method : owner.getDeclaredMethods()) {
                if (CallGraphDump.key(method).equals(getter)) {
                    if (method.getReturnType() instanceof ClassType type && type.getJClass() != null) {
                        return type.getJClass();
                    }
                    throw new IllegalStateException("the server getter " + getter + " returns no class of the program");
                }
            }
        }
        throw new IllegalStateException("the analysed program declares no server getter " + getter);
    }

    /** The allocations the plugin dropped, by the method that holds them. */
    static final class Sites {

        private final Map<JMethod, List<New>> byMethod = new HashMap<>();

        private Sites() {}

        private void add(final JMethod container, final New allocation) {
            this.byMethod
                    .computeIfAbsent(container, method -> new ArrayList<>())
                    .add(allocation);
        }

        /** The dropped allocations per container method, read-only. */
        Map<JMethod, List<New>> byMethod() {
            return java.util.Collections.unmodifiableMap(this.byMethod);
        }
    }

    /**
     * Returns one row per dropped site, {@code method \t bci \t allocated class}, sorted by UTF-8 bytes; the bci is -1
     * where the client jar holds no code of the method.
     *
     * @param byMethod the dropped allocations per container method, statements of the container's IR
     * @param index the bytecode index of the client jar
     * @return the rows
     */
    static NavigableSet<String> rows(final Map<JMethod, List<New>> byMethod, final BciIndex index) {
        final NavigableSet<String> rows = new TreeSet<>(CallGraphText.BYTE_ORDER);
        byMethod.forEach((method, dropped) -> {
            final String methodKey = CallGraphDump.key(method);
            final List<BciIndex.Site> instructions = index.allocations(
                    method.getDeclaringClass().getName().replace('.', '/'),
                    methodKey.substring(methodKey.indexOf('#') + 1));
            final List<New> allocations = SyntheticSites.allocations(method);
            for (final New allocation : dropped) {
                final int bci = instructions == null
                        ? -1
                        : SyntheticSites.allocationBci(
                                methodKey, allocations, allocations.indexOf(allocation), instructions);
                rows.add(methodKey + "\t" + bci + "\t"
                        + allocation.getRValue().getType().getName().replace('.', '/'));
            }
        });
        return rows;
    }
}
