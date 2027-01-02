package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * The checksums a person accepted for a version, in its file {@code accepted.tsv}, and the comparison of a run with them.
 *
 * <p>A row names a side, a part of the result, its size and its checksum. The parts are the files of the result, the calls
 * without their order, each kind of row of the flows, and the digest of all flows.
 */
final class AcceptedGraph {

    /** The file of the version, and the one a run writes in the same form. */
    static final String FILE = "accepted.tsv";

    static final int COLUMNS = 4;

    private static final String CALLS = "calls";
    private static final String FLOWS = "flows";

    /** Stands where a part has no size, or where its content is another one in two equal results. */
    private static final String NONE = "-";

    /**
     * Files that differ between two equal results: one names the solver, one holds checksums of packed files, and the numbers
     * in the third follow the order of the work. They only have to be there; the digest stands for the flows.
     */
    private static final Set<String> ONLY_THERE =
            Set.of("graph/key.pending", "raw2/facts.txt", "raw2/" + FLOWS + ".txt.gz");

    private AcceptedGraph() {}

    /**
     * What the version stores.
     *
     * @return size and checksum of each part of the result; empty if nobody has accepted a graph of this side
     */
    static Map<String, String> stored(final Repository repository) throws IOException, RefusedException {
        return repository.trial().isPresent() ? Map.of() : parts(repository.rows(FILE, COLUMNS));
    }

    /** The checksum of the accepted graph's calls. */
    static Optional<String> calls(final Repository repository) throws IOException, RefusedException {
        final String held = stored(repository).get(CALLS);
        return Optional.ofNullable(held).map(text -> text.substring(text.indexOf('\t') + 1));
    }

    /**
     * The rows of a result.
     *
     * @param side the side of the game
     * @param calls the checksum of the calls
     * @param sums the lines of {@link ResultSums}
     * @param flows the digest of the flows
     */
    static List<List<String>> rows(
            final Side side, final String calls, final List<String> sums, final DigestStep.Made flows) {
        final List<List<String>> rows = new ArrayList<>();
        rows.add(List.of(side.word(), CALLS, NONE, calls));
        for (final String line : sums) {
            final List<String> sum = List.of(line.split("\t", -1));
            final boolean onlyThere = ONLY_THERE.contains(sum.getFirst());
            rows.add(
                    List.of(side.word(), sum.getFirst(), onlyThere ? NONE : sum.get(1), onlyThere ? NONE : sum.get(2)));
        }
        for (final String line : flows.kinds()) {
            final List<String> kind = List.of(line.split(" ", -1));
            rows.add(List.of(side.word(), FLOWS + ":" + kind.getFirst(), kind.get(1), kind.get(2)));
        }
        rows.add(List.of(side.word(), FLOWS, NONE, flows.digest()));
        return List.copyOf(rows);
    }

    /**
     * Size and checksum by part.
     *
     * @throws RefusedException if two rows name the same part
     */
    static Map<String, String> parts(final List<List<String>> rows) throws RefusedException {
        final Map<String, String> parts = new LinkedHashMap<>();
        for (final List<String> row : rows) {
            if (parts.put(row.get(1), row.get(2) + "\t" + row.get(3)) != null) {
                throw new RefusedException(Fault.Kind.TABLE, FILE + ": two rows for " + row.get(1));
            }
        }
        return parts;
    }

    /** One line for each part that is not the same in both. */
    static List<String> differences(final Map<String, String> accepted, final Map<String, String> made) {
        final Set<String> names = new TreeSet<>(accepted.keySet());
        names.addAll(made.keySet());
        return names.stream()
                .filter(name -> !accepted.getOrDefault(name, "").equals(made.get(name)))
                .map(name -> name + "\taccepted\t" + accepted.getOrDefault(name, "missing") + "\tthis run\t"
                        + made.getOrDefault(name, "missing"))
                .toList();
    }
}
