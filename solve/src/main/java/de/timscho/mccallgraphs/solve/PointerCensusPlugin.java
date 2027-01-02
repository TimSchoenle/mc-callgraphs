package de.timscho.mccallgraphs.solve;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.cs.element.ArrayIndex;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.cs.element.InstanceField;
import pascal.taie.analysis.pta.core.cs.element.Pointer;
import pascal.taie.analysis.pta.core.cs.element.StaticField;
import pascal.taie.analysis.pta.core.heap.MockObj;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.plugin.reflection.LazyMembers;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;

/**
 * Measurement plugin of where the pointers and their points-to sets lie: per pointer kind, and at the finish per method,
 * package, field and array, with the share of the objects that are reflection meta objects. It changes no result; it
 * only reads. It is not part of the call graph profile: a probe adds it through a copy of the profile.
 *
 * <p>At most every interval (system property {@value #INTERVAL} in seconds, default 30; checked every 4096 new
 * points-to sets of variables) it logs one line with the number of pointers of each kind (variables, instance fields,
 * array indexes, static fields and the rest, the mock pointers) and the number of reflection meta objects. At the finish
 * (also after a probe's time limit) it logs that line again, and for each table the top rows (system property {@value
 * #TOP}, default 30) by the total size of the points-to sets they hold, and writes the same rows to {@value #FINAL} in
 * the directory {@code <output>.census} beside the run's output. Tables: every kind; variables by method and by the
 * package of its class; instance fields by field and by the type of their base object; array indexes by the array's type
 * and by the method that allocates the array; static fields by field.
 *
 * <p>A reflection meta object is a mock object of Tai-e's reflection model ({@code MetaObjHelper}): the descriptors
 * {@value #META} and {@value #LOG_META} (by type: {@code Class}, {@code Field}, {@code Method}, {@code Constructor}),
 * {@value #ARRAY_DESCRIPTOR} (the member arrays) and {@value #UNKNOWN_META}; and the lazy member placeholders of Tai-e
 * (option {@code reflection-members-lazy}), one object for the members of one call site in one call context. Every
 * other mock object counts as mock.
 *
 * <p>At the finish it also counts the member meta objects by the call site that produced them ({@link MetaSiteCensus}),
 * logs the summary and the top sites and writes every site to {@value MetaSiteCensus#FILE} in the same directory.
 *
 * <p>A failure of its own (a file it cannot write) stops its reports with a warning and never reaches the analysis.
 */
public final class PointerCensusPlugin implements Plugin {

    /** The system property of the interval between two kind lines, in seconds. */
    static final String INTERVAL = "mccallgraphs.census.interval";

    /** The system property of the number of rows of each table at the finish. */
    static final String TOP = "mccallgraphs.census.top";

    /** The suffix of the directory beside the run's output that receives the plugin's file. */
    static final String DIRECTORY_SUFFIX = ".census";

    /** The file of the tables, written at the finish. */
    static final String FINAL = "census-final.tsv";

    /** Descriptor of the meta objects of reflection inference (Tai-e's name). */
    static final String META = "ReflectionMetaObj";

    /** Descriptor of the meta objects of a reflection log (Tai-e's name). */
    static final String LOG_META = "ReflectionLogMetaObj";

    /** Descriptor of the arrays of meta objects (Tai-e's name). */
    static final String ARRAY_DESCRIPTOR = "ReflectionMetaObjArray";

    /** Descriptor of the unknown meta objects (Tai-e's name). */
    static final String UNKNOWN_META = "UnknownReflectionMetaObj";

    private static final System.Logger LOG = System.getLogger(PointerCensusPlugin.class.getName());
    private static final long DEFAULT_INTERVAL_SECONDS = 30;
    private static final int DEFAULT_TOP = 30;
    private static final long NANOS_PER_SECOND = 1_000_000_000L;
    /** The clock is read once per this many plus one new points-to sets. */
    private static final long CHECK_MASK = 4095;

    private final Table kinds = new Table("kind", String::valueOf);
    private final Table methods = new Table("method", key -> CallGraphDump.key((JMethod) key));
    private final Table packages = new Table("package", String::valueOf);
    private final Table fields = new Table("field", key -> fieldText((JField) key));
    private final Table bases = new Table("field-base", String::valueOf);
    private final Table arrays = new Table("array-type", String::valueOf);
    private final Table sites = new Table(
            "array-site", key -> key instanceof JMethod method ? CallGraphDump.key(method) : String.valueOf(key));
    private final Table statics = new Table("static-field", key -> fieldText((JField) key));
    private final List<Table> tables = List.of(
            this.kinds, this.methods, this.packages, this.fields, this.bases, this.arrays, this.sites, this.statics);

