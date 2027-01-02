package de.timscho.mccallgraphs.solve;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.heap.ConstantObj;
import pascal.taie.analysis.pta.core.heap.MergedObj;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.heap.NewObj;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.Type;

/**
 * Measurement plugin of the growth of context-sensitive methods: which methods and classes gain new contexts, which
 * context elements (receiver objects, call sites) key them, and which callers and call kinds create them. It changes
 * no result; it only counts. It is not part of the call graph profile: a probe adds it through a copy of the profile.
 *
 * <p>Every new context-sensitive method is counted under its method, its declaring class and the last element of its
 * context (none for the empty context). A new call edge whose callee is the context-sensitive method the analysis made
 * reachable just before (the solver reports the new callee before the edge) is counted under its caller method and its
 * call kind ({@code OTHER} edges under their edge class, so a plugin's edges stay apart).
 *
 * <p>At most every interval (system property {@value #INTERVAL} in seconds, default 60; checked every 4096 new
 * context-sensitive methods) one block is logged and appended to {@value #BLOCKS} in the directory {@code
 * <output>.ctxg} beside the run's output: the new context-sensitive methods since the last block and the top rows of
 * each table by their new count in the interval, with their totals. An interval with more than the threshold (system
 * property {@value #THRESHOLD}, default 20000) new methods also writes every row of that interval to {@code
 * ctxg-<elapsed seconds>-<block number>.tsv}. At the finish a last block is logged and the cumulative tables are
 * written to {@value #FINAL}. The start deletes the {@code ctxg-*} files an earlier run left in the directory. A failure
 * of the plugin's own (a file it cannot write, an element without a text) stops its reports with a warning and never
 * reaches the analysis.
 */
public final class ContextGrowthPlugin implements Plugin {

    /** The system property of the interval between two blocks, in seconds. */
    static final String INTERVAL = "mccallgraphs.ctxg.interval";

    /** The system property of the number of new context-sensitive methods above which an interval writes its rows. */
    static final String THRESHOLD = "mccallgraphs.ctxg.threshold";

    /** The suffix of the directory beside the run's output that receives the plugin's files. */
    static final String DIRECTORY_SUFFIX = ".ctxg";

    /** The file every logged block is appended to. */
    static final String BLOCKS = "ctxg-blocks.txt";

    /** The file of the cumulative tables, written at the finish. */
    static final String FINAL = "ctxg-final.tsv";

    private static final System.Logger LOG = System.getLogger(ContextGrowthPlugin.class.getName());
    private static final long DEFAULT_INTERVAL_SECONDS = 60;
    private static final long DEFAULT_THRESHOLD = 20_000;
    /** The clock is read once per this many plus one new context-sensitive methods. */
    private static final long CHECK_MASK = 4095;

    /** The expected key counts the tables are sized for: methods and objects, classes, call kinds and edge classes. */
    private static final int MANY_KEYS = 1 << 16;

    private static final int SOME_KEYS = 1 << 12;
    private static final int FEW_KEYS = 16;
    private static final int METHOD_ROWS = 30;
    private static final int ROWS = 20;
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private final Table methods = new Table("method", METHOD_ROWS, MANY_KEYS, key -> CallGraphDump.key((JMethod) key));
    private final Table classes = new Table("class", ROWS, SOME_KEYS, key -> ((JClass) key).getName());
    private final Table elements = new Table("element", ROWS, MANY_KEYS, ContextGrowthPlugin::elementText);
    private final Table callers = new Table("caller", ROWS, MANY_KEYS, key -> CallGraphDump.key((JMethod) key));
    private final Table kinds = new Table("kind", ROWS, FEW_KEYS, ContextGrowthPlugin::kindText);
    private final List<Table> tables = List.of(this.methods, this.classes, this.elements, this.callers, this.kinds);

    private long intervalNanos;
    private long threshold;
    private long start;
    private long last;
    private long next;
    private long events;
    private long intervalNew;
    private long intervalEmpty;
    private long intervalByEdge;
    private long totalEmpty;
    private long totalByEdge;
    private long blocks;
    private boolean stopped;
    private @Nullable CSMethod pending;
    private @Nullable Path directory;

    /** Creates the plugin; the analysis instantiates it by name. */
    public ContextGrowthPlugin() {
        // The settings are read at the start of the analysis.
    }

    @Override
    public void onStart() {
        final long seconds = Long.getLong(INTERVAL, DEFAULT_INTERVAL_SECONDS);
        final long limit = Long.getLong(THRESHOLD, DEFAULT_THRESHOLD);
        if (seconds < 0 || limit < 0) {
            throw new IllegalArgumentException(
                    "negative " + INTERVAL + " (" + seconds + ") or " + THRESHOLD + " (" + limit + ")");
        }
        this.intervalNanos = Math.multiplyExact(seconds, NANOS_PER_SECOND);
        this.threshold = limit;
        final Path output = CallGraphRun.output();
        final Path target = output.resolveSibling(output.getFileName() + DIRECTORY_SUFFIX);
        this.directory = target;
        if (Files.isDirectory(target)) {
            try (DirectoryStream<Path> earlier = Files.newDirectoryStream(target, "ctxg-*")) {
                for (final Path file : earlier) {
                    Files.delete(file);
                }
            } catch (final IOException e) {
                this.stop("cannot clear the reports of an earlier run in " + target, e);
            }
        }
        this.start = System.nanoTime();
        this.last = this.start;
        this.next = this.start + this.intervalNanos;
    }

