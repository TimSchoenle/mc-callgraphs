package de.timscho.mccallgraphs.solve.digest;

import de.timscho.mccallgraphs.solve.digest.NamedFlows.Flow;
import de.timscho.mccallgraphs.solve.digest.NamedFlows.Row;
import de.timscho.mccallgraphs.solve.digest.Relay.Call;
import de.timscho.mccallgraphs.solve.digest.Relay.Hub;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Reads {@code flows.txt.gz} once, from its first row to its last.
 *
 * <p>The numbers of sets, lists and relays follow the order in which the solver worked. So each is replaced by the mark
 * of what it stands for, and the rows of a kind are summed. Rows at a hub are kept apart: which targets share a hub
 * follows that order, too. Three more things follow it and are written in one form: a flow that lets only some objects
 * through may stand alone or at a hub, of two plug-ins that put the same exceptions the first one is named, and a
 * plug-in is named for a flow only if no ordinary call gave it before.
 */
final class FlowRows {

    private static final Pattern OTHER = Pattern.compile("(\\bother:[^\\s,:]+:)(\\d+)");
    private static final Pattern HUB = Pattern.compile(
            "CallHubRelay\\((?<caller>\\d+)\\[(?<statement>.+)\\]\\{(?<nodes>\\d+)\\};(?<position>-?\\d+)\\)");
    private static final Pattern IN_BODY = Pattern.compile("(\\d+)(?:@-?\\d+)?");
    private static final Pattern LAST = Pattern.compile("# end (\\d+)");
    private static final String RESULT = "RETURN";
    private static final Set<String> PASSED = Set.of("PARAMETER_PASSING", RESULT);
    private static final String VARIABLE = "v:";
    private static final String AT_HUB = "hub";
    private static final String NO_FILTER = "-";
    private static final String OTHER_FILTER = "other:";
    private static final String FILTERED = "filter";

    /** Both put the exceptions of a class start, and the solver keeps the objects of the first one only. */
    private static final String EXCEPTIONS = "pascal.taie.analysis.pta.plugin.exception.ExceptionAnalysis";

    private static final String CLASS_STARTS = "pascal.taie.analysis.pta.plugin.exception.ClassStartPlaces";

    /** The cells of a row {@code flow}: the word, the rule, the plug-in, the kind, the source, the target, the filter. */
    private static final int KIND = 3;

    private static final int SOURCE = 4;
    private static final int TARGET = 5;
    private static final int FILTER = 6;

    /** How many cells name the kind of a row. */
    private static final Map<String, Integer> NAMING = Map.of("flow", 4, "put", 3);

    private static final int ROWS_IN_SUM = 5;

    private final Faults faults;
    private final Map<Integer, String> sets = new HashMap<>();
    private final Map<Integer, Mark> objects = new HashMap<>();
    private final Map<Integer, String> lists = new HashMap<>();
    private final Map<Integer, String> names = new HashMap<>();
    private final Map<Integer, Relay> relays = new HashMap<>();
    private final Map<Integer, long[]> nodes = new HashMap<>();
    private final SortedMap<String, RowSum> sums = new TreeMap<>();
    private final Ends ends = new Ends();
    private final NamedFlows named = new NamedFlows();
    /** For the relays that let only some objects through: the filter of each source and of each target that has one. */
    private final Map<Integer, Map<Long, String>> inFront = new HashMap<>();

    private final Map<Integer, Map<Long, String>> behind = new HashMap<>();

    private final Set<Mark> filters = new HashSet<>();
    private final Set<Mark> exceptionsAt = new HashSet<>();
    private final Set<Mark> passed = new HashSet<>();
    private final Set<Assignment> givenBack = new HashSet<>();

    private int list = -1;
    private int listSize;
    private final List<String> listRows = new ArrayList<>();

    /**
     * A variable of a method goes to another one of it.
     *
     * @param method the number of the method
     * @param source the number of the one
     * @param target the number of the other
     */
    record Assignment(int method, int source, int target) {}

    FlowRows(final Faults faults) {
        this.faults = faults;
    }

