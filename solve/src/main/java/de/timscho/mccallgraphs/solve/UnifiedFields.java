package de.timscho.mccallgraphs.solve;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Checks that every object of one unified base has the same fields, in the same order.
 *
 * @param <B> the bases
 * @param <F> the fields
 */
final class UnifiedFields<B, F> {

    private final Map<B, List<F>> fieldsByBase = new HashMap<>();

    /**
     * Records the fields of an object of a base, or compares them with those of the base's first object.
     *
     * @throws IllegalStateException if they differ
     */
    void check(final B base, final List<F> fields) {
        final List<F> known = this.fieldsByBase.putIfAbsent(base, List.copyOf(fields));
        if (known != null && !known.equals(fields)) {
            throw new IllegalStateException("unified summaries: two objects of the base " + base
                    + " have different fields: " + known + " and " + fields);
        }
    }
}
