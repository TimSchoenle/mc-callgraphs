package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Who writes some fields without a statement, by the flows of the solve. What only leaves a field is no write. A kind of
 * row this rule does not know is refused, as it could be one.
 */
final class FieldWriters {
    /** In a row of a list the source is {@code *}; a row {@code uses} says who it is. */
    private static final String OF = "of";

    /** Where a row of each kind has its target; -1 if it names none. */
    private static final Map<String, Integer> TARGETS = Map.of(
            "flow", 5,
            "flows", -1,
            "put", 3,
            "filter", 2,
            "left", 3,
            "uses", -1);

    /** Rows by which nothing flows. */
    private static final Set<String> NO_FLOW = Set.of("fields", "set", "nodes", "relay", "sum", "list");

    private static final List<byte[]> KNOWN = Stream.of(Stream.of(OF), TARGETS.keySet().stream(), NO_FLOW.stream())
            .flatMap(kinds -> kinds)
            .map(kind -> kind.getBytes(StandardCharsets.ISO_8859_1))
            .toList();

    private static final Pattern FIELD = Pattern.compile("f:([0-9]+):[0-9]+");
    private static final int SHOWN = 120;

    private FieldWriters() {}

    /** For each of the fields its writers: a method, or the start of a row that names none. */
    static Map<String, Set<String>> find(final RawResult raw, final Set<String> asked) throws IOException {
        final Map<Integer, String> fields = new HashMap<>();
        final List<String> all = raw.fields();
        for (int i = 0; i < all.size(); i++) {
            if (asked.contains(all.get(i))) {
                fields.put(i, all.get(i));
            }
        }
        final List<String> methods = new ArrayList<>(raw.methods().keySet());
        final Map<String, Set<String>> found = new TreeMap<>();
        try (Rows rows = raw.rows("flows")) {
            while (rows.next()) {
                if (!hasKnownKind(rows) || hasField(rows, fields.keySet())) {
                    final String row = rows.row();
                    final String field = fields.get(target(row));
                    if (field != null) {
                        found.computeIfAbsent(field, _ -> new HashSet<>()).add(writer(row, methods));
                    }
                }
            }
        }
        return found;
    }

    /** The place of the field the row writes to, or -1. */
    private static int target(final String row) throws IOException {
        final List<String> cells = cells(row);
        final Integer place = TARGETS.get(cells.getFirst());
        if (place == null) {
            if (NO_FLOW.contains(cells.getFirst())) {
                return -1;
            }
            throw new IOException("the flows have a row of a kind this rule does not know: " + shown(row));
        }
        final @Nullable Matcher field = place < 0 ? null : FIELD.matcher(cells.get(place));
        return field != null && field.matches() ? Integer.parseInt(field.group(1)) : -1;
    }

    private static List<String> cells(final String row) {
        final List<String> cells = List.of(row.split(" ", -1));
        return cells.getFirst().equals(OF) ? cells.subList(1, cells.size()) : cells;
    }

    private static String writer(final String row, final List<String> methods) {
        final List<String> cells = cells(row);
        if (cells.getFirst().equals("flow") && cells.get(4).startsWith("v:")) {
            final int method = Integer.parseInt(cells.get(4).split(":", -1)[1]);
            return method < methods.size() ? methods.get(method) : cells.get(4);
        }
        return shown(row);
    }

    private static String shown(final String row) {
        return row.substring(0, Math.min(SHOWN, row.length()));
    }

    /** Asked of the bytes, as the flows have some gigabytes and nearly no row names one of the fields. */
    private static boolean hasKnownKind(final Rows rows) {
        for (final byte[] kind : KNOWN) {
            final int end = rows.from() + kind.length;
            if (end < rows.to()
                    && rows.data()[end] == ' '
                    && Arrays.equals(rows.data(), rows.from(), end, kind, 0, kind.length)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a cell {@code f:<one of the fields>:<object>} stands in the row. */
    private static boolean hasField(final Rows rows, final Set<Integer> fields) {
        final byte[] data = rows.data();
        for (int i = rows.from() + 2; i < rows.to(); i++) {
            if (data[i] == ':' && data[i - 1] == 'f' && data[i - 2] == ' ') {
                int field = 0;
                int at = i + 1;
                while (at < rows.to() && data[at] >= '0' && data[at] <= '9') {
                    field = field * 10 + data[at] - '0';
                    at++;
                }
                if (fields.contains(field)) {
                    return true;
                }
            }
        }
        return false;
    }
}