    /**
     * Reads the file.
     *
     * @throws IOException if it is not whole or has a row that is not known
     */
    void read(final Path file) throws IOException {
        final Map<String, Long> counted = new HashMap<>();
        final Map<String, Long> said = new HashMap<>();
        long total = 0;
        String last = "";
        try (Rows rows = new Rows(file)) {
            for (String row = rows.next(); row != null; row = rows.next()) {
                total++;
                last = row;
                final String kind = row.substring(0, Math.max(row.indexOf(' '), 0));
                counted.merge(named(kind, row), 1L, Long::sum);
                if (kind.equals("sum")) {
                    final String[] cells = row.substring(kind.length() + 1).split(" ", -1);
                    said.put(
                            String.join(" ", Arrays.copyOf(cells, NAMING.getOrDefault(cells[0], 1))),
                            Long.parseLong(cells[ROWS_IN_SUM - 1]));
                } else if (!kind.equals("#")) {
                    this.row(kind, row);
                }
            }
        }
        this.endList();
        final Matcher end = LAST.matcher(last);
        if (!end.matches()) {
            throw new IOException("the last line is missing");
        }
        if (Long.parseLong(end.group(1)) != total - 2) {
            this.faults.add("another number of rows than the last line says", 1);
        }
        final Set<String> kinds = new TreeSet<>(counted.keySet());
        kinds.addAll(said.keySet());
        kinds.removeAll(Set.of("#", "sum"));
        this.faults.add(
                "a kind with another number of rows than its row `sum` says",
                kinds.stream()
                        .filter(kind -> !counted.getOrDefault(kind, 0L).equals(said.getOrDefault(kind, 0L)))
                        .count());
        this.ends.sort(this.relays.size());
        this.open();
    }

    /** Writes the filtered flows at hubs, and all at the hubs of added calls, as they would stand without the hub. */
    private void open() {
        for (final Relay relay : this.relays.values()) {
            final boolean isAdded = relay.hub().call().isAdded();
            if (!isAdded && !this.inFront.containsKey(relay.index()) && !this.behind.containsKey(relay.index())) {
                continue;
            }
            for (final long target : this.ends.targets(relay)) {
                for (final long source : this.ends.sources(relay)) {
                    this.open(relay, source, target, isAdded);
                }
            }
        }
    }

    private void open(final Relay relay, final long source, final long target, final boolean isAdded) {
        final String filter = this.filter(relay, source, target);
        if (isAdded) {
            this.passed(relay.isResult() ? RESULT : "PARAMETER_PASSING", source, target, filter);
        } else if (!filter.equals(NO_FILTER)) {
            this.filters.add(Mark.of(String.join(" ", FILTERED, Spot.text(source), Spot.text(target), filter)));
        }
    }

    /** A flow of a call that a plug-in added. */
    private void passed(final String kind, final long source, final long target, final String filter) {
        if (mayBeOrdinary(kind, filter)) {
            this.named.add(new Row(new Flow(source, target), kind.equals(RESULT), kind, true, filter));
        } else {
            this.passed.add(Mark.of(String.join(" ", kind, Spot.text(source), Spot.text(target), filter)));
        }
    }

    /** Whether an ordinary call could give such a flow: it passes each object to a parameter, but may filter a result. */
    private static boolean mayBeOrdinary(final String kind, final String filter) {
        return kind.equals(RESULT) || (PASSED.contains(kind) && filter.equals(NO_FILTER));
    }

    /**
     * The filter of a flow through a relay. In front of it stands that of an argument, which goes to each target in the
     * same way, and behind it that of a target.
     */
    private String filter(final Relay relay, final long source, final long target) {
        final String ofArgument =
                this.inFront.getOrDefault(relay.index(), Map.of()).getOrDefault(source, NO_FILTER);
        final String ofTarget =
                this.behind.getOrDefault(relay.index(), Map.of()).getOrDefault(target, NO_FILTER);
        if (ofArgument.equals(NO_FILTER)) {
            return ofTarget;
        }
        this.faults.add("a flow with a filter on both sides of a hub", ofTarget.equals(NO_FILTER) ? 0 : 1);
        return ofArgument;
    }

