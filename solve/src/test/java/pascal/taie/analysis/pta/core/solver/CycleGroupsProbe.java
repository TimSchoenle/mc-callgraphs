package pascal.taie.analysis.pta.core.solver;

import java.util.List;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.plugin.Plugin;

/**
 * A test plugin that records the groups of the fork's option {@code pfg-cycle-collapse} at each phase end, through the
 * solver's package-private test getter (hence this package): each group as the texts of its member pointers. Without
 * the option it records no group. Its last record stays until {@link #clear()}.
 */
public final class CycleGroupsProbe implements Plugin {

    private static List<List<String>> groups = List.of();

    private @Nullable Solver solver;

    /** Forgets the last record. */
    public static void clear() {
        groups = List.of();
    }

    /** The groups at the last phase end since {@link #clear()}, each as the texts of its member pointers. */
    public static List<List<String>> lastGroups() {
        return groups;
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
    }

    @Override
    public void onPhaseFinish() {
        if (!(this.solver instanceof DefaultSolver defaultSolver)) {
            throw new IllegalStateException("the probe needs the default solver, not " + this.solver);
        }
        final @Nullable CycleCollapse collapse = defaultSolver.cycleCollapseForTesting();
        groups = collapse == null
                ? List.of()
                : collapse.groupsForTesting().stream()
                        .map(group -> group.stream().map(Object::toString).toList())
                        .toList();
    }
}
