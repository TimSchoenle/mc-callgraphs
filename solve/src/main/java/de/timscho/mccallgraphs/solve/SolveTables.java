package de.timscho.mccallgraphs.solve;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.cs.element.Pointer;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.pts.DelegatePointsToSet;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.JMethod;
import pascal.taie.util.Indexer;
import pascal.taie.util.collection.GenericBitSet;
import pascal.taie.util.collection.HybridBitSet;
import pascal.taie.util.collection.IndexerBitSet;

/**
 * Writes what a solve holds at the moment it is asked, for a person who looks for the cause of a growth: all pools of
 * function objects with the variable that got each first, the contexts, and the largest variables and fields. It
 * reports only: no edge, object or context depends on it, and no table of it is a fact of the solve.
 *
 * <p>The folder is the system property {@value #FOLDER}. The tables are written once: when a file named
 * {@value #ASKED} appears in the folder (the watcher makes it before it ends a solve), or else at the end of the solve.
 * {@value #DONE} is made after the last table, so tables without it are cut. The file is looked for once a second, when
 * the solver reports something new; a solve that circles without anything new never answers, which the watcher says.
 *
 * <p>A pool is the exact set of function objects (lambdas and method references, each heap context apart) that a
 * variable holds when the tables are written, with at least {@value #LEAST} of them. All variables with the same set
 * share one row. The first of a pool is the variable that got its last function before every other of them got theirs.
 * Two different sets of the same size are told apart by a 64 bit sum, so two could be one row by an accident of 1 in
 * 2^64. Not counted: functions that only fields, static fields and arrays hold.
 *
 * <p>Few of the arriving objects are functions, and the solve hands on far more objects than it has. So the others are
 * not read at each arrival: {@link Functions} looks at each object once, and a large arriving set is intersected with
 * its marks.
 *
 * <p>A failure of its own is written to the log and never reaches the solve.
 */
public final class SolveTables implements Plugin {

    /** The system property with the folder of the tables. */
    static final String FOLDER = "mccallgraphs.tables";

    /** The file that asks for the tables. */
    static final String ASKED = "asked";

    /** The file that says that all tables are there. */
    static final String DONE = "done.txt";

    /** The smallest pool with a row. */
    static final int LEAST = 2;

    /** The number of variables and fields with a row. */
    static final int LARGEST = 3000;

    private static final String FUNCTION = "LambdaObj";
    private static final String HEAD = "# DIAGNOSIS of a solve, never a fact of it; written ";
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    /** The clock is read once per this many plus one events. */
    private static final long CHECK_MASK = 1023;

    /** By the index of a pointer: the number of its functions, the sum over them, and the event that brought the last. */
    private int[] counts = new int[1 << 16];

    private long[] sums = new long[1 << 16];
    private long[] arrivals = new long[1 << 16];

    /** Every method in a context, in the order in which the solve reached them. */
    private final List<CSMethod> reached = new ArrayList<>();

    private long events;
    private long arrival;
    private long start;
    private long lastLook;
    private boolean written;
    private @Nullable Solver solver;
    private @Nullable Functions functions;
    private @Nullable Path folder;

    /** Creates the plugin; the analysis instantiates it by name. */
    public SolveTables() {
        // The folder is read at the start of the analysis.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
        this.functions = new Functions(solver.getCSManager().getObjectIndexer());
    }

    @Override
    public void onStart() {
        final String given = System.getProperty(FOLDER);
        if (given == null || given.isBlank()) {
            throw new IllegalStateException("the system property " + FOLDER + " needs the folder of the tables");
        }
        this.folder = Path.of(given);
        this.start = System.nanoTime();
        this.lastLook = this.start;
        try {
            Files.createDirectories(this.folder);
            Files.deleteIfExists(this.folder.resolve(ASKED));
            Files.deleteIfExists(this.folder.resolve(DONE));
        } catch (final IOException e) {
            throw new IllegalStateException("the folder of the tables cannot be used: " + this.folder, e);
        }
        RunLog.line("SOLVE TABLES START " + this.folder);
    }

    @Override
    public void onNewPointsToSet(final CSVar pointer, final PointsToSet added) {
        final Functions known = this.functions();
        final int more = known.find(added);
        if (more > 0) {
            final int at = pointer.getIndex();
            if (at >= this.counts.length) {
                final int size = Math.max(at + 1, this.counts.length + (this.counts.length >> 1));
                this.counts = Arrays.copyOf(this.counts, size);
                this.sums = Arrays.copyOf(this.sums, size);
                this.arrivals = Arrays.copyOf(this.arrivals, size);
            }
            this.counts[at] += more;
            for (int i = 0; i < more; i++) {
                this.sums[at] += mixed(known.found[i]);
            }
            this.arrivals[at] = ++this.arrival;
        }
        this.look();
    }

    @Override
    public void onNewCallEdge(final Edge<CSCallSite, CSMethod> edge) {
        this.look();
    }

