package de.timscho.mccallgraphs.solve;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.graph.callgraph.CallKind;
import pascal.taie.analysis.graph.callgraph.Edge;
import pascal.taie.analysis.pta.core.cs.element.CSCallSite;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.InvokeExp;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JMethod;

/**
 * Measurement plugin of which call sites carry the context-sensitive call edges. It changes no result; it only counts.
 * It is not part of the call graph profile: a probe or a measured run adds it through a copy of the profile.
 *
 * <p>Every new context-sensitive call edge is counted under its context-insensitive call site (the {@link Invoke}
 * statement: container method, statement index and invoked method reference) by a primitive counter of the site. Per
 * site it also keeps the number of its contexts (a context-sensitive call site counts once, at its first edge, as the
 * solver adds the edge to the site before it notifies the plugins), the call kinds of its edges ({@code OTHER} edges
 * under the class of the first such edge, so a plugin's or the reflection model's edges stay apart) and its distinct
 * context-insensitive callees: in a small array up to {@value #ARRAY_LIMIT} callees, the first {@value #SAMPLES} of
 * which are the samples reported, and beyond that in a set. Nothing is allocated per edge except a new site's record
 * and the growth of its callee array or set.
 *
 * <p>At most every interval (system property {@value #INTERVAL} in seconds, default 600; checked every 4096 new call
 * edges or points-to sets of variables) and at the finish (also after a probe's time limit) it logs one block and
 * appends the same block, headed by a time stamp, to {@value #FILE} in the directory {@code <output>.census} beside
 * the run's output: a summary line (context-insensitive call sites, context-sensitive call sites, context-sensitive
 * edges, the edges of the top {@value #TOP_EDGES} sites and their share), the top {@value #TOP_EDGES} sites by edges,
 * the top {@value #TOP_DISTINCT} by distinct callees, and the top {@value #TOP_RECEIVERS} receiver variables of virtual
 * and interface call sites by the total size of their points-to sets over their contexts. The start deletes the file
 * an earlier run left.
 *
 * <p>A failure of its own (a file it cannot write, no memory for its records or a report) stops its counting and its
 * reports with a warning, drops its records and never reaches the analysis.
 */
public final class CallSiteFanoutCensus implements Plugin {

    /** The system property of the interval between two reports, in seconds. */
    static final String INTERVAL = "mccallgraphs.fanout.interval";

    /** The suffix of the directory beside the run's output that receives the plugin's file. */
    static final String DIRECTORY_SUFFIX = ".census";

    /** The file every report is appended to. */
    static final String FILE = "callsite-fanout.tsv";

    /** The number of sites in the table by edges. */
    static final int TOP_EDGES = 50;

    /** The number of sites in the table by distinct callees. */
    static final int TOP_DISTINCT = 20;

    /** The number of receiver variables in their table. */
    static final int TOP_RECEIVERS = 20;

    /** The number of distinct callees a site keeps in its array before it moves to a set. */
    static final int ARRAY_LIMIT = 64;

    /** The number of sample callees reported per site. */
    static final int SAMPLES = 5;

    /** The column header of the site tables. */
    static final String SITE_HEADER = "table\trank\tedges\tdistinct\tcontexts\tkinds\tsite\tdeclared\tsamples";

    /** The column header of the receiver table. */
    static final String RECEIVER_HEADER = "table\trank\tpts_total\tpts_max\tcs_vars\tkind\tsite\tdeclared\treceiver";

    private static final System.Logger LOG = System.getLogger(CallSiteFanoutCensus.class.getName());
    private static final long DEFAULT_INTERVAL_SECONDS = 600;
    private static final long NANOS_PER_SECOND = 1_000_000_000L;
    /** The clock is read once per this many plus one events. */
    private static final long CHECK_MASK = 4095;

    private static final int EXPECTED_SITES = 1 << 16;
    private static final List<CallKind> KINDS = List.of(CallKind.values());

    private IdentityHashMap<Invoke, Site> sites = new IdentityHashMap<>(EXPECTED_SITES);
    private @Nullable CSManager manager;
    private @Nullable Invoke lastInvoke;
    private @Nullable Site lastSite;
    private long edges;
    private long intervalNanos;
    private long start;
    private long next;
    private long events;
    private boolean stopped;
    private @Nullable Path directory;