    @Override
    public void onNewCSMethod(final CSMethod csMethod) {
        final JMethod method = csMethod.getMethod();
        this.intervalNew++;
        this.methods.add(method);
        this.classes.add(method.getDeclaringClass());
        final Context context = csMethod.getContext();
        final int length = context.getLength();
        if (length == 0) {
            this.intervalEmpty++;
        } else {
            this.elements.add(context.getElementAt(length - 1));
        }
        this.pending = csMethod;
        if ((++this.events & CHECK_MASK) == 0) {
            final long now = System.nanoTime();
            if (now - this.next >= 0) {
                this.report(now);
            }
        }
    }

    @Override
    public void onNewCallEdge(final Edge<CSCallSite, CSMethod> edge) {
        // The solver reports a method an edge makes reachable just before that edge, so every edge consumes the pending
        // method: one made reachable without an edge (an entry, a class initializer) is never credited to a later edge.
        final CSMethod created = this.pending;
        this.pending = null;
        // The analysis interns context-sensitive methods and CSMethod keeps Object's equals: this is an identity test.
        if (!edge.getCallee().equals(created)) {
            return;
        }
        this.intervalByEdge++;
        this.callers.add(edge.getCallSite().getContainer().getMethod());
        final CallKind kind = edge.getKind();
        this.kinds.add(kind == CallKind.OTHER ? edge.getClass() : kind);
    }

    @Override
    public void onFinish() {
        this.report(System.nanoTime());
        this.write(FINAL, false, out -> {
            out.write("table\ttotal\tkey\n");
            for (final Table table : this.tables) {
                table.writeRows(out, table.counters.values(), counter -> counter.total, false);
            }
        });
    }

    /**
     * Logs the block of the interval that ends now, writes its rows if it is over the threshold, and starts the next. A
     * failure stops the reports and is logged, never thrown: this plugin only measures.
     */
    private void report(final long now) {
        if (!this.stopped) {
            try {
                this.writeBlock(now);
            } catch (final RuntimeException e) {
                this.stop("cannot report the interval", e);
            }
        }
        for (final Table table : this.tables) {
            table.reset();
        }
        this.intervalNew = 0;
        this.intervalEmpty = 0;
        this.intervalByEdge = 0;
        this.last = now;
        this.next = now + this.intervalNanos;
    }

    private void writeBlock(final long now) {
        this.blocks++;
        this.totalEmpty += this.intervalEmpty;
        this.totalByEdge += this.intervalByEdge;
        final long elapsed = (now - this.start) / NANOS_PER_SECOND;
        final StringBuilder block = new StringBuilder(4096)
                .append(String.format(
                        Locale.ROOT,
                        "ctxg at %ds: +%d CS methods in %ds (total %d); empty context +%d (total %d);"
                                + " by a new call edge +%d (total %d)%n",
                        elapsed,
                        this.intervalNew,
                        (now - this.last) / NANOS_PER_SECOND,
                        this.methods.grandTotal,
                        this.intervalEmpty,
                        this.totalEmpty,
                        this.intervalByEdge,
                        this.totalByEdge));
        for (final Table table : this.tables) {
            block.append("  top ").append(table.name).append(" rows (new, total):\n");
            for (final Row row : table.rows(table.touched, counter -> counter.interval, table.rows)) {
                block.append("    +")
                        .append(row.count())
                        .append('\t')
                        .append(row.total())
                        .append('\t')
                        .append(row.text())
                        .append('\n');
            }
        }
        final String text = block.toString();
        LOG.log(System.Logger.Level.INFO, text);
        this.write(BLOCKS, true, out -> out.write(text));
        if (this.intervalNew > this.threshold) {
            this.write(String.format(Locale.ROOT, "ctxg-%06d-%d.tsv", elapsed, this.blocks), false, out -> {
                out.write("table\tnew\ttotal\tkey\n");
                for (final Table table : this.tables) {
                    table.writeRows(out, table.touched, counter -> counter.interval, true);
                }
            });
        }
    }

    /** Writes one file of the reports, streamed; a failure stops the reports and is logged, never thrown. */
    private void write(final String name, final boolean append, final Content content) {
        final Path target = this.directory;
        if (this.stopped || target == null) {
            return;
        }
        try {
            Files.createDirectories(target);
            try (BufferedWriter out = Files.newBufferedWriter(
                    target.resolve(name),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    append ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE)) {
                content.writeTo(out);
            }
        } catch (final IOException | RuntimeException e) {
            this.stop("cannot write " + target.resolve(name), e);
        }
    }

