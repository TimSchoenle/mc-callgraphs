package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The classes of a result with the classes and interfaces above and below each. */
final class ClassTable {
    private static final String NO_CLASS = "-";

    private final Map<String, List<String>> above = new LinkedHashMap<>();
    private final Map<String, List<String>> below = new HashMap<>();
    private final Set<String> interfaces = new HashSet<>();
    private final Map<String, Set<String>> supers = new HashMap<>();

    private ClassTable() {}

    static ClassTable read(final Rows rows) throws IOException {
        final ClassTable table = new ClassTable();
        while (rows.next()) {
            final String[] cells = rows.row().split("\t", -1);
            final List<String> above = new ArrayList<>();
            add(above, cells[1]);
            for (final String one : cells[5].split(",", -1)) {
                add(above, one);
            }
            table.add(cells[0], above);
            if (cells[2].equals("interface")) {
                table.interfaces.add(cells[0]);
            }
        }
        return table;
    }

    private static void add(final List<String> above, final String name) {
        if (!name.isEmpty() && !name.equals(NO_CLASS)) {
            above.add(name);
        }
    }

    private void add(final String name, final List<String> ups) {
        this.above.put(name, ups);
        for (final String up : ups) {
            this.below.computeIfAbsent(up, _ -> new ArrayList<>()).add(name);
        }
    }

    /** The same table with {@code a.b.C} for {@code a/b/C}. */
    ClassTable dotted() {
        final ClassTable table = new ClassTable();
        this.above.forEach((name, ups) -> table.add(
                name.replace('/', '.'),
                ups.stream().map(up -> up.replace('/', '.')).toList()));
        this.interfaces.forEach(name -> table.interfaces.add(name.replace('/', '.')));
        return table;
    }

    Collection<String> names() {
        return Collections.unmodifiableSet(this.above.keySet());
    }

    boolean has(final String name) {
        return this.above.containsKey(name);
    }

    boolean isInterface(final String name) {
        return this.interfaces.contains(name);
    }

    /** The class above, then the interfaces a class names itself. Of an interface the first is Object. */
    List<String> above(final String name) {
        return this.above.getOrDefault(name, List.of());
    }

    boolean isRecord(final String name) {
        final List<String> ups = this.above(name);
        return !ups.isEmpty() && ups.getFirst().equals("java/lang/Record");
    }

    /** The class itself and everything above it. */
    Set<String> supers(final String name) {
        final Set<String> known = this.supers.get(name);
        if (known != null) {
            return known;
        }
        final Set<String> found = reached(name, this.above);
        this.supers.put(name, found);
        return found;
    }

    /** The class itself and everything below it. */
    Set<String> subs(final String name) {
        return reached(name, this.below);
    }

    boolean isBelow(final String name, final Collection<String> ups) {
        return !Collections.disjoint(this.supers(name), ups);
    }

    boolean isCollection(final String name) {
        final Set<String> ups = this.supers(name);
        return ups.contains("java/util/Collection") || ups.contains("java/util/Map");
    }

    private static Set<String> reached(final String name, final Map<String, List<String>> next) {
        final Set<String> found = new HashSet<>();
        final Deque<String> todo = new ArrayDeque<>(List.of(name));
        while (!todo.isEmpty()) {
            final String one = todo.pop();
            if (found.add(one)) {
                todo.addAll(next.getOrDefault(one, List.of()));
            }
        }
        return found;
    }
}