    /** Creates the plugin; the analysis instantiates it by name. */
    public CallSiteFanoutCensus() {
        // The settings are read at the start of the analysis.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.manager = solver.getCSManager();
    }

    @Override
    public void onStart() {
        try {
            final long seconds = Long.getLong(INTERVAL, DEFAULT_INTERVAL_SECONDS);
            if (seconds < 1) {
                throw new IllegalArgumentException("non-positive " + INTERVAL + " (" + seconds + ")");
            }
            this.intervalNanos = Math.multiplyExact(seconds, NANOS_PER_SECOND);
            final Path output = CallGraphRun.output();
            final Path target = output.resolveSibling(output.getFileName() + DIRECTORY_SUFFIX);
            this.directory = target;
            // An earlier run's reports must not pass for this run's.
            Files.deleteIfExists(target.resolve(FILE));
        } catch (final IOException | RuntimeException e) {
            // A bad setting or an undeletable earlier report stops only the census, never the analysis.
            this.stop("cannot start", e);
        }
        this.start = System.nanoTime();
        this.next = this.start + this.intervalNanos;
    }

    @Override
    public void onNewCallEdge(final Edge<CSCallSite, CSMethod> edge) {
        if (this.stopped) {
            return;
        }
        try {
            final CSCallSite csSite = edge.getCallSite();
            final Invoke invoke = csSite.getCallSite();
            Site site = this.lastSite;
            // Invoke, CSCallSite and JMethod keep Object's identity equality.
            if (site == null || !invoke.equals(this.lastInvoke)) {
                site = this.sites.computeIfAbsent(invoke, Site::new);
                this.lastInvoke = invoke;
                this.lastSite = site;
            }
            site.add(edge, csSite);
            this.edges++;
        } catch (final RuntimeException | OutOfMemoryError e) {
            // The plugin only measures: it drops its records, which frees their memory, and the analysis goes on.
            this.stop("cannot count a call edge", e);
            return;
        }
        this.tick();
    }

    @Override
    public void onNewPointsToSet(final CSVar csVar, final PointsToSet pts) {
        this.tick();
    }

    @Override
    public void onFinish() {
        this.report("finish", System.nanoTime());
    }

    /** Reports once the interval has passed; the clock is read only every {@link #CHECK_MASK} plus one events. */
    private void tick() {
        if ((++this.events & CHECK_MASK) == 0 && !this.stopped) {
            final long now = System.nanoTime();
            if (now - this.next >= 0) {
                this.next = now + this.intervalNanos;
                this.report("interval", now);
            }
        }
    }

    /** Logs one report and appends it to {@link #FILE}; a failure stops the counting and the reports. */
    private void report(final String label, final long now) {
        final Path target = this.directory;
        if (this.stopped || target == null) {
            return;
        }
        final List<String> block;
        try {
            block = this.block(label, now);
        } catch (final RuntimeException | OutOfMemoryError e) {
            this.stop("cannot build the " + label + " report", e);
            return;
        }
        try {
            LOG.log(System.Logger.Level.INFO, String.join("\n", block));
            Files.createDirectories(target);
            try (BufferedWriter out = Files.newBufferedWriter(
                    target.resolve(FILE),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND)) {
                for (final String line : block) {
                    out.write(line);
                    out.write('\n');
                }
            }
        } catch (final IOException | RuntimeException | OutOfMemoryError e) {
            this.stop("cannot log or write the " + label + " report to " + target.resolve(FILE), e);
        }
    }

    /** The lines of one report: the summary, the two site tables and the receiver table. */
    private List<String> block(final String label, final long now) {
        final Collection<Site> all = this.sites.values();
        long csSites = 0;
        for (final Site site : all) {
            csSites += site.contexts;
        }
        final List<Site> byEdges = top(all, TOP_EDGES, site -> site.edges, Site::text);
        long topEdges = 0;
        for (final Site site : byEdges) {
            topEdges += site.edges;
        }
        final List<String> lines = new ArrayList<>();
        lines.add(String.format(
                Locale.ROOT,
                "# %s %s call site fan-out census: elapsed_s=%d ci_sites=%d cs_sites=%d cs_edges=%d top%d_edges=%d"
                        + " top%d_share=%.1f%%",
                Instant.now(),
                label,
                (now - this.start) / NANOS_PER_SECOND,
                all.size(),
                csSites,
                this.edges,
                TOP_EDGES,
                topEdges,
                TOP_EDGES,
                this.edges == 0 ? 0.0 : 100.0 * topEdges / this.edges));
        lines.add(SITE_HEADER);
        int rank = 0;
        for (final Site site : byEdges) {
            lines.add(site.row("edges", ++rank));
        }
        rank = 0;
        for (final Site site : top(all, TOP_DISTINCT, site -> site.distinct, Site::text)) {
            lines.add(site.row("distinct", ++rank));
        }
        lines.add(RECEIVER_HEADER);
        rank = 0;
        for (final Receiver receiver : this.receivers()) {
            lines.add(receiver.row(++rank));
        }
        return lines;
    }

