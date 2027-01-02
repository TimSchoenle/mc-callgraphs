package de.timscho.mccallgraphs.solve.digest;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The rows {@code flow} of one source, which stand together in the file.
 *
 * <p>Once everything may flow from one variable to another, the solver writes no further row for a flow between them that
 * lets only some types through. If that one came first, both have a row. So a row whose filter names types says nothing
 * beside one without a filter.
 */
final class SameSource {

    private static final String OTHER_KIND = "OTHER";

    private final List<String[]> rows = new ArrayList<>();
    private final Set<String> open = new HashSet<>();

    /** Whether a filter lets the objects of some types through and has no other rule. */
    static boolean isOfTypes(final String filter) {
        return filter.startsWith("type:") && !filter.contains("other:");
    }

    /** Whether the row has this source, or there is none yet. */
    boolean takes(final String source) {
        return this.rows.isEmpty() || this.rows.getFirst()[FlowRows.SOURCE].equals(source);
    }

    void add(final String[] cells) {
        this.rows.add(cells);
        if (cells[FlowRows.FILTER].equals(FlowRows.NO_FILTER) && !cells[FlowRows.KIND].equals(OTHER_KIND)) {
            this.open.add(cells[FlowRows.TARGET]);
        }
    }

    private boolean isCounted(final String[] cells) {
        return cells[FlowRows.KIND].equals(OTHER_KIND)
                || !isOfTypes(cells[FlowRows.FILTER])
                || !this.open.contains(cells[FlowRows.TARGET]);
    }

    /**
     * Gives the rows that count and forgets all.
     *
     * @param others takes the rows that do not
     */
    List<String[]> take(final Consumer<String[]> others) {
        final List<String[]> found = this.rows.stream().filter(this::isCounted).toList();
        this.rows.stream().filter(cells -> !this.isCounted(cells)).forEach(others);
        this.rows.clear();
        this.open.clear();
        return found;
    }
}
