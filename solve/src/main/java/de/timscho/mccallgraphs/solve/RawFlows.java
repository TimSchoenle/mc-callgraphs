package de.timscho.mccallgraphs.solve;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.analysis.graph.flowgraph.FlowKind;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.ArrayIndex;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.cs.element.CallHub;
import pascal.taie.analysis.pta.core.cs.element.InstanceField;
import pascal.taie.analysis.pta.core.cs.element.MockPointer;
import pascal.taie.analysis.pta.core.cs.element.Pointer;
import pascal.taie.analysis.pta.core.cs.element.StaticField;
import pascal.taie.analysis.pta.core.solver.FlowSum;
import pascal.taie.analysis.pta.core.solver.Identity;
import pascal.taie.analysis.pta.core.solver.PluginFlows;
import pascal.taie.analysis.pta.core.solver.PointerFlowEdge;
import pascal.taie.analysis.pta.core.solver.Transfer;
import pascal.taie.analysis.pta.core.solver.TypeFilter;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.InstanceFieldAccess;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadArray;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.Phi;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.ir.stmt.StoreField;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;

/**
 * {@code flows.txt.gz}, the flows and objects that no statement and no call edge names. Rows:
 * {@code fields <object> <object that keeps its fields>}, {@code set <number> <objects>} and {@code nodes <number> <method:context,...>} (each once, before the first row that names it),
 * {@code relay <number> <what it was made for> <set>}, then pointer by pointer in the order of the numbers of the other files what leaves or enters it:
 * {@code flow <rule> <plugin or -> <kind> <source> <target> <filters>}, {@code flows <rule> <plugin or -> <kind> <source> <set> <filters>} for such rows into every array of a set,
 * {@code uses <source> <list>} for the rows of a list, which stands before its first use as {@code list <number> <count>} and that many rows {@code of <row with * as source>}, {@code put <rule> <plugin or -> <target> <set>}, {@code filter <source> <target> <filters>} for an edge of a statement
 * or call that passes less than the statement says (a cast and a store into an array say their type themselves), and {@code left <kind> <source> <target>} for an edge of the finished graph that
 * nothing explains. At the end one row {@code sum <kind of row> <rule or -> <plugin or -> <kind of flow or -> <rows> <sum>} for every kind: how many rows it has and the sum of a hash of
 * each ({@link TextSum}). A pointer is {@code v:<method>:<variable>:<context>}, {@code f:<field>:<object>}, {@code s:<field>}, {@code a:<object>} (the elements of an array) or {@code x:<relay>},
 * which no other file knows; the numbers are those of the other files, a method's is its place in calls.bin.gz.
 *
 * <p>Three counts prove that no flow is lost between the solver and a reader. The solver counts and sums the pairs of every rule, plug-in and kind when it adds them; the walk does the same over
 * what it meets and must get the same ({@link #compare}). For each different flow the walk met, and for each put, one row must have been written. And a reader compares the rows it reads with the
 * rows {@code sum}. A wrong name for a pointer is seen by none of the three.
 *
 * <p>Several threads make the rows, each for a block of pointers that stand one behind the other ({@link Walker}). One thread takes the blocks in their order and gives out every number that
 * follows the order of the rows ({@link Crew}), so the file does not depend on the threads. Only some blocks are held at a time, so the memory does not grow with the number of rows, and nothing
 * has to be sorted afterwards. The file has another name until its last line stands: a file {@code flows.txt.gz} is whole.
 */
final class RawFlows {
    /** From so many arrays on a row {@code flows} names their set; below it every array has its own row, for a set has a row of its own. */
    private static final int MANY = 4;
    /** Stands for the source in the rows of a list. */
    private static final String SOURCE = "*";
    /** What the pointers of a block weigh together, about its edges. */
    private static final int BLOCK = 1 << 14;
    /** Around the hash of a set inside a row that is not written yet: the number of a set follows the order of the rows. */
    private static final char MARK = '\u0001';

    private static final Pattern MARKED = Pattern.compile(MARK + "([^" + MARK + "]+)" + MARK);

    private final RawPlaces places;
    private final CSManager manager;
    private final PluginFlows kept;
    private final Map<String, Integer> methods;
    private final Map<Var, Integer> helpers;
    private final int[] objects;
    private final Map<JField, Integer> fields;
    private final Map<String, Long> counts;
    private final Map<JMethod, Integer> known = new ConcurrentHashMap<>();
    /** The pointers by the solver's index, and the numbers of the relays by the same index. */
    private final Pointer[] byIndex;

    private final int[] relays;
    private final IdentityHashMap<Pointer, List<Map.Entry<PluginFlows.Put, PointsToSet>>> puts =
            new IdentityHashMap<>();
    /** An object that keeps the fields of others, and those others. */
    private final IdentityHashMap<CSObj, List<CSObj>> shared = new IdentityHashMap<>();

    private RawFlows(
            final RawPlaces places,
            final PluginFlows kept,
            final Map<String, Integer> methods,
            final Map<Var, Integer> helpers,
            final int[] objects,
            final Map<JField, Integer> fields,
            final Map<String, Long> counts) {
        this.places = places;
        this.kept = kept;
        this.manager = places.solver().getCSManager();
        this.methods = methods;
        this.helpers = helpers;
        this.objects = objects;
        this.fields = fields;
        this.counts = counts;
        final int[] largest = {-1};
        java.util.stream.Stream.concat(this.manager.pointers(), this.manager.mockPointers())
                .forEach(pointer -> largest[0] = Math.max(largest[0], pointer.getIndex()));
        this.byIndex = new Pointer[largest[0] + 1];
        java.util.stream.Stream.concat(this.manager.pointers(), this.manager.mockPointers())
                .forEach(pointer -> this.byIndex[pointer.getIndex()] = pointer);
        this.relays = new int[this.byIndex.length];
        Arrays.fill(this.relays, -1);
        kept.getPuts()
                .entrySet()
                .forEach(put -> this.puts
                        .computeIfAbsent(put.getKey().pointer(), _ -> new ArrayList<>(1))
                        .add(put));
    }

    /** Writes the file; a solve that did not keep the flows is an error, never an empty file. How many threads may make the rows: {@link WriterThreads#flows(boolean)}. */
    static void write(
            final Path directory,
            final RawPlaces places,
            final Map<String, String> program,
            final Map<Var, Integer> helpers,
            final int[] objects,
            final Map<JField, Integer> fields,
            final Map<String, Long> counts,
            final int threads)
            throws IOException {
        write(directory, places, program, helpers, objects, fields, counts, threads, BLOCK);
    }

