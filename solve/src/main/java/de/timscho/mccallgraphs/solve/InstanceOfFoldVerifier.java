package de.timscho.mccallgraphs.solve;

import java.util.Set;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.heap.Descriptor;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.pts.PointsToSet;

/**
 * The verify mode of {@link CallGraphRun#INSTANCE_OF_FOLD_OPTION}: fails the run when a variable points to an object of
 * a class whose {@code instanceof} tests were folded to false ({@link InstancelessClasses}). The objects of the entries
 * do not count: an entry's parameter object stands for any value of its declared type, which the premises restrict.
 * Nor can an allocation in code appear here, as {@link NoServerPlugin} drops and lists it: the mode finds the objects
 * made another way, such as by a constructor reference.
 */
public final class InstanceOfFoldVerifier implements Plugin {

    private Set<String> classes = Set.of();

    /** Creates the plugin; the analysis instantiates it by name. */
    public InstanceOfFoldVerifier() {
        // The analysis sets the solver before any other call.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.classes = Set.copyOf(CallGraphRun.instancelessClasses());
    }

    @Override
    public void onNewPointsToSet(final CSVar variable, final PointsToSet objects) {
        for (final CSObj object : objects) {
            final String type = object.getObject().getType().getName().replace('.', '/');
            if (this.classes.contains(type) && !isEntryObject(object)) {
                throw new IllegalStateException("the instanceof tests of " + type + " are folded to false, but "
                        + variable.getVar() + " of " + variable.getVar().getMethod() + " points to " + object);
            }
        }
    }

    private static boolean isEntryObject(final CSObj object) {
        return object.getObject() instanceof final MockObj mock && Descriptor.ENTRY_DESC.equals(mock.getDescriptor());
    }
}
