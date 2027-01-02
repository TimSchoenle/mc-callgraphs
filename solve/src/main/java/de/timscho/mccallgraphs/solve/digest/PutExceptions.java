package de.timscho.mccallgraphs.solve.digest;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * The rows {@code put} of the plug-ins that hand on exceptions, as one row for each variable with all exceptions they put
 * there.
 *
 * <p>Each of these plug-ins lets the first one hand on everything that waits at that moment, its own exceptions and those of
 * others. The solver notes them for the plug-in at work. So the order of the work decides which of them have a row at a
 * variable and how the exceptions are divided between these rows; the same one may stand in two.
 */
final class PutExceptions {

    private static final String PLUGIN = "pascal.taie.analysis.pta.plugin.exception.ExceptionAnalysis";

    /** The kind the rows are counted as. */
    static final String KIND = "put PLUGIN " + PLUGIN;

    private static final Set<String> HAND_ON = Set.of(
            PLUGIN,
            "pascal.taie.analysis.pta.plugin.exception.ClassStartPlaces",
            "pascal.taie.analysis.pta.core.solver.CloneChecks");

    private static final String SET = "set ";

    /** The numbers of the sets put at each variable. */
    private final Map<String, Set<Integer>> sets = new HashMap<>();

    /**
     * The exceptions by the order in which they are met, and the place of each. There are few of them among all objects, so
     * the sets stay small with these places as their bits.
     */
    private final List<Integer> exceptions = new ArrayList<>();

    private final Map<Integer, Integer> places = new HashMap<>();

    static boolean isOf(final String plugin) {
        return HAND_ON.contains(plugin);
    }

    void add(final String variable, final int set) {
        this.sets.computeIfAbsent(variable, one -> new TreeSet<>()).add(set);
    }

    boolean isEmpty() {
        return this.sets.isEmpty();
    }

    /**
     * The sum of the rows. Reads the file a second time for the sets of variables with several rows: all sets together do
     * not fit into the memory.
     *
     * @param marks what stands for each set, made from its text
     */
    RowSum sum(final Path file, final Map<Integer, String> marks) throws IOException {
        final Map<Integer, BitSet> objects = this.objects(file);
        final RowSum sum = new RowSum();
        this.sets.forEach((variable, numbers) -> {
            final String held;
            if (numbers.size() == 1) {
                held = Objects.requireNonNull(marks.get(numbers.iterator().next()));
            } else {
                final BitSet all = new BitSet();
                numbers.forEach(number -> all.or(Objects.requireNonNull(objects.get(number))));
                held = Mark.of(this.text(all)).text();
            }
            sum.add(Mark.of(String.join(" ", KIND, variable, held)));
        });
        return sum;
    }

    /** As a row {@code set} names them. */
    private String text(final BitSet held) {
        return held.stream()
                .map(this.exceptions::get)
                .sorted()
                .mapToObj(Integer::toString)
                .collect(Collectors.joining(",", "[", "]"));
    }

    private int place(final int exception) {
        return this.places.computeIfAbsent(exception, one -> {
            this.exceptions.add(one);
            return this.exceptions.size() - 1;
        });
    }

    private Map<Integer, BitSet> objects(final Path file) throws IOException {
        final Set<Integer> wanted = new HashSet<>();
        this.sets.values().stream().filter(numbers -> numbers.size() > 1).forEach(wanted::addAll);
        final Map<Integer, BitSet> found = new HashMap<>();
        if (wanted.isEmpty()) {
            return found;
        }
        try (Rows rows = new Rows(file)) {
            for (String row = rows.next(); row != null && found.size() < wanted.size(); row = rows.next()) {
                if (row.startsWith(SET)) {
                    final String[] cells = row.split(" ", -1);
                    final int number = Integer.parseInt(cells[1]);
                    if (wanted.contains(number)) {
                        final BitSet objects = new BitSet();
                        Rows.objects(cells[2]).map(this::place).forEach(objects::set);
                        found.put(number, objects);
                    }
                }
            }
        }
        return found;
    }
}