    @Override
    public void onNewCSMethod(final CSMethod method) {
        this.reached.add(method);
        this.look();
    }

    @Override
    public void onFinish() {
        this.write("at the end of the solve");
    }

    private void look() {
        if ((++this.events & CHECK_MASK) != 0 || this.written) {
            return;
        }
        final long now = System.nanoTime();
        if (now - this.lastLook < NANOS_PER_SECOND) {
            return;
        }
        this.lastLook = now;
        final Path at = this.folder;
        if (at != null && Files.exists(at.resolve(ASKED))) {
            this.write("on demand, the solve was not at its end");
        }
    }

    private void write(final String when) {
        final Path at = this.folder;
        if (this.written || at == null) {
            return;
        }
        this.written = true;
        final long began = System.nanoTime();
        final String head = HEAD + when + ", second " + (began - this.start) / NANOS_PER_SECOND;
        try {
            this.functions().check(this.solver().getCSManager().getObjects());
            this.pools(at.resolve("pools.tsv"), head);
            this.contexts(at, head);
            this.largest(at.resolve("largest.tsv"), head);
            final String took =
                    head + ", took " + (System.nanoTime() - began) / 1_000_000 + " ms, " + this.events + " events\n";
            Files.writeString(at.resolve(DONE), took);
            RunLog.text("SOLVE TABLES END " + took);
        } catch (final IOException | RuntimeException e) {
            RunLog.line("SOLVE TABLES FAILED, a table is missing or cut: " + e);
        }
    }

    /** The function objects of the solve, marked by their index. */
    private static final class Functions {
        private final Indexer<CSObj> objects;
        private final IndexerBitSet<CSObj> marks;

        /** Every object with a smaller index has been looked at. */
        private int next;

        /** The indexes of the functions of the last {@link #find}, from index 0. */
        private int[] found = new int[256];

        private Functions(final Indexer<CSObj> objects) {
            this.objects = objects;
            this.marks = new IndexerBitSet<>(objects, true);
        }

        /** Puts the indexes of the functions of a set into {@link #found} and returns how many there are. */
        private int find(final PointsToSet added) {
            if (added instanceof DelegatePointsToSet held
                    && held.set instanceof HybridBitSet<CSObj> hybrid
                    && hybrid.set instanceof GenericBitSet<CSObj> large) {
                this.markBelow(large.indexLength());
                int count = large.countIntersection(this.marks, this.found, this.found.length);
                if (count > this.found.length) {
                    this.found = new int[Math.max(count, 2 * this.found.length)];
                    count = large.countIntersection(this.marks, this.found, this.found.length);
                }
                return count;
            }
            int count = 0;
            for (final CSObj object : added) {
                final int index = object.getIndex();
                this.markBelow(index + 1);
                if (this.marks.containsIndex(index)) {
                    if (count == this.found.length) {
                        this.found = Arrays.copyOf(this.found, 2 * count);
                    }
                    this.found[count++] = index;
                }
            }
            return count;
        }

        private void markBelow(final int end) {
            for (; this.next < end; this.next++) {
                // The solver keeps the first indexes for exceptions and strings, so some of them have no object yet.
                final CSObj object = this.objects.getObject(this.next);
                if (object != null && isFunction(object)) {
                    this.marks.addIndex(this.next);
                }
            }
        }

        /** Fails if a function got an index that had been passed already: the counts would be too small. */
        private void check(final Collection<CSObj> all) {
            for (final CSObj object : all) {
                if (object.getIndex() < this.next
                        && isFunction(object)
                        && !this.marks.containsIndex(object.getIndex())) {
                    throw new IllegalStateException("a function object was not counted: " + object);
                }
            }
        }

        private static boolean isFunction(final CSObj object) {
            return object.getObject() instanceof MockObj mock
                    && mock.getDescriptor().string().equals(FUNCTION);
        }
    }

    /** All variables of one pool. */
    private static final class Pool {
        private CSVar first;
        private long arrival;
        private int variables;

        private Pool(final CSVar first, final long arrival) {
            this.first = first;
            this.arrival = arrival;
        }
    }

    private record Key(int count, long sum) {}

    private void pools(final Path file, final String head) throws IOException {
        final Map<Key, Pool> pools = new HashMap<>();
        for (final CSVar variable : this.solver().getCSManager().getCSVars()) {
            final int at = variable.getIndex();
            if (at >= this.counts.length || this.counts[at] < LEAST) {
                continue;
            }
            final long came = this.arrivals[at];
            final Pool pool =
                    pools.computeIfAbsent(new Key(this.counts[at], this.sums[at]), _ -> new Pool(variable, came));
            pool.variables++;
            if (came < pool.arrival) {
                pool.first = variable;
                pool.arrival = came;
            }
        }
        final List<Map.Entry<Key, Pool>> rows = new ArrayList<>(pools.entrySet());
        rows.sort(Comparator.comparingLong(one -> one.getValue().arrival));
        try (BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            out.write(head + ", " + rows.size() + " pools of at least " + LEAST
                    + " functions, in the order in which each was complete at its first variable\n");
            out.write("functions\tvariables\tarrival\tfirst variable\tfilled by\n");
            for (final Map.Entry<Key, Pool> row : rows) {
                final Pool pool = row.getValue();
                out.write(row.getKey().count() + "\t" + pool.variables + "\t" + pool.arrival + "\t"
                        + plain(pool.first.toString()) + "\t" + filledBy(pool.first.getVar()) + "\n");
            }
        }
    }