    private static String named(final String kind, final String row) {
        int end = kind.length();
        for (int cell = 1; cell < NAMING.getOrDefault(kind, 1); cell++) {
            final int next = row.indexOf(' ', end + 1);
            end = next < 0 ? row.length() : next;
        }
        return row.substring(0, end);
    }

    private void row(final String kind, final String row) throws IOException {
        if (kind.equals("of")) {
            final Plain plain = this.plain(row.substring(kind.length() + 1));
            this.listRows.add(plain == null ? AT_HUB : Mark.of(plain.text()).text());
            return;
        }
        this.endList();
        final String[] cells = row.split(" ", -1);
        switch (kind) {
            case "set" -> this.set(Integer.parseInt(cells[1]), cells[2]);
            case "nodes" -> this.nodes.put(Integer.parseInt(cells[1]), readNodes(cells[2]));
            case "list" -> {
                this.list = Integer.parseInt(cells[1]);
                this.listSize = Integer.parseInt(cells[2]);
            }
            case "relay" -> this.relay(Integer.parseInt(cells[1]), cells[2], Integer.parseInt(cells[3]));
            case "uses" -> this.add(kind, this.pointer(cells[1]) + " " + known(this.lists, cells[2]));
            default -> {
                final Plain plain = this.plain(row);
                if (plain != null && plain.kind().equals(FILTERED)) {
                    this.faults.add(
                            "a filtered flow that stands twice", this.filters.add(Mark.of(plain.text())) ? 0 : 1);
                } else if (plain != null) {
                    this.add(plain.kind(), plain.text());
                }
            }
        }
    }

    private void set(final int number, final String text) {
        this.sets.put(number, Mark.of(text).text());
        final BitSet bits = new BitSet();
        Rows.numbers(text.substring(1, text.length() - 1)).forEach(bits::set);
        this.objects.put(number, Mark.of(bits.toByteArray()));
    }

    /** The targets of a hub, each as the variable 0 of the method in its context. */
    private static long[] readNodes(final String text) throws IOException {
        final String[] parts = text.split(",", -1);
        final long[] found = new long[parts.length];
        for (int index = 0; index < parts.length; index++) {
            final int colon = parts[index].indexOf(':');
            found[index] = Spot.of(
                    Integer.parseInt(parts[index].substring(0, colon)),
                    0,
                    Integer.parseInt(parts[index].substring(colon + 1)));
        }
        return found;
    }

    private void relay(final int number, final String label, final int held) throws IOException {
        if (!label.startsWith("CallHubRelay(")) {
            this.names.put(number, Mark.of(label).text());
            this.add("relay-at-no-hub", label + " " + known(this.sets, held));
            return;
        }
        final Matcher hub = HUB.matcher(label);
        if (!hub.matches()) {
            throw new IOException("a hub with a label that is not known");
        }
        final Matcher statement = IN_BODY.matcher(hub.group("statement"));
        final int caller = Integer.parseInt(hub.group("caller"));
        final Call call = statement.matches()
                ? new Call(caller, Integer.parseInt(statement.group(1)), "")
                : new Call(caller, 0, hub.group("statement"));
        this.relays.put(
                number,
                new Relay(
                        this.relays.size(),
                        new Hub(call, Integer.parseInt(hub.group("nodes"))),
                        Integer.parseInt(hub.group("position")),
                        known(this.objects, held)));
    }

    private void endList() {
        if (this.list < 0) {
            return;
        }
        this.faults.add(
                "a list with another number of rows than it says", this.listRows.size() == this.listSize ? 0 : 1);
        Collections.sort(this.listRows);
        this.lists.put(this.list, Mark.of(String.join("", this.listRows)).text());
        this.listRows.clear();
        this.list = -1;
    }

    private void add(final String kind, final String text) {
        this.sums.computeIfAbsent(kind, one -> new RowSum()).add(Mark.of(text));
    }

    /**
     * A row at no hub.
     *
     * @param kind what its sum goes by
     * @param text the row without numbers that follow the order of the work
     */
    private record Plain(String kind, String text) {}

