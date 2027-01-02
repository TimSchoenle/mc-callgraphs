package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The class of every object of a result, and the word that says how the object came to be. */
final class ObjectTypes {
    private static final String MADE_BY_SOLVER = "mock";

    private final List<String> types = new ArrayList<>();
    private final List<String> kinds = new ArrayList<>();
    private final Map<String, String> known = new HashMap<>();

    private ObjectTypes() {}

    static ObjectTypes read(final Rows rows) throws IOException {
        final ObjectTypes objects = new ObjectTypes();
        while (rows.next()) {
            final String row = rows.row();
            final int end = row.indexOf('\t');
            objects.types.add(objects.shared(row.substring(0, end)));
            objects.kinds.add(objects.shared(kindIn(row, end + 1)));
        }
        return objects;
    }

    /** The first word of the description, and the second one too if the solver made the object. */
    private static String kindIn(final String row, final int from) {
        int end = word(row, from);
        if (row.startsWith(MADE_BY_SOLVER, from) && end < row.length() && row.charAt(end) == ' ') {
            end = word(row, end + 1);
        }
        return row.substring(from, end);
    }

    private static int word(final String row, final int from) {
        int end = from;
        while (end < row.length() && row.charAt(end) != ' ' && row.charAt(end) != '\t') {
            end++;
        }
        return end;
    }

    /** One copy of each text: there are some million objects and some thousand classes. */
    private String shared(final String text) {
        return this.known.computeIfAbsent(text, one -> one);
    }

    int size() {
        return this.types.size();
    }

    /** The class {@code a.b.C}, an array {@code a.b.C[]}, or {@code null}. */
    String dotted(final int object) {
        return this.types.get(object);
    }

    /** The class {@code a/b/C}. */
    String type(final int object) {
        return this.types.get(object).replace('.', '/');
    }

    String kind(final int object) {
        return this.kinds.get(object);
    }

    /** The word without the one that says that the solver made the object. */
    String plainKind(final int object) {
        final String kind = this.kinds.get(object);
        return kind.startsWith(MADE_BY_SOLVER + " ") ? kind.substring(MADE_BY_SOLVER.length() + 1) : kind;
    }
}