    private @Nullable Solver solver;
    private @Nullable CSManager manager;
    private long intervalNanos;
    private int top;
    private long start;
    private long next;
    private long events;
    private boolean stopped;
    private @Nullable Path directory;

    /** Creates the plugin; the analysis instantiates it by name. */
    public PointerCensusPlugin() {
        // The settings are read at the start of the analysis.
    }

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
        this.manager = solver.getCSManager();
    }

    @Override
    public void onStart() {
        final long seconds = Long.getLong(INTERVAL, DEFAULT_INTERVAL_SECONDS);
        final int rows = Integer.getInteger(TOP, DEFAULT_TOP);
        if (seconds < 1 || rows < 1) {
            throw new IllegalArgumentException(
                    "non-positive " + INTERVAL + " (" + seconds + ") or " + TOP + " (" + rows + ")");
        }
        this.intervalNanos = Math.multiplyExact(seconds, NANOS_PER_SECOND);
        this.top = rows;
        final Path output = CallGraphRun.output();
        final Path target = output.resolveSibling(output.getFileName() + DIRECTORY_SUFFIX);
        this.directory = target;
        try {
            // An earlier run's tables must not pass for this run's when this run writes none.
            Files.deleteIfExists(target.resolve(FINAL));
            Files.deleteIfExists(target.resolve(MetaSiteCensus.FILE));
        } catch (final IOException e) {
            this.stop("cannot delete the tables of an earlier run in " + target, e);
        }
        this.start = System.nanoTime();
        this.next = this.start + this.intervalNanos;
    }

    @Override
    public void onNewPointsToSet(final CSVar csVar, final PointsToSet pts) {
        if ((++this.events & CHECK_MASK) == 0) {
            final long now = System.nanoTime();
            if (now - this.next >= 0) {
                this.next = now + this.intervalNanos;
                this.logKinds(now);
            }
        }
    }

    @Override
    public void onFinish() {
        this.logKinds(System.nanoTime());
        if (this.stopped) {
            return;
        }
        try {
            this.tabulate();
        } catch (final RuntimeException | OutOfMemoryError e) {
            // A probe stops near its heap limit, and the tables may not fit: the plugin only measures, so it drops its
            // tables and lets the plugins after it finish rather than end the analysis with its own error.
            for (final Table table : this.tables) {
                table.counts.clear();
            }
            this.stop("cannot tabulate the points-to sets", e);
            return;
        }
        final StringBuilder block =
                new StringBuilder(8192).append("Pointer census tables (pointers, objects, meta %, key):\n");
        for (final Table table : this.tables) {
            block.append("  top ").append(table.name).append(" rows:\n");
            for (final Map.Entry<Object, Counts> row : table.top(this.top)) {
                final Counts counts = row.getValue();
                block.append(String.format(
                                Locale.ROOT,
                                "    %d\t%d\t%.1f\t",
                                counts.pointers,
                                counts.objects,
                                counts.objects == 0 ? 0.0 : 100.0 * counts.meta() / counts.objects))
                        .append(table.text(row.getKey()))
                        .append('\n');
            }
        }
        LOG.log(System.Logger.Level.INFO, block.toString());
        this.writeFinal();
        this.reportMetaSites();
    }

    /**
     * Logs the summary and the top sites of the {@link MetaSiteCensus} and writes all its sites to {@link
     * MetaSiteCensus#FILE}; a failure of its own stops the reports and never reaches the analysis.
     */
    private void reportMetaSites() {
        final Solver current = this.solver;
        final Path target = this.directory;
        if (this.stopped || current == null || target == null) {
            return;
        }
        try {
            final MetaSiteCensus census = MetaSiteCensus.of(current);
            final int[] exclusives = census.exclusives();
            final StringBuilder block = new StringBuilder(8192).append("Meta object census by creating call site:\n");
            for (final String line : census.summary(exclusives)) {
                block.append("  ").append(line).append('\n');
            }
            block.append("  ").append(MetaSiteCensus.HEADER).append('\n');
            final List<MetaSiteCensus.Site> rows = census.sites();
            for (int i = 0; i < Math.min(this.top, rows.size()); i++) {
                block.append("  ")
                        .append(MetaSiteCensus.row(rows.get(i), exclusives[i]))
                        .append('\n');
            }
            LOG.log(System.Logger.Level.INFO, block.toString());
            census.write(target, exclusives);
        } catch (final IOException | RuntimeException | OutOfMemoryError e) {
            this.stop("cannot count the meta objects by call site", e);
        }
    }

    /** Logs the number of pointers of each kind and of reflection meta objects; a failure stops the reports. */
    private void logKinds(final long now) {
        final CSManager csManager = this.manager;
        if (this.stopped || csManager == null) {
            return;
        }
        try {
            final long vars = csManager.getCSVars().size();
            final long instanceFields = csManager.getInstanceFields().size();
            final long arrayIndexes = csManager.getArrayIndexes().size();
            final long staticFields = csManager.getStaticFields().size();
            final long total = csManager.getNumberOfPointers();
            long metaObjects = 0;
            for (final CSObj object : csManager.getObjects()) {
                if (Category.of(object.getObject()).isMeta()) {
                    metaObjects++;
                }
            }
            LOG.log(
                    System.Logger.Level.INFO,
                    String.format(
                            Locale.ROOT,
                            "Pointer census: elapsed_s=%d csvar=%d instance_field=%d array_index=%d static_field=%d"
                                    + " other=%d pointers=%d meta_objects=%d",
                            (now - this.start) / NANOS_PER_SECOND,
                            vars,
                            instanceFields,
                            arrayIndexes,
                            staticFields,
                            total - vars - instanceFields - arrayIndexes - staticFields,
                            total,
                            metaObjects));
        } catch (final RuntimeException e) {
            this.stop("cannot count the pointers", e);
        }
    }

    /** Counts every pointer's points-to set into the tables. */
    private void tabulate() {
        final CSManager csManager = this.manager;
        if (csManager == null) {
            throw new IllegalStateException("the plugin was given no solver");
        }
        final long[] scratch = new long[Category.VALUES.size()];
        for (final CSVar pointer : csManager.getCSVars()) {
            final int size = count(pointer, scratch);
            final JMethod method = pointer.getVar().getMethod();
            this.kinds.add("CSVar", size, scratch);
            this.methods.add(method, size, scratch);
            this.packages.add(packageOf(method.getDeclaringClass().getName()), size, scratch);
        }
        for (final InstanceField pointer : csManager.getInstanceFields()) {
            final int size = count(pointer, scratch);
            final Obj base = pointer.getBase().getObject();
            this.kinds.add("InstanceField", size, scratch);
            this.fields.add(pointer.getField(), size, scratch);
            this.bases.add(Category.of(base).name() + " " + base.getType().getName(), size, scratch);
        }
        for (final ArrayIndex pointer : csManager.getArrayIndexes()) {
            final int size = count(pointer, scratch);
            final Obj array = pointer.getArray().getObject();
            this.kinds.add("ArrayIndex", size, scratch);
            this.arrays.add(Category.of(array).name() + " " + array.getType().getName(), size, scratch);
            this.sites.add(
                    array.getContainerMethod().<Object>map(method -> method).orElse("(none)"), size, scratch);
        }
        for (final StaticField pointer : csManager.getStaticFields()) {
            final int size = count(pointer, scratch);
            this.kinds.add("StaticField", size, scratch);
            this.statics.add(pointer.getField(), size, scratch);
        }
        csManager.mockPointers().forEach(pointer -> this.kinds.add("MockPointer", count(pointer, scratch), scratch));
    }

    /** Counts the objects of a pointer's points-to set by category into {@code scratch}; returns the set's size. */
    private static int count(final Pointer pointer, final long[] scratch) {
        Arrays.fill(scratch, 0);
        final PointsToSet pts = pointer.getPointsToSet();
        if (pts == null) {
            return 0;
        }
        int size = 0;
        for (final CSObj object : pts) {
            scratch[Category.of(object.getObject()).number()]++;
            size++;
        }
        return size;
    }

    private void writeFinal() {
        final Path target = this.directory;
        if (target == null) {
            return;
        }
        try {
            Files.createDirectories(target);
            try (BufferedWriter out = Files.newBufferedWriter(target.resolve(FINAL), StandardCharsets.UTF_8)) {
                out.write("table\tpointers\tobjects\tmeta");
                for (final Category category : Category.VALUES) {
                    out.write('\t');
                    out.write(category.name());
                }
                out.write("\tkey\n");
                for (final Table table : this.tables) {
                    for (final Map.Entry<Object, Counts> row : table.top(this.top)) {
                        final Counts counts = row.getValue();
                        out.write(table.name + '\t' + counts.pointers + '\t' + counts.objects + '\t' + counts.meta());
                        for (final long count : counts.byCategory) {
                            out.write('\t');
                            out.write(Long.toString(count));
                        }
                        out.write('\t');
                        out.write(table.text(row.getKey()));
                        out.write('\n');
                    }
                }
            }
        } catch (final IOException | RuntimeException e) {
            this.stop("cannot write " + target.resolve(FINAL), e);
        }
    }

    /**
     * Stops every later report and logs why. The plugin only measures, so a failure of its own must not abort the
     * analysis, whose result it never changes.
     */
    private void stop(final String reason, final Throwable cause) {
        this.stopped = true;
        LOG.log(System.Logger.Level.WARNING, "pointer census stops: " + reason, cause);
    }

    private static String fieldText(final JField field) {
        return field.getDeclaringClass().getName() + "." + field.getName();
    }

    /** The package of a class name, {@code (default)} for none. */
    static String packageOf(final String className) {
        final int dot = className.lastIndexOf('.');
        return dot < 0 ? "(default)" : className.substring(0, dot);
    }

    /** The category of an object: plain, a mock object, or a reflection meta object of one kind. */
    enum Category {
        PLAIN(0, false),
        MOCK(1, false),
        META_CLASS(2, true),
        META_FIELD(3, true),
        META_METHOD(4, true),
        META_CONSTRUCTOR(5, true),
        META_OTHER(6, true),
        META_ARRAY(7, true),
        META_UNKNOWN(8, true),
        /** A lazy member placeholder of Tai-e (option {@code reflection-members-lazy}), standing for its members. */
        LAZY_PLACEHOLDER(9, true);

        static final List<Category> VALUES = List.of(values());

        private final int number;
        private final boolean meta;

        Category(final int number, final boolean meta) {
            this.number = number;
            this.meta = meta;
        }

        /** The place of this category in the counts of a row. */
        int number() {
            return this.number;
        }

        /** Whether this is a category of reflection meta objects. */
        boolean isMeta() {
            return this.meta;
        }

        static Category of(final Obj obj) {
            if (LazyMembers.isPlaceholder(obj)) {
                return LAZY_PLACEHOLDER;
            }
            if (!(obj instanceof MockObj mock)) {
                return PLAIN;
            }
            final String descriptor = mock.getDescriptor().string();
            if (META.equals(descriptor) || LOG_META.equals(descriptor)) {
                return switch (obj.getType().getName()) {
                    case "java.lang.Class" -> META_CLASS;
                    case "java.lang.reflect.Field" -> META_FIELD;
                    case "java.lang.reflect.Method" -> META_METHOD;
                    case "java.lang.reflect.Constructor" -> META_CONSTRUCTOR;
                    default -> META_OTHER;
                };
            }
            if (ARRAY_DESCRIPTOR.equals(descriptor)) {
                return META_ARRAY;
            }
            return UNKNOWN_META.equals(descriptor) ? META_UNKNOWN : MOCK;
        }
    }

    /** The pointers, objects and objects by category of one row. */
    private static final class Counts {

        private final long[] byCategory = new long[Category.VALUES.size()];
        private long pointers;
        private long objects;

        private long meta() {
            long meta = 0;
            for (final Category category : Category.VALUES) {
                if (category.isMeta()) {
                    meta += this.byCategory[category.number()];
                }
            }
            return meta;
        }
    }

    /** One table: the counts of its keys (methods, fields, texts), each key's text built only for the rows reported. */
    private static final class Table {

        private final String name;
        private final Function<Object, String> texts;
        private final Map<Object, Counts> counts = new HashMap<>();

        private Table(final String name, final Function<Object, String> texts) {
            this.name = name;
            this.texts = texts;
        }

        private void add(final Object key, final int size, final long[] byCategory) {
            final Counts row = this.counts.computeIfAbsent(key, ignored -> new Counts());
            row.pointers++;
            row.objects += size;
            for (int category = 0; category < byCategory.length; category++) {
                row.byCategory[category] += byCategory[category];
            }
        }

        /**
         * The rows with the most objects, at most {@code limit}, most first; the rows are ranked by count alone (equal
         * counts at the cut in an unspecified order), and only the rows kept are ordered by text among equal counts.
         */
        private List<Map.Entry<Object, Counts>> top(final int limit) {
            final Comparator<Map.Entry<Object, Counts>> byObjects = Comparator.comparingLong(
                            (Map.Entry<Object, Counts> row) -> row.getValue().objects)
                    .reversed();
            final List<Map.Entry<Object, Counts>> ranked = new ArrayList<>(this.counts.entrySet());
            ranked.sort(byObjects);
            final List<Map.Entry<Object, Counts>> kept =
                    new ArrayList<>(ranked.subList(0, Math.min(limit, ranked.size())));
            kept.sort(byObjects.thenComparing(row -> this.text(row.getKey())));
            return kept;
        }

        private String text(final Object key) {
            return this.texts.apply(key).replace('\t', ' ').replace('\n', ' ');
        }
    }
}