    /** The row without such numbers; null if it was put aside: a row at a hub, or of a call that a plug-in added. */
    private @Nullable Plain plain(final String row) throws IOException {
        final String[] cells = row.split(" ", -1);
        final int last = cells.length - 1;
        if (cells[last].contains(OTHER_FILTER)) {
            cells[last] = this.withoutSets(cells[last]);
        }
        switch (cells[0]) {
            case "flow" -> {
                if (!this.flow(cells)) {
                    return null;
                }
            }
            case "flows" -> this.replace(cells, 4, 5);
            case "put" -> this.put(cells);
            case FILTERED -> {
                cells[1] = this.pointer(cells[1]);
                cells[2] = this.pointer(cells[2]);
            }
            case "left" -> {
                cells[2] = this.pointer(cells[2]);
                cells[3] = this.pointer(cells[3]);
            }
            default -> {
                if (!cells[0].equals("fields")) {
                    throw new IOException("a kind of row that is not known");
                }
            }
        }
        return new Plain(
                String.join(" ", Arrays.copyOf(cells, NAMING.getOrDefault(cells[0], 1))), String.join(" ", cells));
    }

    private void put(final String[] cells) throws IOException {
        this.replace(cells, 3, 4);
        if (cells[2].equals(EXCEPTIONS) || cells[2].equals(CLASS_STARTS)) {
            cells[2] = EXCEPTIONS;
            // With one row each, the objects at a variable would be divided by who came first.
            this.faults.add(
                    "two rows for the exceptions at one variable", this.exceptionsAt.add(Mark.of(cells[3])) ? 0 : 1);
        }
    }

    private void replace(final String[] cells, final int pointer, final int set) throws IOException {
        cells[pointer] = this.pointer(cells[pointer]);
        cells[set] = known(this.sets, cells[set]);
    }

