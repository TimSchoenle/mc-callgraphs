package de.timscho.mccallgraphs.solve.digest;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The flows from variable to variable that have a rule's or a plug-in's name and that an ordinary call could give as
 * well.
 *
 * <p>The solver keeps such a row only if the named one came first. So whether the call gives the same flow must be known
 * before the row counts.
 */
final class NamedFlows {

    private final List<Row> rows = new ArrayList<>();
    private final Map<Integer, Set<Integer>> callees = new HashMap<>();
    private final Map<String, String> texts = new HashMap<>();

    /**
     * From one variable to another.
     *
     * @param source the one
     * @param target the other
     */
    record Flow(long source, long target) {}

    /**
     * A row.
     *
     * @param flow the variables
     * @param isResult whether the flow goes from a returned variable to the caller, or from the caller to a parameter
     * @param kind what the row's sum goes by, with the kind of the flow as its last word
     * @param isAdded whether a call gives it that a plug-in added
     * @param filter the filter, {@code -} for none
     */
    record Row(Flow flow, boolean isResult, String kind, boolean isAdded, String filter) {}

    void add(final Row row) {
        final int source = Spot.method(row.flow().source());
        final int target = Spot.method(row.flow().target());
        this.callees
                .computeIfAbsent(row.isResult() ? target : source, caller -> new HashSet<>())
                .add(row.isResult() ? source : target);
        this.rows.add(
                new Row(row.flow(), row.isResult(), this.once(row.kind()), row.isAdded(), this.once(row.filter())));
    }

    private String once(final String text) {
        return this.texts.computeIfAbsent(text, same -> same);
    }

    List<Row> rows() {
        return this.rows;
    }

    /** The methods that a flow joins with this one as their caller. */
    Set<Integer> callees(final int caller) {
        return this.callees.getOrDefault(caller, Set.of());
    }

    Set<Integer> callers() {
        return this.callees.keySet();
    }
}