    /** As above, with blocks of that weight: the file is the same with any weight and any number of threads. */
    static void write(
            final Path directory,
            final RawPlaces places,
            final Map<String, String> program,
            final Map<Var, Integer> helpers,
            final int[] objects,
            final Map<JField, Integer> fields,
            final Map<String, Long> counts,
            final int threads,
            final int block)
            throws IOException {
        final PluginFlows kept = places.solver().getPluginFlows();
        if (kept == null) {
            throw new IllegalStateException(
                    "the solve did not keep the flows without a statement: option pfg-plugin-flows");
        }
        final WriterStep step = WriterStep.begin("flows");
        final long started = System.nanoTime();
        final RawFlows flows =
                new RawFlows(places, kept, RawCalls.numbers(places, program), helpers, objects, fields, counts);
        final Path unfinished = directory.resolve("flows.txt.gz.part");
        try (Rows rows = new Rows(unfinished, WriterThreads.packers(threads))) {
            flows.keepers(rows);
            try (Crew crew = flows.new Crew(rows, threads, block)) {
                flows.relays(rows, crew);
                flows.variables(crew);
                flows.heap(crew);
                crew.finish();
            }
            flows.compare(rows);
            rows.sums();
            rows.end();
            counts.put("flow-rows", rows.written);
            counts.put("flow-sets", (long) rows.sets.size());
            counts.put("flow-node-sets", (long) rows.nodes.size());
            counts.put("flow-lists", (long) rows.lists.size());
        }
        Files.move(unfinished, directory.resolve("flows.txt.gz"), StandardCopyOption.ATOMIC_MOVE);
        counts.put("flow-pointers", (long) flows.byIndex.length);
        counts.put("flows-added", flows.flowsSeen);
        counts.put("edges", flows.edges);
        counts.put("edges-left", flows.left);
        counts.put("flow-ms", (System.nanoTime() - started) / 1_000_000);
        step.end();
    }

    /** What the solver counted when it added a flow or a put, what the walk met, and what stands in the file: three times the same, or there is no file. */
    private void compare(final Rows rows) {
        same("flows the solver added and the walk met", this.kept.getFlowSums(), this.flowsMet);
        final Map<PluginFlows.Origin, FlowSum> putSums = new HashMap<>(this.kept.getPutSums());
        putSums.values().removeIf(sum -> sum.count() == 0); // an empty set was offered
        same("puts the solver made and the walk met", putSums, this.putsMet);
        final Map<String, Long> written = new HashMap<>();
        rows.sums.forEach((kind, sum) -> {
            if (kind.startsWith("flow ") || kind.startsWith("put ")) {
                written.put(kind, sum.rows);
            }
        });
        rows.opened.forEach((kind, count) -> written.merge(kind, count, Long::sum));
        same("rows of the flows and puts met and rows written", this.expected, written);
    }

    private static void same(final String what, final Map<?, ?> one, final Map<?, ?> other) {
        if (!one.equals(other)) {
            throw new IllegalStateException("not the same " + what + ": " + one + " and " + other);
        }
    }

    // ---------- the file ----------

    /** How many rows, and the sum of the first 64 bits of a hash of each: the same in any order. The reader has the same rule. */
    private static final class TextSum {
        private long rows;
        private long sum;

        void add(final byte[] row) {
            this.rows++;
            long hash = 0xCBF2_9CE4_8422_2325L;
            for (final byte one : row) {
                hash = (hash ^ (one & 0xFF)) * 0x100_0000_01B3L;
            }
            hash = (hash ^ hash >>> 32) * 0x9E37_79B9_7F4A_7C15L; // the last letters reach the low bits too
            this.sum += hash ^ hash >>> 29;
        }

        void add(final TextSum other) {
            this.rows += other.rows;
            this.sum += other.sum;
        }
    }

    /** Rows as they come. A file without its last line is not whole; only {@link #end} writes that line. */
    static final class Rows implements AutoCloseable {
        private final OutputStream out;
        private long written;
        private final Map<String, TextSum> sums = new TreeMap<>();
        /** How many rows of each kind the uses of lists and the rows {@code flows} stand for. */
        private final Map<String, Long> opened = new HashMap<>();
        /** The numbers of the sets of objects and of nodes by the hash of their text. */
        private final Map<String, Integer> sets =
                new ConcurrentHashMap<>(); // the walkers look whether a set has its row

        private final Map<String, Integer> nodes = new HashMap<>();
        /** The lists by the hash of their rows, for two sums can say the same in another way. */
        private final Map<String, Shared> lists = new HashMap<>();

        Rows(final Path file, final int packers) throws IOException {
            this.out = new PackedBlocks(new BufferedOutputStream(Files.newOutputStream(file)), packers);
            this.out.write(RawFacts2.head("flows").getBytes(StandardCharsets.UTF_8));
        }

        void add(final String row) throws IOException {
            final byte[] bytes = row.getBytes(StandardCharsets.UTF_8);
            this.sums.computeIfAbsent(kind(row), _ -> new TextSum()).add(bytes);
            this.out.write(bytes);
            this.out.write('\n');
            this.written++;
        }

        /** Writes what a walker made; its sets and lists get their numbers here, in the order of the rows. */
        void add(final Block block) throws IOException {
            for (final Piece piece : block.pieces) {
                switch (piece) {
                    case Ready ready -> {
                        this.out.write(ready.bytes());
                        this.written += ready.rows();
                    }
                    case Open open -> {
                        final StringBuilder text = new StringBuilder();
                        final Matcher found = MARKED.matcher(open.row());
                        while (found.find()) {
                            found.appendReplacement(
                                    text,
                                    Integer.toString(this.number(
                                            "set", this.sets, found.group(1), block.named.get(found.group(1)))));
                        }
                        this.add(found.appendTail(text).toString());
                    }
                    case Use use -> {
                        final int number = this.used(use.list()).number;
                        this.add("uses " + use.source() + " " + number);
                    }
                }
            }
        }

        /** The kind of a row in four cells: what it is, and for a flow or a put its rule, its plug-in and the kind of the flow. */
        private static String kind(final String row) {
            final String[] cell = row.split(" ", 5);
            return cell[0].equals("flow")
                    ? String.join(" ", cell[0], cell[1], cell[2], cell[3])
                    : cell[0].equals("put") ? String.join(" ", cell[0], cell[1], cell[2], "-") : cell[0] + " - - -";
        }

        void sums() throws IOException {
            for (final Map.Entry<String, TextSum> one : List.copyOf(this.sums.entrySet())) {
                this.add(
                        "sum " + one.getKey() + " " + one.getValue().rows + " " + Long.toHexString(one.getValue().sum));
            }
        }

        /**
         * The number of a set by its text, written if it is new.
         *
         * @param text the text; null is right for a set that has its row already
         */
        int number(
                final String kind, final Map<String, Integer> numbers, final String hash, final @Nullable String text)
                throws IOException {
            final Integer number = numbers.get(hash);
            if (number != null) {
                return number;
            }
            if (text == null) {
                throw new IllegalStateException("a " + kind + " without a row and without a text");
            }
            numbers.put(hash, numbers.size());
            this.add(kind + " " + (numbers.size() - 1) + " " + text);
            return numbers.size() - 1;
        }

        /** A list: how many rows it has, then these; they count as rows of a kind of their own, each use of the list stands for all of them. */
        void list(final int number, final Collection<String> rows) throws IOException {
            this.add("list " + number + " " + rows.size());
            for (final String row : rows) {
                this.add("of " + row);
            }
        }