    private String withoutSets(final String filter) throws IOException {
        final Matcher matcher = OTHER.matcher(filter);
        final StringBuilder text = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(
                    text, Matcher.quoteReplacement(matcher.group(1) + known(this.sets, matcher.group(2))));
        }
        return matcher.appendTail(text).toString();
    }

    /** Whether the row goes into the sum of its kind; then its pointers are replaced. */
    private boolean flow(final String[] cells) throws IOException {
        if (cells[1].equals("HUB_RELAY")) {
            for (final int side : new int[] {SOURCE, TARGET}) {
                final Relay relay = cells[side].startsWith("x:")
                        ? this.relays.get(Integer.parseInt(cells[side].substring(2)))
                        : null;
                if (relay != null) {
                    this.atHub(relay, side == SOURCE, cells);
                    return false;
                }
            }
        }
        if (cells[1].equals("PASSED_ARGUMENT")) {
            final String[] source = cells[SOURCE].split(":", -1);
            final String[] target = cells[TARGET].split(":", -1);
            this.givenBack.add(new Assignment(
                    Integer.parseInt(source[1]), Integer.parseInt(source[2]), Integer.parseInt(target[2])));
        }
        cells[SOURCE] = this.pointer(cells[SOURCE]);
        cells[TARGET] = this.pointer(cells[TARGET]);
        return !this.isKept(cells);
    }

    /** Whether the row is counted elsewhere: as the flow of an added call, or once the calls are known. */
    private boolean isKept(final String[] cells) throws IOException {
        final boolean isAdded = cells[1].equals("ADDED_STATEMENT") && PASSED.contains(cells[KIND]);
        if (cells[SOURCE].startsWith(VARIABLE) && cells[TARGET].startsWith(VARIABLE)) {
            final long source = Spot.read(cells[SOURCE]);
            final long target = Spot.read(cells[TARGET]);
            if (isAdded) {
                this.passed(cells[KIND], source, target, cells[FILTER]);
                return true;
            }
            if (mayBeOrdinary(cells[KIND], cells[FILTER])) {
                this.named.add(new Row(
                        new Flow(source, target),
                        cells[KIND].equals(RESULT),
                        String.join(" ", Arrays.copyOf(cells, SOURCE)),
                        false,
                        cells[FILTER]));
                return true;
            }
        } else if (isAdded) {
            this.passed.add(Mark.of(String.join(" ", Arrays.copyOfRange(cells, KIND, cells.length))));
            return true;
        }
        return false;
    }

    private void atHub(final Relay relay, final boolean isTarget, final String[] cells) throws IOException {
        final String end = cells[isTarget ? TARGET : SOURCE];
        if (cells[KIND].equals(RESULT) != relay.isResult() || !end.startsWith(VARIABLE)) {
            this.faults.add("a hub's row of another kind", 1);
            return;
        }
        this.ends.add(relay.index(), isTarget, Spot.read(end));
        if (cells[FILTER].equals(NO_FILTER)) {
            return;
        }
        // Such a filter names the objects that pass it, here those of the whole hub. Without a hub it would name
        // others.
        this.faults.add(
                "a filter behind a hub whose rule is not known",
                isTarget && cells[FILTER].contains(OTHER_FILTER) ? 1 : 0);
        (isTarget ? this.behind : this.inFront)
                .computeIfAbsent(relay.index(), one -> new HashMap<>())
                .put(Spot.read(end), cells[FILTER]);
    }

    private String pointer(final String pointer) throws IOException {
        if (!pointer.startsWith("x:")) {
            return pointer;
        }
        final int number = Integer.parseInt(pointer.substring(2));
        if (this.relays.containsKey(number)) {
            this.faults.add("a hub in a row of another rule", 1);
            return "x:" + AT_HUB;
        }
        return "x:" + known(this.names, number);
    }

    private static <T> T known(final Map<Integer, T> things, final String number) throws IOException {
        return known(things, Integer.parseInt(number));
    }

    private static <T> T known(final Map<Integer, T> things, final int number) throws IOException {
        final @Nullable T found = things.get(number);
        if (found == null) {
            throw new IOException("a number that stands for nothing");
        }
        return found;
    }

    /** All relays of hubs. */
    List<Relay> relays() {
        return List.copyOf(this.relays.values());
    }

    /** The targets of a hub. */
    long[] nodes(final Hub hub) {
        return Objects.requireNonNull(this.nodes.get(hub.nodes()), "the targets of a hub");
    }

    Ends ends() {
        return this.ends;
    }

    /** Whether a relay may hold less than its sources. */
    boolean isFiltered(final Relay relay) {
        return this.inFront.containsKey(relay.index());
    }

    /** Whether a call gives its argument back as its result. */
    boolean isGivenBack(final Assignment assignment) {
        return this.givenBack.contains(assignment);
    }

    /** The flows that wait for {@link #settle}. */
    NamedFlows waiting() {
        return this.named;
    }

    /**
     * Counts the flows that were kept until the calls are known.
     *
     * @param given those of them that an ordinary call gives as well. They count without a name, as the solver would have
     *     kept no row with a name if the call had come first.
     */
    void settle(final Set<Flow> given) {
        for (final Row row : this.named.rows()) {
            final String flow =
                    Spot.text(row.flow().source()) + " " + Spot.text(row.flow().target()) + " " + row.filter();
            final boolean isGiven = given.contains(row.flow());
            // No solve has one. The filter of an ordinary argument is not known here, so such a row could not be left
            // out.
            this.faults.add("an argument that a call and a plug-in pass", isGiven && !row.isResult() ? 1 : 0);
            if (isGiven && row.isResult()) {
                if (!row.filter().equals(NO_FILTER)) {
                    this.filters.add(Mark.of(FILTERED + " " + flow));
                }
            } else if (row.isAdded()) {
                this.passed.add(Mark.of(row.kind().substring(row.kind().lastIndexOf(' ') + 1) + " " + flow));
            } else {
                this.add(row.kind(), row.kind() + " " + flow);
            }
        }
    }

    /** One line for each kind of row: its name, the number of rows and their sum. */
    List<String> lines() {
        final SortedMap<String, RowSum> all = new TreeMap<>(this.sums);
        all.put("passed-by-added-calls", RowSum.of(this.passed));
        if (!this.filters.isEmpty()) {
            all.put(FILTERED, RowSum.of(this.filters));
        }
        final List<String> lines = new ArrayList<>();
        all.forEach((kind, sum) -> lines.add(shown(kind) + " " + sum.text()));
        return lines;
    }

    private static String shown(final String kind) {
        return String.join(
                "/",
                Arrays.stream(kind.split(" ", -1))
                        .map(cell -> cell.substring(cell.lastIndexOf('.') + 1))
                        .toList());
    }
}
