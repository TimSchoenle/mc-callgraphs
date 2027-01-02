package de.timscho.mccallgraphs.solve;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.Var;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.type.ClassType;

/**
 * The objects the serialization field reflector's store may fill under option {@code serial-fills-created}
 * ({@link CallGraphRun#SERIAL_FILLS_CREATED_OPTION}): those a variable of {@link StreamFilledObjects} holds, in any
 * context. An object may reach the store's object variable before it reaches such a variable, so the store's variables
 * are kept and {@link VarHandlePlugin} fills an object as soon as both hold it. A heap object of the analysis stands for
 * the same run-time objects in every variable, so an object a run fills is held by both.
 */
final class SerialFills {

    /** Fills one object by the stores of a variable in its context. */
    interface Filler {
        void fill(CSVar store, List<VarHandlePlugin.Coarse> accesses, CSObj object);
    }

    private final Solver solver;
    private final Filler filler;
    private final Predicate<JClass> fillable;
    private final Set<Var> sources = new HashSet<>();
    private final Set<CSObj> created = new HashSet<>();

    /** The stores' object variables in their contexts, with their stores. */
    private final Map<CSVar, List<VarHandlePlugin.Coarse>> bases = new LinkedHashMap<>();

    /**
     * Creates the rule of one analysis.
     *
     * @param solver the analysis's solver
     * @param filler fills an object
     * @param fillable whether the reflector has a field to fill in an object of a class
     */
    SerialFills(final Solver solver, final Filler filler, final Predicate<JClass> fillable) {
        this.solver = solver;
        this.filler = filler;
        this.fillable = fillable;
    }

    /** Takes the variables a store's objects come from, with the objects they hold already. */
    void addSources(final Set<Var> variables) {
        for (final Var variable : variables) {
            if (this.sources.add(variable)) {
                for (final CSVar known : List.copyOf(this.solver.getCSManager().getCSVarsOf(variable))) {
                    this.create(this.solver.getPointsToSetOf(known));
                }
            }
        }
    }

    /** Takes new objects of any variable; those of a found variable are filled where a store holds them. */
    void newObjects(final CSVar variable, final PointsToSet objects) {
        if (this.sources.contains(variable.getVar())) {
            this.create(objects);
        }
    }

    /** Whether the stores of a variable fill an object now; if not, they do once it is created. */
    boolean fills(final CSVar base, final List<VarHandlePlugin.Coarse> stores, final CSObj object) {
        this.bases.putIfAbsent(base, stores);
        return this.created.contains(object);
    }

    private void create(final @Nullable PointsToSet objects) {
        if (objects == null) {
            return;
        }
        for (final CSObj object : objects) {
            if (this.created.add(object)) {
                for (final Map.Entry<CSVar, List<VarHandlePlugin.Coarse>> store : List.copyOf(this.bases.entrySet())) {
                    final PointsToSet held = this.solver.getPointsToSetOf(store.getKey());
                    if (held != null && held.contains(object)) {
                        this.filler.fill(store.getKey(), store.getValue(), object);
                    }
                }
            }
        }
    }

    /**
     * What the rule did, for the log: the objects filled, those a store's variable holds but nothing created, and the
     * number of classes the latter are of, of which the stream makes no object in the analysis. A run may make one if the
     * stream names the class ({@link StreamOpenCalls}); no object stands for it.
     */
    String summary() {
        long filled = 0;
        long leftOut = 0;
        final Set<JClass> missing = new HashSet<>();
        for (final CSVar base : this.bases.keySet()) {
            final PointsToSet held = this.solver.getPointsToSetOf(base);
            if (held != null) {
                for (final CSObj object : held) {
                    if (this.created.contains(object)) {
                        filled++;
                    } else {
                        leftOut++;
                        if (object.getObject().getType() instanceof ClassType type
                                && this.fillable.test(type.getJClass())) {
                            missing.add(type.getJClass());
                        }
                    }
                }
            }
        }
        for (final CSObj object : this.created) {
            if (object.getObject().getType() instanceof ClassType type) {
                missing.remove(type.getJClass());
            }
        }
        return filled + " objects filled, " + leftOut + " left out, " + missing.size()
                + " classes of these without an object from the stream; objects made by "
                + StreamFilledObjects.describe(this.sources);
    }
}