    /** The contexts by method and by the last element of the context, with how many of them are among the newest. */
    private void contexts(final Path at, final String head) throws IOException {
        final List<CSMethod> all = this.reached;
        final int newest = all.size() - all.size() / 10;
        final Map<Object, int[]> methods = new HashMap<>();
        final Map<Object, int[]> elements = new HashMap<>();
        for (int i = 0; i < all.size(); i++) {
            final CSMethod method = all.get(i);
            final Context context = method.getContext();
            final int length = context.getLength();
            count(methods, method.getMethod(), i >= newest);
            count(elements, length == 0 ? "no context" : context.getElementAt(length - 1), i >= newest);
        }
        final String what = head + ", " + all.size() + " methods in contexts; newest: among the last tenth reached\n";
        rows(at.resolve("contexts-of-methods.tsv"), what + "contexts\tnewest\tmethod\n", methods);
        rows(at.resolve("contexts-by-element.tsv"), what + "contexts\tnewest\tlast element of the context\n", elements);
    }

    private static void count(final Map<Object, int[]> table, final Object key, final boolean isNew) {
        final int[] row = table.computeIfAbsent(key, _ -> new int[2]);
        row[0]++;
        row[1] += isNew ? 1 : 0;
    }

    private static void rows(final Path file, final String head, final Map<Object, int[]> table) throws IOException {
        final List<Map.Entry<Object, int[]>> rows = new ArrayList<>(table.entrySet());
        rows.sort(Comparator.comparingInt(one -> -one.getValue()[0]));
        try (BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            out.write(head);
            for (final Map.Entry<Object, int[]> row : rows) {
                final Object key = row.getKey();
                final String text = key instanceof String || key instanceof JMethod
                        ? key.toString()
                        : ContextGrowthPlugin.elementText(key);
                out.write(row.getValue()[0] + "\t" + row.getValue()[1] + "\t" + plain(text) + "\n");
            }
        }
    }

    private record Sized(int size, Pointer pointer) {}

    private void largest(final Path file, final String head) throws IOException {
        final PriorityQueue<Sized> most = new PriorityQueue<>(Comparator.comparingInt(Sized::size));
        this.solver().getCSManager().pointers().forEach(pointer -> {
            final PointsToSet objects = pointer.getPointsToSet();
            final int size = objects == null ? 0 : objects.size();
            if (size > 0 && (most.size() < LARGEST || size > most.element().size())) {
                most.add(new Sized(size, pointer));
                if (most.size() > LARGEST) {
                    most.remove();
                }
            }
        });
        final List<Sized> rows = new ArrayList<>(most);
        rows.sort(Comparator.comparingInt(one -> -one.size()));
        try (BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            out.write(head + ", the " + rows.size() + " largest variables, fields and arrays, in each context apart\n");
            out.write("objects\tfunctions\tkind\tvariable, field or array\tfilled by\n");
            for (final Sized row : rows) {
                final Pointer pointer = row.pointer();
                final boolean isVariable = pointer instanceof CSVar;
                final int index = pointer.getIndex();
                final String held =
                        !isVariable ? "-" : Integer.toString(index < this.counts.length ? this.counts[index] : 0);
                out.write(row.size() + "\t" + held + "\t" + pointer.getClass().getSimpleName() + "\t"
                        + plain(pointer.toString()) + "\t"
                        + (pointer instanceof CSVar variable ? filledBy(variable.getVar()) : "-") + "\n");
            }
        }
    }

    private static String filledBy(final Var variable) {
        final List<String> found = new ArrayList<>();
        for (final Stmt statement : variable.getMethod().getIR()) {
            if (statement.getDef().filter(variable::equals).isPresent()) {
                found.add(statement.toString());
            }
        }
        return found.isEmpty() ? "the callers" : plain(String.join(" | ", found));
    }

    private static String plain(final String text) {
        return text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    /** A number that looks random, the same for the same object, so that the sums of different sets differ. */
    private static long mixed(final int index) {
        long value = (index + 1) * 0x9E3779B97F4A7C15L;
        value = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
        value = (value ^ (value >>> 27)) * 0x94D049BB133111EBL;
        return value ^ (value >>> 31);
    }

    private Functions functions() {
        final Functions current = this.functions;
        if (current == null) {
            throw new IllegalStateException("the plugin was given no solver");
        }
        return current;
    }

    private Solver solver() {
        final Solver current = this.solver;
        if (current == null) {
            throw new IllegalStateException("the plugin was given no solver");
        }
        return current;
    }
}