    /**
     * The receiver variables of the virtual and interface call sites with the largest total points-to set size over
     * their context-sensitive variables, at most {@link #TOP_RECEIVERS}, largest first; a variable that is the receiver
     * of several sites is reported under the first site met.
     */
    private List<Receiver> receivers() {
        final CSManager csManager = this.manager;
        if (csManager == null) {
            throw new IllegalStateException("the plugin was given no solver");
        }
        final IdentityHashMap<Var, Receiver> byVar = new IdentityHashMap<>();
        for (final Site site : this.sites.values()) {
            final InvokeExp call = site.invoke.getInvokeExp();
            if ((site.invoke.isVirtual() || site.invoke.isInterface())
                    && call instanceof InvokeInstanceExp instance
                    && !byVar.containsKey(instance.getBase())) {
                final Receiver receiver = new Receiver(site, instance.getBase());
                for (final CSVar csVar : csManager.getCSVarsOf(receiver.var)) {
                    final PointsToSet pts = csVar.getPointsToSet();
                    final int size = pts == null ? 0 : pts.size();
                    receiver.total += size;
                    receiver.max = Math.max(receiver.max, size);
                    receiver.csVars++;
                }
                byVar.put(receiver.var, receiver);
            }
        }
        return top(byVar.values(), TOP_RECEIVERS, receiver -> receiver.total, receiver -> receiver.site.text());
    }

    /**
     * The rows with the largest value, at most {@code limit}, largest first; equal values at the cut are kept in an
     * unspecified order, and only the rows kept are ordered by their text among equal values.
     */
    static <T> List<T> top(
            final Collection<T> rows, final int limit, final ToLongFunction<T> value, final Function<T, String> text) {
        final Comparator<T> ascending = Comparator.comparingLong(value);
        final PriorityQueue<T> smallest = new PriorityQueue<>(limit + 1, ascending);
        for (final T row : rows) {
            if (smallest.size() < limit) {
                smallest.add(row);
            } else if (value.applyAsLong(row) > value.applyAsLong(smallest.element())) {
                smallest.poll();
                smallest.add(row);
            }
        }
        final List<T> kept = new ArrayList<>(smallest);
        kept.sort(ascending.reversed().thenComparing(text));
        return kept;
    }

    /**
     * Stops the counting and every later report, drops the records and logs why. The plugin only measures, so a
     * failure of its own must not abort the analysis, whose result it never changes.
     */
    private void stop(final String reason, final Throwable cause) {
        this.stopped = true;
        // A new empty map, so the grown table goes too.
        this.sites = new IdentityHashMap<>();
        this.lastInvoke = null;
        this.lastSite = null;
        LOG.log(System.Logger.Level.WARNING, "call site fan-out census stops: " + reason, cause);
    }

    /** A cell's text without the separators of the file. */
    private static String cell(final String text) {
        return text.replace('\t', ' ').replace('\n', ' ');
    }

    /** The counts of one context-insensitive call site. */
    static final class Site {

        private final Invoke invoke;
        private long edges;
        private int contexts;
        private int distinct;
        /** The call kinds of the edges, one bit per number of {@link CallKinds}. */
        private int kinds;

        private @Nullable Class<?> otherEdge;
        private @Nullable CSCallSite lastContext;
        /** The first distinct callees, at most {@link #ARRAY_LIMIT}, in the order met. */
        private JMethod[] callees = new JMethod[1];
        /** Every distinct callee, once the site has more than {@link #ARRAY_LIMIT}. */
        private @Nullable Set<JMethod> many;

        private Site(final Invoke invoke) {
            this.invoke = invoke;
        }