        /** The list that stands for this one, counted as used once more; written if it is the first with its rows. */
        private Shared used(final Shared list) throws IOException {
            if (list.as == null) {
                final Shared first = this.lists.putIfAbsent(list.hash, list);
                list.as = first == null ? list : first;
                if (first == null) {
                    list.number = this.lists.size() - 1;
                    this.list(list.number, list.rows);
                }
                list.rows = List.of(); // nobody asks for them again
            }
            list.as.uses++;
            return list.as;
        }

        void end() throws IOException {
            this.out.write((RawFacts2.END + this.written + "\n").getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public void close() throws IOException {
            this.out.close();
        }
    }

    /** 128 bits of a text's hash. */
    private static String hash(final String text) {
        return java.util.HexFormat.of().formatHex(RawFacts2.Sets.digest(text.getBytes(StandardCharsets.UTF_8)), 0, 16);
    }

    private static String text(final PluginFlows.Origin origin, final String between) {
        return origin.rule()
                + between
                + (origin.plugin() == null
                        ? "-"
                        : between.equals("-")
                                ? origin.plugin().getSimpleName()
                                : origin.plugin().getName());
    }

    private String text(final Iterable<CSObj> set, final int size) {
        final int[] held = new int[size];
        int used = 0;
        for (final CSObj object : set) {
            held[used++] = this.objects[object.getIndex()];
        }
        Arrays.sort(held);
        return Arrays.toString(held).replace(" ", "");
    }

    // ---------- the walk ----------

    private long flowsSeen;
    private final Map<PluginFlows.FlowGroup, FlowSum> flowsMet = new ConcurrentHashMap<>();
    private final Map<PluginFlows.Origin, FlowSum> putsMet = new ConcurrentHashMap<>();
    /** How many rows of each kind the flows and puts met must give, counted before they have a text. */
    private final Map<String, Long> expected = new HashMap<>();

    private long edges;
    private long left;

    private void keepers(final Rows rows) throws IOException {
        final Map<Integer, Integer> keepers = new TreeMap<>();
        // a copy: asking for a keeper no field ever needed makes one; it is not among the numbered objects and keeps
        // nothing
        List.copyOf(this.manager.getObjects()).forEach(object -> {
            final CSObj keeper = this.manager.getInstanceFieldBase(object);
            if (!object.equals(keeper) && keeper.getIndex() < this.objects.length) {
                this.shared.computeIfAbsent(keeper, _ -> new ArrayList<>()).add(object);
                keepers.put(this.objects[object.getIndex()], this.objects[keeper.getIndex()]);
            }
        });
        for (final Map.Entry<Integer, Integer> one : keepers.entrySet()) {
            rows.add("fields " + one.getKey() + " " + one.getValue());
        }
    }

    /** A relay with the hash of its name, by which the relays are numbered: the names of all relays together are too long to be held. */
    private record Relay(String hash, MockPointer pointer) {}

    /** Numbers the relays by their names and writes them. Two of one name get one number: a walk back then sees the ways of both, never fewer. */
    private void relays(final Rows rows, final Crew crew) throws IOException {
        final List<Relay> sorted = new ArrayList<>();
        this.manager.mockPointers().forEach(relay -> sorted.add(new Relay(hash(this.name(relay)), relay)));
        sorted.sort(Comparator.comparing(Relay::hash));
        final IdentityHashMap<PointsToSet, Integer> numbers = new IdentityHashMap<>();
        int number = -1;
        int from = 0;
        while (from < sorted.size()) {
            int end = from + 1;
            while (end < sorted.size()
                    && sorted.get(end).hash().equals(sorted.get(from).hash())) {
                end++;
            }
            number++;
            this.relay(rows, sorted.subList(from, end), number, numbers);
            from = end;
        }
        this.counts.put("relays", number + 1L);
        crew.pointers(sorted.stream().map(Relay::pointer).toList());
    }

    /** Writes the relays of one name under one number. The sets that were written already stand with their numbers in the last argument. */
    private void relay(
            final Rows rows,
            final List<Relay> same,
            final int number,
            final IdentityHashMap<PointsToSet, Integer> numbers)
            throws IOException {
        final boolean isOfSeveral = same.size() > 1;
        final Set<CSObj> held = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (final Relay one : same) {
            this.relays[one.pointer().getIndex()] = number;
            if (isOfSeveral) {
                one.pointer().objects().forEach(held::add);
            }
        }
        this.counts.merge("relays-of-one-name", same.size() - 1L, Long::sum);
        final MockPointer relay = same.getFirst().pointer();
        final PointsToSet own = isOfSeveral ? null : relay.getPointsToSet();
        Integer set = own == null ? null : numbers.get(own);
        if (set == null) {
            final String text = own == null ? this.text(held, held.size()) : this.text(own, own.size());
            set = rows.number("set", rows.sets, hash(text), text);
            if (own != null) {
                numbers.put(own, set);
            }
        }
        rows.add("relay " + number + " " + this.name(relay, rows) + " " + set);
    }

    private void variables(final Crew crew) throws IOException {
        final IdentityHashMap<JMethod, List<Var>> byMethod = new IdentityHashMap<>();
        for (final Var variable : this.manager.getVars()) {
            byMethod.computeIfAbsent(variable.getMethod(), _ -> new ArrayList<>())
                    .add(variable);
        }
        final List<JMethod> sorted = new ArrayList<>(byMethod.keySet());
        sorted.sort(Comparator.comparingInt(one -> one == null ? -1 : this.method(one)));
        final List<Var> all = new ArrayList<>();
        for (final JMethod method : sorted) {
            final List<Var> variables = Objects.requireNonNull(byMethod.get(method));
            variables.sort(Comparator.comparingInt(this::number));
            all.addAll(variables);
        }
        crew.walk(all, variable -> 4 * this.manager.getCSVarsOf(variable).size(), (walker, variable) -> {
            final List<CSVar> elements = new ArrayList<>(this.manager.getCSVarsOf(variable));
            elements.sort(
                    Comparator.comparingInt(one -> this.places.contextIds().getOrDefault(one.getContext(), -1)));
            elements.forEach(walker::all);
        });
    }

    private void heap(final Crew crew) throws IOException {
        final List<InstanceField> instance = new ArrayList<>(this.manager.getInstanceFields());
        instance.sort(Comparator.comparingInt((InstanceField field) -> this.fields.get(field.getField()))
                .thenComparingInt(field -> this.object(field.getBase())));
        crew.pointers(instance);
        final List<StaticField> statics = new ArrayList<>(this.manager.getStaticFields());
        statics.sort(Comparator.comparingInt(field -> this.fields.get(field.getField())));
        crew.pointers(statics);
        final List<ArrayIndex> arrays = new ArrayList<>(this.manager.getArrayIndexes());
        arrays.sort(Comparator.comparingInt(array -> this.object(array.getArray())));
        crew.pointers(arrays);
    }

    /** An object the walk itself made asks for none of the numbers; it stands before the others. */
    private int object(final CSObj object) {
        return object.getIndex() < this.objects.length ? this.objects[object.getIndex()] : -1;
    }

    private int number(final Var variable) {
        return variable.getIndex() < 0 ? this.helpers.getOrDefault(variable, -1) : variable.getIndex();
    }

    /** A flow of one pointer by what it says but its filters. */
    private record Key(PluginFlows.Origin origin, FlowKind kind, Pointer target) {}

    /** What leaves several sources in the same way, written once: how many rows of each kind it stands for, so that every use counts them. */
    private static final class Shared {
        private final String hash;
        private final Map<String, Long> expected;
        private final Map<String, Long> counts;
        private final long filtered;
        /** From here on for the writing thread alone: the rows until they are written. */
        private Collection<String> rows;
        /** The first list with these rows, this one or another, once it is known; only that one has a number and counts the uses. */
        private @Nullable Shared as;

        private int number = -1;
        private long uses;

        Shared(
                final String hash,
                final Collection<String> rows,
                final Map<String, Long> expected,
                final Map<String, Long> counts,
                final long filtered) {
            this.hash = hash;
            this.rows = rows;
            this.expected = expected;
            this.counts = counts;
            this.filtered = filtered;
        }
    }

    /** The lists by the sum of what they say. */
    private final Map<Print, Shared> lists = new ConcurrentHashMap<>();
    /** A number for each kind of flow and each type, for the sums alone: it follows the threads and stands in no file. */
    private final Map<Object, Integer> numbered = new ConcurrentHashMap<>();

    private final AtomicInteger lastNumber = new AtomicInteger();

    /** A sum over what leaves a source, the same in any order: 128 bits, as many as the hash that numbers the sets has. */
    private record Print(long one, long two, int size) {}

    private static final class Printer {
        private long one;
        private long two;
        private int size;
        /** A filter that is no type depends on what the source holds: its rows are written for this source alone. */
        private boolean isOwn;

        void add(final int what, final int target, final int filter) {
            final long pair = ((long) what << 32) | (target & 0xFFFF_FFFFL);
            this.one += mixed(mixed(pair + 0x9E37_79B9_7F4A_7C15L) + filter);
            this.two += mixed(mixed(pair ^ 0xC2B2_AE3D_27D4_EB4FL) + filter * 0x1656_67B1_9E37_79F9L);
            this.size++;
        }

        private static long mixed(final long value) {
            long mixed = (value ^ value >>> 30) * 0xBF58_476D_1CE4_E5B9L;
            mixed = (mixed ^ mixed >>> 27) * 0x94D0_49BB_1331_11EBL;
            return mixed ^ mixed >>> 31;
        }

        Print print() {
            return new Print(this.one, this.two, this.size);
        }
    }

    private int numbered(final Object one) {
        final Integer number = this.numbered.get(one);
        return number != null ? number : this.numbered.computeIfAbsent(one, _ -> this.lastNumber.incrementAndGet());
    }

    /** Whether an edge of a statement or call has a row {@code filter}: a cast and a store into an array say their type themselves. */
    private static boolean isFilterNamed(final PointerFlowEdge edge) {
        return edge.kind() != FlowKind.CAST
                && edge.kind() != FlowKind.ARRAY_STORE
                && !edge.getTransfers().contains(Identity.get());
    }

    // ---------- names ----------

    private String of(final Pointer pointer) {
        return switch (pointer) {
            case MockPointer relay ->
                "x:"
                        + known(
                                relay.getIndex() < this.relays.length && this.relays[relay.getIndex()] >= 0
                                        ? this.relays[relay.getIndex()]
                                        : null,
                                pointer);
            case CSVar variable ->
                "v:" + this.method(variable.getVar().getMethod()) + ":"
                        + (variable.getVar().getIndex() < 0
                                ? known(this.helpers.get(variable.getVar()), pointer)
                                : variable.getVar().getIndex())
                        + ":"
                        + known(this.places.contextIds().get(variable.getContext()), pointer);
            case InstanceField field ->
                "f:" + known(this.fields.get(field.getField()), pointer) + ":"
                        + this.objects[field.getBase().getIndex()];
            case StaticField field -> "s:" + known(this.fields.get(field.getField()), pointer);
            case ArrayIndex array -> "a:" + this.objects[array.getArray().getIndex()];
            default -> throw new IllegalStateException("a pointer of no known kind: " + pointer.getClass());
        };
    }

    private int method(final JMethod method) {
        return this.known.computeIfAbsent(method, one -> known(this.methods.get(CallGraphDump.key(one)), one));
    }

    private String name(final MockPointer relay) {
        return relay.getDescriptor().description().replaceAll("\\s+", "_") + "(" + this.content(relay.getAllocation())
                + ")";
    }

    /** The name as the file has it: the targets of a hub are named by the number of their set. */
    private String name(final MockPointer relay, final Rows rows) throws IOException {
        final String name = this.name(relay);
        if (!(relay.getAllocation() instanceof CallHub.RelaySlot)) {
            return name;
        }
        final int open = name.lastIndexOf('{');
        final int close = name.lastIndexOf('}');
        final String targets = name.substring(open + 1, close);
        return name.substring(0, open + 1)
                + rows.number("nodes", rows.nodes, hash(targets), targets)
                + name.substring(close);
    }

    /** What a relay was made for, by the numbers of the other files; the parts of a record one by one. */
    private String content(final Object made) {
        return switch (made) {
            case Pointer pointer -> this.of(pointer);
            case CSObj object -> "o:" + this.objects[object.getIndex()];
            case CSMethod node ->
                this.method(node.getMethod()) + ":"
                        + known(this.places.contextIds().get(node.getContext()), node);
            case CallHub hub -> this.hub(hub);
            case Invoke call ->
                this.method(call.getContainer()) + "["
                        + (RawFacts2.inIr(call) ? RawFacts2.place(call.getContainer(), call) : this.places.added(call))
                                .replaceAll("\\s+", "_")
                        + "]";
            case Number number -> number.toString();
            case String text -> text.replaceAll("\\s+", "_");
            case Record record -> {
                final List<String> parts = new ArrayList<>();
                for (final java.lang.reflect.RecordComponent part :
                        record.getClass().getRecordComponents()) {
                    try {
                        part.getAccessor().setAccessible(true);
                        parts.add(this.content(part.getAccessor().invoke(record)));
                    } catch (final ReflectiveOperationException e) {
                        throw new IllegalStateException("cannot read " + record.getClass(), e);
                    }
                }
                yield String.join(";", parts);
            }
            default -> throw new IllegalStateException("a relay made for " + made.getClass() + " has no name yet");
        };
    }

    /** A hub is one call and one set of targets. */
    private String hub(final CallHub hub) {
        final long[] targets = new long[hub.targetCount()];
        for (int at = 0; at < targets.length; at++) {
            final CSMethod target = hub.target(at);
            targets[at] = (long) this.method(target.getMethod()) << 32
                    | known(this.places.contextIds().get(target.getContext()), target);
        }
        Arrays.sort(targets);
        final StringBuilder text = new StringBuilder(this.content(hub.getInvoke())).append('{');
        for (int at = 0; at < targets.length; at++) {
            text.append(at == 0 ? "" : ",")
                    .append(targets[at] >>> 32)
                    .append(':')
                    .append((int) targets[at]);
        }
        return text.append('}').toString();
    }

    private static int known(final @Nullable Integer number, final Object what) {
        if (number == null) {
            throw new IllegalStateException("no number for " + what);
        }
        return number;
    }

    // ---------- the edges nothing explains ----------

    private boolean isReached(final CSVar variable) {
        return this.places.node(variable.getContext(), variable.getVar().getMethod()) != null;
    }

    private static boolean isVariable(final Pointer target, final CSVar beside, final Var variable) {
        return target instanceof CSVar to
                && to.getVar().equals(variable)
                && to.getContext().equals(beside.getContext());
    }

    /** The statements that load into a variable, by method: asked for again and again by what stands in the heap. */
    private final Map<JMethod, Map<Var, List<Stmt>>> loads = new ConcurrentHashMap<>();

    private List<Stmt> loads(final Var variable) {
        return this.loads
                .computeIfAbsent(variable.getMethod(), RawFlows::loadsOf)
                .getOrDefault(variable, List.of());
    }

    private static Map<Var, List<Stmt>> loadsOf(final JMethod method) {
        final IdentityHashMap<Var, List<Stmt>> loads = new IdentityHashMap<>();
        if (!method.isAbstract()) {
            for (final Stmt stmt : method.getIR().getStmts()) {
                if (stmt instanceof LoadField || stmt instanceof LoadArray) {
                    stmt.getDef().ifPresent(made -> {
                        if (made instanceof Var one) {
                            loads.computeIfAbsent(one, _ -> new ArrayList<>(1)).add(stmt);
                        }
                    });
                }
            }
        }
        return loads;
    }

    // ---------- the threads ----------

    /** A part of a block. */
    private sealed interface Piece {}

    /** Whole rows. */
    private static final class Ready implements Piece {
        private final byte[] bytes;
        private final long rows;

        Ready(final byte[] bytes, final long rows) {
            this.bytes = bytes;
            this.rows = rows;
        }

        byte[] bytes() {
            return this.bytes;
        }

        long rows() {
            return this.rows;
        }
    }

    /** A row with sets that have no number yet. */
    private record Open(String row) implements Piece {}

    /** A use of a list that may have no number yet. */
    private record Use(String source, Shared list) implements Piece {}

    /** The rows of some pointers that stand one behind the other, as far as they can be made without knowing the rows before them. */
    static final class Block {
        private final Rows file;
        private final List<Piece> pieces = new ArrayList<>();
        private final ByteArrayOutputStream ready = new ByteArrayOutputStream();
        private long readyRows;
        /** The sets its rows name by their hash, but for those that had their row in the file already. */
        private final Map<String, String> named = new HashMap<>();

        Block(final Rows file) {
            this.file = file;
        }

        void add(final byte[] row) {
            this.ready.writeBytes(row);
            this.ready.write('\n');
            this.readyRows++;
        }

        void open(final String row) {
            this.close();
            this.pieces.add(new Open(row));
        }

        private void use(final String source, final Shared list) {
            this.close();
            this.pieces.add(new Use(source, list));
        }

        /** The place of a set in a row not written yet. */
        String mark(final String set) {
            final String hash = hash(set);
            if (!this.file.sets.containsKey(hash)) {
                this.named.putIfAbsent(hash, set);
            }
            return MARK + hash + MARK;
        }

        /** Ends the piece of whole rows. */
        void close() {
            if (this.readyRows > 0) {
                this.pieces.add(new Ready(this.ready.toByteArray(), this.readyRows));
                this.ready.reset();
                this.readyRows = 0;
            }
        }
    }

    /** Pairs for a sum that all threads share, handed over many at a time. */
    private static final class Pairs {
        private static final int HELD = 1 << 12;
        private final FlowSum sum;
        private final int[] pairs = new int[2 * HELD];
        private int used;

        Pairs(final FlowSum sum) {
            this.sum = sum;
        }

        void add(final int first, final int second) {
            if (this.used == this.pairs.length) {
                this.hand();
            }
            this.pairs[this.used++] = first;
            this.pairs[this.used++] = second;
        }

        void hand() {
            synchronized (this.sum) {
                for (int at = 0; at < this.used; at += 2) {
                    this.sum.add(this.pairs[at], this.pairs[at + 1]);
                }
            }
            this.used = 0;
        }
    }

    /**
     * Hands blocks of pointers to the threads and writes what they made, in the order of the blocks. All of its methods are for the one thread that writes. Several walkers only read
     * the solver, for it has every call they ask for; where that is not sure there is one walker ({@link RawPlaces#edges}).
     */
    private final class Crew implements AutoCloseable {
        private final Rows rows;
        private final int weight;
        /** So many blocks are made or wait to be written at most. */
        private final int most;

        private final ExecutorService threads;
        private final ArrayDeque<Future<Block>> waiting = new ArrayDeque<>();
        /** One for each thread; a task takes one and gives it back. */
        private final List<Walker> walkers = new ArrayList<>();

        private final ConcurrentLinkedQueue<Walker> idle = new ConcurrentLinkedQueue<>();

        Crew(final Rows rows, final int threads, final int weight) {
            this.rows = rows;
            this.weight = weight;
            this.most = 4 * threads;
            for (int at = 0; at < threads; at++) {
                this.walkers.add(new Walker());
            }
            this.idle.addAll(this.walkers);
            // the first question puts all flows in order, which is for one thread
            RawFlows.this
                    .manager
                    .pointers()
                    .findFirst()
                    .ifPresent(pointer -> RawFlows.this.kept.forEachFlowFrom(pointer, (_, _, _, _) -> {}));
            this.threads = Executors.newFixedThreadPool(threads);
        }

        void pointers(final List<? extends Pointer> pointers) throws IOException {
            this.walk(pointers, pointer -> 1 + pointer.getOutDegree(), Walker::all);
        }

        /** The rows of all these, in their order. */
        <T> void walk(final List<T> all, final ToIntFunction<T> weightOf, final BiConsumer<Walker, T> walk)
                throws IOException {
            int from = 0;
            long weighs = 0;
            for (int at = 0; at < all.size(); at++) {
                weighs += weightOf.applyAsInt(all.get(at));
                if (weighs >= this.weight || at + 1 == all.size()) {
                    final List<T> some = all.subList(from, at + 1);
                    this.waiting.add(this.threads.submit(() -> this.made(some, walk)));
                    from = at + 1;
                    weighs = 0;
                    while (this.waiting.size() >= this.most
                            || (!this.waiting.isEmpty()
                                    && this.waiting.element().isDone())) {
                        this.writeFirst();
                    }
                }
            }
        }

        private <T> Block made(final List<T> some, final BiConsumer<Walker, T> walk) {
            final Walker walker = this.idle.remove();
            walker.block = new Block(this.rows);
            some.forEach(one -> walk.accept(walker, one));
            final Block block = walker.block();
            block.close();
            this.idle.add(walker);
            return block;
        }

        private void writeFirst() throws IOException {
            try {
                this.rows.add(this.waiting.remove().get());
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while the flows are written", e);
            } catch (final ExecutionException e) {
                throw new IllegalStateException("the rows of a block could not be made: " + e.getCause(), e.getCause());
            }
        }

        /** Writes what still waits and adds up what the walkers and the uses of the lists counted. */
        void finish() throws IOException {
            while (!this.waiting.isEmpty()) {
                this.writeFirst();
            }
            for (final Walker walker : this.walkers) {
                walker.flows.values().forEach(Pairs::hand);
                walker.puts.values().forEach(Pairs::hand);
                walker.expected.forEach((kind, count) -> RawFlows.this.expected.merge(kind, count, Long::sum));
                walker.counts.forEach((kind, count) -> RawFlows.this.counts.merge(kind, count, Long::sum));
                walker.opened.forEach((kind, count) -> this.rows.opened.merge(kind, count, Long::sum));
                walker.sums.forEach((kind, sum) ->
                        this.rows.sums.computeIfAbsent(kind, _ -> new TextSum()).add(sum));
                RawFlows.this.flowsSeen += walker.flowsSeen;
                RawFlows.this.edges += walker.edges;
                RawFlows.this.left += walker.left;
            }
            for (final Shared list : this.rows.lists.values()) {
                list.expected.forEach((kind, count) -> {
                    RawFlows.this.expected.merge(kind, count * list.uses, Long::sum);
                    this.rows.opened.merge(kind, count * list.uses, Long::sum);
                });
                list.counts.forEach((kind, count) -> RawFlows.this.counts.merge(kind, count * list.uses, Long::sum));
                RawFlows.this.counts.merge("edges-filtered", list.filtered * list.uses, Long::sum);
                RawFlows.this.counts.merge("flow-lists-used", list.uses, Long::sum);
            }
        }

        @Override
        public void close() {
            this.threads.shutdownNow();
        }
    }

    /** Looks at pointers and makes their rows: for one thread at a time. What it counts is added to the whole at the end ({@link Crew#finish}). */
    private final class Walker {
        private @Nullable Block block;
        private long flowsSeen;
        private long edges;
        private long left;
        private final Map<PluginFlows.FlowGroup, Pairs> flows = new HashMap<>();
        private final Map<PluginFlows.Origin, Pairs> puts = new HashMap<>();
        private final Map<String, Long> expected = new HashMap<>();
        private final Map<String, Long> counts = new HashMap<>();
        private final Map<String, Long> opened = new HashMap<>();
        private final Map<String, TextSum> sums = new HashMap<>();
        /** By the solver's index of a pointer: the last source, counted from 1, whose flows lead to it. Asked once per edge, so it is no set. */
        private final int[] reached = new int[RawFlows.this.byIndex.length];

        private int sources;
        private PluginFlows.@Nullable FlowGroup lastGroup;
        private int lastGroupNumber;
        private @Nullable Pairs lastPairs;
        private final RawPlaces.Contents contents = RawFlows.this.places.contents();
        /** The statements that read a variable of the method asked for last. */
        private final IdentityHashMap<Var, List<Stmt>> reads = new IdentityHashMap<>();

        private @Nullable JMethod readsOf;

        private Pairs met(final PluginFlows.Origin origin, final FlowKind kind) {
            if (this.lastGroup == null
                    || this.lastGroup.kind() != kind
                    || !this.lastGroup.origin().equals(origin)) {
                this.lastGroup = new PluginFlows.FlowGroup(origin, kind);
                this.lastGroupNumber = RawFlows.this.numbered(this.lastGroup);
                this.lastPairs = this.flows.computeIfAbsent(
                        this.lastGroup,
                        group -> new Pairs(RawFlows.this.flowsMet.computeIfAbsent(group, _ -> new FlowSum())));
            }
            return Objects.requireNonNull(this.lastPairs);
        }

        /** The block the rows go to now. */
        private Block block() {
            return Objects.requireNonNull(this.block);
        }

        private void add(final String row) {
            final byte[] bytes = row.getBytes(StandardCharsets.UTF_8);
            this.sums.computeIfAbsent(Rows.kind(row), _ -> new TextSum()).add(bytes);
            this.block().add(bytes);
        }

        /** Adds the rows of one pointer in the order of their texts. */
        private void addAll(final Collection<String> rows) {
            for (final String row : new TreeSet<>(rows)) {
                if (row.indexOf(MARK) < 0) {
                    this.add(row);
                } else {
                    this.block().open(row);
                }
            }
        }

        /** The number of a filter in a print; one that is no type makes the source write its own rows. */
        private int filter(final Transfer transfer, final Printer printer) {
            if (transfer instanceof TypeFilter type) {
                return RawFlows.this.numbered(type.getType());
            }
            printer.isOwn |= !Identity.get().equals(transfer);
            return 0;
        }

        /**
         * Writes what leaves an array or a field as a use of a list, if its rows depend on the source by its name alone; false if they must be written for it. Every pair of source and target is
         * looked at and counted here as in {@link #all}; only the texts are made once per list.
         */
        private boolean isShared(final Pointer source) {
            final int number = ++this.sources;
            final Printer printer = new Printer();
            RawFlows.this.kept.forEachFlowFrom(source, (origin, kind, target, transfer) -> {
                this.met(origin, kind);
                printer.add(this.lastGroupNumber, target, this.filter(transfer, printer));
                this.reached[target] = number;
            });
            long seen = 0;
            Joined joined = null;
            for (final PointerFlowEdge edge : source.getOutEdges()) {
                seen++;
                if (this.reached[edge.target().getIndex()] == number) {
                    continue;
                }
                joined = joined == null ? new Joined(source) : joined;
                if (!joined.isJoined(edge.target())) {
                    return false; // a row {@code left} stands with the source's own rows
                }
                if (isFilterNamed(edge)) {
                    for (final Transfer one : edge.getTransfers()) {
                        printer.add(0, edge.target().getIndex(), this.filter(one, printer));
                    }
                }
            }
            if (printer.isOwn) {
                return false;
            }
            this.edges += seen;
            if (printer.size == 0) {
                return true; // nothing to write
            }
            RawFlows.this.kept.forEachFlowFrom(source, (origin, kind, target, transfer) -> {
                this.flowsSeen++;
                this.met(origin, kind).add(source.getIndex(), target);
            });
            this.block().use(RawFlows.this.of(source), this.listOf(printer.print(), source, number));
            return true;
        }

        /** The list with this sum, made from this source if there is none. */
        private Shared listOf(final Print print, final Pointer source, final int reachedBy) {
            final Shared list = RawFlows.this.lists.get(print);
            if (list != null) {
                return list;
            }
            final Shared made = this.list(source, reachedBy);
            final Shared other =
                    RawFlows.this.lists.putIfAbsent(print, made); // another thread made the same at the same time
            return other == null ? made : other;
        }

        /** Makes a list, taken from this source: its rows with {@link #SOURCE} in place of the source. */
        private Shared list(final Pointer source, final int reachedBy) {
            final Map<Key, Set<Transfer>> leaving = new HashMap<>();
            RawFlows.this.kept.forEachFlowFrom(
                    source,
                    (origin, kind, target, transfer) -> leaving.computeIfAbsent(
                                    new Key(origin, kind, RawFlows.this.byIndex[target]),
                                    _ -> new java.util.HashSet<>(2))
                            .add(transfer));
            final Set<String> own = new TreeSet<>();
            final Map<String, Long> rowsOfAUse = new HashMap<>();
            final Map<String, Long> countsOfAUse = new HashMap<>();
            leaving.forEach((flow, transfers) -> {
                rowsOfAUse.merge("flow " + text(flow.origin(), " ") + " " + flow.kind(), 1L, Long::sum);
                countsOfAUse.merge("flows-" + text(flow.origin(), "-"), 1L, Long::sum);
                own.add("flow " + text(flow.origin(), " ") + " " + flow.kind() + " " + SOURCE + " "
                        + RawFlows.this.of(flow.target()) + " "
                        + this.filters(flow.kind(), source, flow.target(), transfers));
            });
            long filtered = 0;
            for (final PointerFlowEdge edge : source.getOutEdges()) {
                if (this.reached[edge.target().getIndex()] != reachedBy && isFilterNamed(edge)) {
                    filtered++;
                    own.add("filter " + SOURCE + " " + RawFlows.this.of(edge.target()) + " "
                            + this.filters(edge.kind(), source, edge.target(), edge.getTransfers()));
                }
            }
            return new Shared(hash(String.join("\n", own)), own, rowsOfAUse, countsOfAUse, filtered);
        }

        /** The rows of one pointer. */
        void all(final Pointer source) {
            if (source.getIndex() >= RawFlows.this.byIndex.length) {
                return; // the walk asked for it, the solve never had it
            }
            if ((source instanceof ArrayIndex || source instanceof InstanceField)
                    && !RawFlows.this.puts.containsKey(source)
                    && this.isShared(source)) {
                return;
            }
            final Map<Key, Set<Transfer>> leaving = new HashMap<>();
            final Map<String, List<Pointer>> arrays = new HashMap<>();
            RawFlows.this.kept.forEachFlowFrom(source, (origin, kind, target, transfer) -> {
                this.flowsSeen++;
                this.met(origin, kind).add(source.getIndex(), target);
                leaving.computeIfAbsent(
                                new Key(origin, kind, RawFlows.this.byIndex[target]), _ -> new java.util.HashSet<>(2))
                        .add(transfer);
            });
            final List<String> own = new ArrayList<>();
            final Set<Pointer> targets = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            final String name = leaving.isEmpty() ? "" : RawFlows.this.of(source);
            leaving.forEach((flow, transfers) -> {
                targets.add(flow.target());
                this.expected.merge("flow " + text(flow.origin(), " ") + " " + flow.kind(), 1L, Long::sum);
                this.counts.merge("flows-" + text(flow.origin(), "-"), 1L, Long::sum);
                final String before = text(flow.origin(), " ") + " " + flow.kind() + " " + name + " ";
                final String after = " " + this.filters(flow.kind(), source, flow.target(), transfers);
                if (flow.target() instanceof ArrayIndex) {
                    arrays.computeIfAbsent(before + SOURCE + after, _ -> new ArrayList<>())
                            .add(flow.target());
                } else {
                    own.add("flow " + before + RawFlows.this.of(flow.target()) + after);
                }
            });
            arrays.forEach((row, all) -> {
                final int place = row.lastIndexOf(" " + SOURCE + " ") + 1;
                if (all.size() < MANY) {
                    all.forEach(array -> own.add(
                            "flow " + row.substring(0, place) + RawFlows.this.of(array) + row.substring(place + 1)));
                    return;
                }
                final int[] numbers = all.stream()
                        .mapToInt(array -> RawFlows.this
                                .objects[((ArrayIndex) array).getArray().getIndex()])
                        .sorted()
                        .toArray();
                own.add("flows " + row.substring(0, place)
                        + this.block().mark(Arrays.toString(numbers).replace(" ", "")) + row.substring(place + 1));
                final String[] cell = row.split(" ", 4);
                this.opened.merge(
                        String.join(" ", "flow", cell[0], cell[1], cell[2]), (long) numbers.length, Long::sum);
            });
            for (final Map.Entry<PluginFlows.Put, PointsToSet> put :
                    RawFlows.this.puts.getOrDefault(source, List.of())) {
                final Pairs met = this.puts.computeIfAbsent(
                        put.getKey().origin(),
                        origin -> new Pairs(RawFlows.this.putsMet.computeIfAbsent(origin, _ -> new FlowSum())));
                put.getValue().forEach(object -> met.add(source.getIndex(), object.getIndex()));
                this.expected.merge("put " + text(put.getKey().origin(), " ") + " -", 1L, Long::sum);
                this.counts.merge("puts-" + text(put.getKey().origin(), "-"), 1L, Long::sum);
                own.add("put " + text(put.getKey().origin(), " ") + " " + RawFlows.this.of(source) + " "
                        + this.block()
                                .mark(RawFlows.this.text(
                                        put.getValue(), put.getValue().size())));
            }
            this.edges(source, targets, own);
            this.addAll(own);
        }

        /**
         * Looks at every edge of the finished graph and writes those that no kept flow, no statement of a body and no stored call edge joins. It does not know the
         * solver's own rules, so one that nobody listed shows here. It asks for a reason why two pointers are joined, not whether that reason passes every object.
         */
        private void edges(final Pointer source, final Set<Pointer> explained, final List<String> own) {
            Joined joined = null;
            for (final PointerFlowEdge edge : source.getOutEdges()) {
                this.edges++;
                if (explained.contains(edge.target())) {
                    continue;
                }
                joined = joined == null ? new Joined(source) : joined;
                if (!joined.isJoined(edge.target())) {
                    this.left++;
                    own.add("left " + edge.kind() + " " + RawFlows.this.of(source) + " "
                            + RawFlows.this.of(edge.target()));
                } else if (isFilterNamed(edge)) {
                    this.counts.merge("edges-filtered", 1L, Long::sum);
                    own.add("filter " + RawFlows.this.of(source) + " " + RawFlows.this.of(edge.target()) + " "
                            + this.filters(edge.kind(), source, edge.target(), edge.getTransfers()));
                }
            }
        }

        /**
         * {@code -} if everything passes; else the types, or for a filter of another kind its class and the set of the objects of the source that pass it at the end of the solve: no reader can know its
         * rule, so the filter answers here itself. It is asked once more than the solve did, which is right only for a filter that remembers nothing.
         */
        private String filters(
                final FlowKind kind, final Pointer source, final Pointer target, final Set<Transfer> transfers) {
            if (transfers.contains(Identity.get())) {
                return "-";
            }
            final Set<String> texts = new TreeSet<>();
            for (final Transfer one : transfers) {
                if (one instanceof TypeFilter type) {
                    texts.add("type:" + type.getType().getName());
                    continue;
                }
                final PointsToSet held = source.getPointsToSet();
                final PointsToSet passed;
                synchronized (
                        RawFlows.this.kept) { // some filters keep their answers in a map that is not made for several
                    // threads
                    passed = held == null ? null : one.apply(new PointerFlowEdge(kind, source, target), held);
                }
                texts.add("other:" + one.getClass().getName().replaceAll("/0x.*", "") + ":"
                        + this.block().mark(passed == null ? "[]" : RawFlows.this.text(passed, passed.size())));
            }
            return String.join(",", texts);
        }

        private List<Stmt> reads(final Var variable) {
            if (!Objects.equals(this.readsOf, variable.getMethod())) {
                this.readsOf = variable.getMethod();
                this.reads.clear();
                if (!this.readsOf.isAbstract()) {
                    for (final Stmt stmt : this.readsOf.getIR().getStmts()) {
                        stmt.getUses().forEach(used -> {
                            if (used instanceof Var one) {
                                this.reads
                                        .computeIfAbsent(one, _ -> new ArrayList<>(2))
                                        .add(stmt);
                            }
                        });
                    }
                }
            }
            return this.reads.getOrDefault(variable, List.of());
        }

        /** What the statements and call edges join with one pointer. The call edges are looked at once per pointer, not once per edge: some methods have very many callers. */
        private final class Joined {
            private final Pointer source;
            private final boolean isOfReached;
            private @Nullable IdentityHashMap<Var, Set<Context>> passed;
            private @Nullable IdentityHashMap<Var, Set<Context>> returned;

            Joined(final Pointer source) {
                this.source = source;
                this.isOfReached = !(source instanceof CSVar variable) || RawFlows.this.isReached(variable);
            }

            boolean isJoined(final Pointer target) {
                if (this.source instanceof CSVar from) {
                    return this.isOfReached && this.isMoved(from, target);
                }
                if (!(target instanceof CSVar to) || !RawFlows.this.isReached(to)) {
                    return false;
                }
                for (final Stmt stmt : RawFlows.this.loads(to.getVar())) {
                    if (this.isRead(stmt, to)) {
                        return true;
                    }
                }
                return false;
            }

            private boolean isMoved(final CSVar from, final Pointer target) {
                for (final Stmt stmt : Walker.this.reads(from.getVar())) {
                    if (Walker.this.moves(stmt, from, target)) {
                        return true;
                    }
                }
                return target instanceof CSVar to && (this.isPassed(from, to) || this.isReturned(from, to));
            }

            /** Whether a statement reads the source, a field or an array, into the variable. */
            private boolean isRead(final Stmt stmt, final CSVar to) {
                return switch (stmt) {
                    case LoadField load
                    when this.source instanceof StaticField field ->
                        load.isStatic()
                                && field.getField().equals(load.getFieldRef().resolveNullable());
                    case LoadField load
                    when this.source instanceof InstanceField field ->
                        !load.isStatic()
                                && field.getField().equals(load.getFieldRef().resolveNullable())
                                && Walker.this.holdsBase(
                                        to, ((InstanceFieldAccess) load.getFieldAccess()).getBase(), field.getBase());
                    case LoadArray load
                    when this.source instanceof ArrayIndex array ->
                        Walker.this.holds(to, load.getArrayAccess().getBase(), array.getArray());
                    default -> false;
                };
            }

            private boolean isPassed(final CSVar from, final CSVar to) {
                if (this.passed == null) {
                    this.passed = new IdentityHashMap<>();
                    for (final Stmt stmt : Walker.this.reads(from.getVar())) {
                        if (stmt instanceof Invoke call
                                && call.getInvokeExp().getArgs().contains(from.getVar())) {
                            this.addParameters(this.passed, from, call);
                        }
                    }
                }
                return this.passed.getOrDefault(to.getVar(), Set.of()).contains(to.getContext());
            }

            /** Adds the parameters that get the variable as an argument of this call. */
            private void addParameters(final Map<Var, Set<Context>> parameters, final CSVar from, final Invoke call) {
                final List<Var> arguments = call.getInvokeExp().getArgs();
                for (final var edge : RawFlows.this.places.edges(from.getContext(), call)) {
                    final JMethod callee = edge.getCallee().getMethod();
                    if (edge.getKind() == CallKind.OTHER
                            || callee.isAbstract()
                            || arguments.size() != callee.getParamCount()) {
                        continue;
                    }
                    for (int at = 0; at < arguments.size(); at++) {
                        if (from.getVar().equals(arguments.get(at))) {
                            add(
                                    parameters,
                                    callee.getIR().getParam(at),
                                    edge.getCallee().getContext());
                        }
                    }
                }
            }

            private boolean isReturned(final CSVar from, final CSVar to) {
                if (this.returned == null) {
                    this.returned = new IdentityHashMap<>();
                    final CSMethod node = RawFlows.this.places.node(
                            from.getContext(), from.getVar().getMethod());
                    if (node != null
                            && from.getVar().getMethod().getIR().getReturnVars().contains(from.getVar())) {
                        for (final var edge : node.getEdges()) {
                            final Invoke call = edge.getCallSite().getCallSite();
                            if (edge.getKind() != CallKind.OTHER && call.getResult() != null && RawFacts2.inIr(call)) {
                                add(
                                        this.returned,
                                        call.getResult(),
                                        edge.getCallSite().getContext());
                            }
                        }
                    }
                }
                return this.returned.getOrDefault(to.getVar(), Set.of()).contains(to.getContext());
            }

            private static void add(final Map<Var, Set<Context>> places, final Var variable, final Context context) {
                places.computeIfAbsent(variable, _ -> java.util.Collections.newSetFromMap(new IdentityHashMap<>(2)))
                        .add(context);
            }
        }

        /** Whether the variable holds the object with this field, or one that shares it. */
        private boolean holdsBase(final CSVar beside, final Var variable, final CSObj base) {
            return this.holds(beside, variable, base)
                    || RawFlows.this.shared.getOrDefault(base, List.of()).stream()
                            .anyMatch(object -> this.holds(beside, variable, object));
        }

        /** Whether a statement other than a call moves the value of a variable to the target. */
        private boolean moves(final Stmt stmt, final CSVar from, final Pointer target) {
            return switch (stmt) {
                case Copy copy -> isVariable(target, from, copy.getLValue());
                case Cast cast -> isVariable(target, from, cast.getLValue());
                case Phi phi -> isVariable(target, from, phi.getLValue());
                case StoreField store
                when from.getVar().equals(store.getRValue()) ->
                    store.isStatic()
                            ? target instanceof StaticField field
                                    && field.getField()
                                            .equals(store.getFieldRef().resolveNullable())
                            : target instanceof InstanceField held
                                    && held.getField()
                                            .equals(store.getFieldRef().resolveNullable())
                                    && this.holdsBase(
                                            from,
                                            ((InstanceFieldAccess) store.getFieldAccess()).getBase(),
                                            held.getBase());
                case StoreArray store
                when from.getVar().equals(store.getRValue()) ->
                    target instanceof ArrayIndex array
                            && this.holds(from, store.getArrayAccess().getBase(), array.getArray());
                default -> false;
            };
        }

        private boolean holds(final CSVar beside, final Var variable, final CSObj object) {
            final PointsToSet set = this.contents.content(beside.getContext(), variable);
            return set != null && set.contains(object);
        }
    }
}
