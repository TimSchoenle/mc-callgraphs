package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What the solver itself says it does not know: for each method how its body was read, and the marks at its places. */
final class Marks {
    private static final Method NONE = new Method("", new BitSet(), List.of());

    private final Map<String, Method> methods = new LinkedHashMap<>();

    private Marks() {}

    /**
     * The marks of a method.
     *
     * @param state how its body was read
     * @param nulls the variables that hold nothing but null
     * @param rows all marks, each in its cells: the place, the kind and what belongs to it
     */
    record Method(String state, BitSet nulls, List<List<String>> rows) {

        /** The marks at calls: each tells the statement of a call with targets that are not known. */
        List<List<String>> calls() {
            return this.rows.stream().filter(row -> row.get(1).equals("call")).toList();
        }
    }

    static Marks read(final Rows rows) throws IOException {
        final Marks marks = new Marks();
        Method method = NONE;
        while (rows.next()) {
            final List<String> cells = List.of(rows.row().split(" ", -1));
            if (cells.getFirst().equals("M")) {
                method = new Method(cells.get(2), new BitSet(), new ArrayList<>());
                marks.methods.put(cells.get(1), method);
            } else {
                method.rows.add(cells);
                if (cells.getFirst().startsWith("v")
                        && cells.get(1).equals("value")
                        && cells.get(2).equals("null")) {
                    method.nulls.set(Integer.parseInt(cells.getFirst().substring(1)));
                }
            }
        }
        return marks;
    }

    Map<String, Method> all() {
        return this.methods;
    }

    /** The marks of a method; none if the solver says nothing of it. */
    Method of(final String key) {
        return this.methods.getOrDefault(key, NONE);
    }

    boolean isNull(final String key, final String variable) {
        final int number = Integer.parseInt(variable);
        return number >= 0 && this.of(key).nulls.get(number);
    }

    /** The statement in the first cell of a mark at a place. */
    static int statement(final List<String> mark) {
        return Integer.parseInt(mark.getFirst().substring(0, mark.getFirst().indexOf('@')));
    }
}