        private void add(final Edge<CSCallSite, CSMethod> edge, final CSCallSite csSite) {
            this.edges++;
            if (!csSite.equals(this.lastContext)) {
                this.lastContext = csSite;
                // The solver adds the edge to its site before it notifies the plugins: one edge is the site's first.
                // getEdges() wraps the set in Collections.unmodifiableSet; C2 inlines it and removes the wrapper
                // (no such allocation from Site.add in a flight recording of 26.3).
                if (csSite.getEdges().size() == 1) {
                    this.contexts++;
                }
            }
            final CallKind kind = edge.getKind();
            this.kinds |= 1 << CallKinds.number(kind);
            if (kind == CallKind.OTHER && this.otherEdge == null) {
                this.otherEdge = edge.getClass();
            }
            this.addCallee(edge.getCallee().getMethod());
        }

        private void addCallee(final JMethod callee) {
            final Set<JMethod> set = this.many;
            if (set != null) {
                if (set.add(callee)) {
                    this.distinct++;
                }
                return;
            }
            for (int i = 0; i < this.distinct; i++) {
                if (this.callees[i].equals(callee)) {
                    return;
                }
            }
            if (this.distinct == ARRAY_LIMIT) {
                final Set<JMethod> moved = new HashSet<>(Arrays.asList(this.callees));
                moved.add(callee);
                this.many = moved;
                this.distinct++;
                return;
            }
            if (this.distinct == this.callees.length) {
                this.callees = Arrays.copyOf(this.callees, Math.min(ARRAY_LIMIT, 2 * this.callees.length));
            }
            this.callees[this.distinct++] = callee;
        }

        /** The site's text: container key, line and statement index. */
        private String text() {
            return CallGraphDump.key(this.invoke.getContainer()) + "@L" + this.invoke.getLineNumber() + "#"
                    + this.invoke.getIndex();
        }

        /** The kind of the invoke instruction and the kinds of the edges. */
        private String kindText() {
            final StringBuilder text = new StringBuilder(instructionKind(this.invoke)).append(':');
            String separator = "";
            for (final CallKind kind : KINDS) {
                if ((this.kinds & (1 << CallKinds.number(kind))) != 0) {
                    text.append(separator).append(kind.name());
                    final Class<?> other = this.otherEdge;
                    if (kind == CallKind.OTHER && other != null) {
                        text.append('(').append(other.getSimpleName()).append(')');
                    }
                    separator = "+";
                }
            }
            return text.toString();
        }

        private String row(final String table, final int rank) {
            final StringBuilder samples = new StringBuilder();
            for (int i = 0; i < Math.min(SAMPLES, Math.min(this.distinct, this.callees.length)); i++) {
                samples.append(i == 0 ? "" : ",").append(CallGraphDump.key(this.callees[i]));
            }
            return table
                    + '\t'
                    + rank
                    + '\t'
                    + this.edges
                    + '\t'
                    + this.distinct
                    + '\t'
                    + this.contexts
                    + '\t'
                    + this.kindText()
                    + '\t'
                    + cell(this.text())
                    + '\t'
                    + cell(this.invoke.getMethodRef().toString())
                    + '\t'
                    + cell(samples.toString());
        }
    }

    /** The kind of an invoke instruction. */
    private static String instructionKind(final Invoke invoke) {
        if (invoke.isVirtual()) {
            return "virtual";
        }
        if (invoke.isInterface()) {
            return "interface";
        }
        if (invoke.isStatic()) {
            return "static";
        }
        if (invoke.isSpecial()) {
            return "special";
        }
        return invoke.isDynamic() ? "dynamic" : "other";
    }

    /** The points-to set sizes of one receiver variable over its contexts. */
    private static final class Receiver {

        private final Site site;
        private final Var var;
        private long total;
        private int max;
        private int csVars;

        private Receiver(final Site site, final Var var) {
            this.site = site;
            this.var = var;
        }

        private String row(final int rank) {
            return "receiver\t" + rank + '\t' + this.total + '\t' + this.max + '\t' + this.csVars + '\t'
                    + instructionKind(this.site.invoke) + '\t' + cell(this.site.text()) + '\t'
                    + cell(this.site.invoke.getMethodRef().toString()) + '\t' + cell(this.var.getName());
        }
    }
}