    /**
     * Stops every later report and logs why. The plugin only measures, so a failure of its own (a full disk, an element
     * without a text) must not abort the analysis, whose result it never changes.
     */
    private void stop(final String reason, final Exception cause) {
        this.stopped = true;
        LOG.log(System.Logger.Level.WARNING, "ctxg reports stop: " + reason, cause);
    }

    /** The content of one report file. */
    @FunctionalInterface
    private interface Content {
        void writeTo(BufferedWriter out) throws IOException;
    }

    /**
     * The text of a context element: an object by its {@link ContextText} text (a merged object only by its type and
     * size, as the objects it stands for can be many), a call site by its method key and statement index, a type by its
     * name. An element of another kind is written by its class and its own text: this text is a measurement, not a key.
     */
    static String elementText(final Object element) {
        if (element instanceof MergedObj merged) {
            return "merged " + merged.getType().getName() + " of "
                    + merged.getAllocation().size();
        }
        if (element instanceof NewObj || element instanceof MockObj || element instanceof ConstantObj) {
            try {
                return ContextText.object((Obj) element);
            } catch (final IllegalStateException e) {
                // ContextText refuses an allocation without a deterministic text; a measurement text needs none, so
                // the object is written by its kind and type instead (the refusal's reason is the kind itself).
                return objectText((Obj) element);
            }
        }
        if (element instanceof Obj obj) {
            return objectText(obj);
        }
        if (element instanceof Invoke invoke) {
            return "site " + CallGraphDump.key(invoke.getContainer()) + "[" + invoke.getIndex() + "]";
        }
        if (element instanceof Type type) {
            return "type " + type.getName();
        }
        return element.getClass().getName() + " " + element;
    }

    private static String objectText(final Obj obj) {
        return "object " + obj.getClass().getName() + " " + obj.getType().getName();
    }

    private static String kindText(final Object kind) {
        return kind instanceof Class<?> edge ? "OTHER " + edge.getName() : kind.toString();
    }

    /** The counts of one table, by key identity; the analysis interns every key kind counted here. */
    private static final class Table {

        private final String name;
        private final int rows;
        private final Function<Object, String> texts;
        private final IdentityHashMap<Object, Counter> counters;
        private final List<Counter> touched = new ArrayList<>();
        private long grandTotal;

        private Table(final String name, final int rows, final int keys, final Function<Object, String> texts) {
            this.name = name;
            this.rows = rows;
            this.counters = new IdentityHashMap<>(keys);
            this.texts = texts;
        }

        private void add(final Object key) {
            Counter counter = this.counters.get(key);
            if (counter == null) {
                counter = new Counter(key);
                this.counters.put(key, counter);
            }
            if (counter.interval++ == 0) {
                this.touched.add(counter);
            }
            counter.total++;
            this.grandTotal++;
        }

        /**
         * The rows of the given counters with the highest counts, at most {@code limit}; the counters are ranked by
         * count alone, the rows kept are sorted by count and then by text. The texts are built here and not kept.
         */
        private List<Row> rows(
                final Collection<Counter> selected, final ToLongFunction<Counter> count, final int limit) {
            final List<Counter> ranked = new ArrayList<>(selected);
            ranked.sort(Comparator.comparingLong(count).reversed());
            final int kept = Math.min(limit, ranked.size());
            final List<Row> report = new ArrayList<>(kept);
            for (final Counter counter : ranked.subList(0, kept)) {
                report.add(new Row(
                        count.applyAsLong(counter),
                        counter.total,
                        this.texts.apply(counter.key).replace('\t', ' ').replace('\n', ' ')));
            }
            report.sort(Comparator.comparingLong(Row::count).reversed().thenComparing(Row::text));
            return report;
        }

        /**
         * Writes one row per given counter, highest count first ({@code table, [new,] total, key}); equal counts stay in
         * an unspecified order. Each text is built as its row is written and not kept, so the file never sits in memory.
         */
        private void writeRows(
                final BufferedWriter out,
                final Collection<Counter> selected,
                final ToLongFunction<Counter> count,
                final boolean withInterval)
                throws IOException {
            final Counter[] ranked = selected.toArray(new Counter[0]);
            Arrays.sort(ranked, Comparator.comparingLong(count).reversed());
            for (final Counter counter : ranked) {
                out.write(this.name);
                out.write('\t');
                if (withInterval) {
                    out.write(Long.toString(counter.interval));
                    out.write('\t');
                }
                out.write(Long.toString(counter.total));
                out.write('\t');
                out.write(this.texts.apply(counter.key).replace('\t', ' ').replace('\n', ' '));
                out.write('\n');
            }
        }

        private void reset() {
            for (final Counter counter : this.touched) {
                counter.interval = 0;
            }
            this.touched.clear();
        }
    }

    /** The interval and total count of one key. */
    private static final class Counter {

        private final Object key;
        private long interval;
        private long total;

        private Counter(final Object key) {
            this.key = key;
        }
    }

    /** One row of a report: the count it is ranked by, the total and the key's text. */
    private record Row(long count, long total, String text) {}
}
