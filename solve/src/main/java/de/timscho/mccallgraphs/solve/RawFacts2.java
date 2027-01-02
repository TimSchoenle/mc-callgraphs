package de.timscho.mccallgraphs.solve;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.ToIntFunction;
import java.util.zip.GZIPOutputStream;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.ArrayIndex;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.cs.element.InstanceField;
import pascal.taie.analysis.pta.core.cs.element.Pointer;
import pascal.taie.analysis.pta.core.cs.element.StaticField;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.ArrayAccess;
import pascal.taie.ir.exp.CastExp;
import pascal.taie.ir.exp.ClassLiteral;
import pascal.taie.ir.exp.FieldAccess;
import pascal.taie.ir.exp.InstanceFieldAccess;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.proginfo.ExceptionEntry;
import pascal.taie.ir.stmt.AssignLiteral;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Catch;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadArray;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Return;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.ir.stmt.StoreField;
import pascal.taie.ir.stmt.Throw;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;

/**
 * Writes what a finished solve knows about objects, so that later questions need no new
 * solve: every points-to set (of variables, instance fields, static fields and array elements, each distinct set once),
 * the objects with their heap contexts, and per reached method the statements that move, store, load, make, throw or hand
 * on references. Calls and their targets stand in the solved export beside it.
 *
 * <p>Nothing is judged here. A pointer without a set is left out. Files are gzip; numbers are unsigned varints.
 */
public final class RawFacts2 implements Plugin {

    /** System property: the directory to write. */
    static final String DIRECTORY = "tai.raw2";

    /** The last line of a text file, before the number of its rows; the binary files end with this word and their number of numbers. */
    static final String END = "# end ";

    /** System property: the id of the run's inputs (jars, class path, options), 64 hexadecimal digits; it stands in the first line of every file. */
    static final String RUN = "tai.run";

    /** The number of the format. A reader refuses any other, and a file without this first line. 4 with the option {@code reflective-array-merge-classes}: an object may stand for many classes ({@link RawMergedArrays}). */
    private static int format = 3;

    static void formatOf(final Solver solver) {
        format = solver.getOptions().getBoolean(pascal.taie.analysis.pta.core.heap.MergedArrayClasses.OPTION) ? 4 : 3;
    }

    /** The first line of the file {@code name}, in the binary files too. */
    static String head(final String name) {
        final String run = System.getProperty(RUN, "");
        if (!run.matches("[0-9a-f]{64}")) {
            throw new IllegalStateException("REFUSED: -D" + RUN + " names no run: '" + run + "'");
        }
        return "# raw " + format + " " + name + " " + run + "\n";
    }

    private @Nullable Solver solver;
    private final Map<String, Long> counts = new TreeMap<>();

    /** Created by the analysis by name. */
    public RawFacts2() {}

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
        // refuses now, not when the facts are written, hours later
        formatOf(solver);
        head("start");
        WriterThreads.check(plugins(solver));
        if (!solver.getOptions().getBoolean("pfg-plugin-flows")
                || solver.getOptions().getBoolean("release-pointer-flow-graph")) {
            throw new IllegalStateException(
                    "REFUSED: the raw facts need the options pfg-plugin-flows:true and release-pointer-flow-graph:false");
        }
    }

    /** The objects looked at so far, and each by the hash of its text; for {@link #unique} only. */
    private final Set<Obj> seen = Collections.newSetFromMap(new IdentityHashMap<>());

    private final Map<String, Obj> byText = new HashMap<>();
    private long nodes;
    private long next = 1 << 10;
    /** Up to so many nodes a run with such a fault is ended: little work is lost. */
    private static final long EARLY = 100_000;

    @Override
    public void onNewCSMethod(final CSMethod method) {
        if (++this.nodes >= this.next) {
            this.next += this.next / 2;
            this.unique();
        }
    }

    @Override
    public void onPhaseFinish() {
        this.unique();
    }

    /**
     * Two objects of one text cannot be told apart in the facts. That is asked while the solve runs, whenever it has half as many nodes more: near its start such a run ends at once, later it is told
     * and goes on, and the facts carry the fault ({@link #fault}). Left to the writing, which asks again: merged objects, whose text grows, and objects named by a call that stands in no body, which need what another plugin says at the end.
     */
    private void unique() {
        final boolean[] isLater = new boolean[1];
        final ContextText.Sites sites = new ContextText.Sites() {
            @Override
            public String of(final Invoke site) {
                isLater[0] |= !inIr(site);
                return place(site.getContainer(), site);
            }

            @Override
            public String at(final java.util.Optional<JMethod> container, final Stmt statement) {
                return place(container.orElse(null), statement);
            }
        };
        for (final CSObj one : CallGraphDump.require(this.solver).getCSManager().getObjects()) {
            final Obj object = one.getObject();
            if (object instanceof pascal.taie.analysis.pta.core.heap.MergedObj || !this.seen.add(object)) {
                continue;
            }
            isLater[0] = false;
            final String text = object.getType().getName() + "\t" + ContextText.object(object, sites);
            if (isLater[0]) {
                continue;
            }
            final Obj other =
                    this.byText.putIfAbsent(java.util.HexFormat.of().formatHex(Sets.digest(utf8(text)), 0, 16), object);
            if (other != null) {
                final String what = "two objects share the text " + text + " (found after " + this.nodes + " nodes): "
                        + other + " and " + object;
                if (this.nodes < EARLY) {
                    throw new IllegalStateException("REFUSED: " + what);
                }
                RunLog.line("RAW2 FAULT TO COME " + what);
            }
        }
    }

    @Override
    public void onFinish() {
        this.seen.clear();
        this.byText.clear();
        final long started = System.nanoTime();
        final Path directory = Path.of(System.getProperty(DIRECTORY));
        try {
            Files.createDirectories(directory);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        final Solver current = CallGraphDump.require(this.solver);
        if (WriterThreads.isGraphNext(plugins(current)) && WriterThreads.isBeside(WriterThreads.Part.FACTS)) {
            WriterThreads.started(WriterThreads.Part.FACTS);
            final AfterSolve after = new AfterSolve();
            current.getResult().storeResult(AfterSolve.KEY, after);
            after.start("raw facts", current, () -> this.write(current, directory, started, after));
            return;
        }
        try {
            this.write(current, directory, started, null);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static List<?> plugins(final Solver solver) {
        return (List<?>) solver.getOptions().get("plugins");
    }

    private void write(final Solver current, final Path directory, final long started, final @Nullable AfterSolve after)
            throws IOException, InterruptedException {
        this.write(current, directory, after);
        this.counts.put("write-ms", (System.nanoTime() - started) / 1_000_000);
        this.counts.forEach((name, count) -> RunLog.line("RAW2 " + name + " " + count));
    }

    private void write(final Solver current, final Path directory, final @Nullable AfterSolve after)
            throws IOException, InterruptedException {
        final CSManager manager = current.getCSManager();
        final ObjectMethodsSites records =
                current.getResult().getResult(ObjectMethodsSites.KEY, new ObjectMethodsSites());
        final ContextText.Sites sites = new ContextText.Sites() {
            @Override
            public String of(final Invoke site) {
                return siteText(site, records);
            }

            @Override
            public String at(final java.util.Optional<JMethod> container, final Stmt statement) {
                return place(container.orElse(null), statement);
            }
        };
        final WriterStep ofContexts = WriterStep.begin("contexts");
        final ContextText texts = new ContextText(sites);

        final Set<JMethod> reached = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<Context> contexts = new HashSet<>();
        current.getCallGraph().reachableMethods().forEach((CSMethod node) -> {
            reached.add(node.getMethod());
            contexts.add(node.getContext());
        });
        final List<CSObj> objects = new ArrayList<>(manager.getObjects());
        objects.forEach(object -> contexts.add(object.getContext()));
        manager.getCSVars().forEach(variable -> contexts.add(variable.getContext()));

        final Map<Context, String> contextTexts = new HashMap<>();
        contexts.forEach(context -> contextTexts.put(context, texts.of(context)));
        final List<Context> sortedContexts = new ArrayList<>(contexts);
        sortedContexts.sort(Comparator.comparing(contextTexts::get, CallGraphText.BYTE_ORDER));
        final Map<Context, Integer> contextIds = new HashMap<>();
        sortedContexts.forEach(context -> contextIds.put(context, contextIds.size()));
        for (int id = 1; id < sortedContexts.size(); id++) {
            if (Objects.requireNonNull(contextTexts.get(sortedContexts.get(id)))
                    .equals(contextTexts.get(sortedContexts.get(id - 1)))) {
                this.fault("two contexts of one text: " + contextTexts.get(sortedContexts.get(id)));
            }
        }
        lines(
                directory,
                "contexts",
                sortedContexts.stream().map(contextTexts::get).toList());
        this.counts.put("contexts", (long) sortedContexts.size());
        ofContexts.end();

        final WriterStep ofObjects = WriterStep.begin("objects");
        final int[] objectIds = this.objects(directory, objects, contextIds, sites);
        ofObjects.end();
        final WriterStep ofFields = WriterStep.begin("fields");
        final Map<JField, Integer> fields = this.fields(directory, manager, named(reached));
        ofFields.end();

        try (Sink sets = new Sink(directory, "sets")) {
            final Sets distinct = new Sets(sets, objectIds);
            final WriterStep ofVariables = WriterStep.begin("variables and their sets");
            this.variables(directory, manager, contextIds, distinct);
            ofVariables.end();
            final WriterStep ofHeap = WriterStep.begin("heap and its sets");
            this.heap(directory, manager, objectIds, fields, distinct);
            ofHeap.end();
            // second build: queues
            this.counts.put("sets", (long) distinct.ids.size());
            this.counts.put("set-elements", distinct.elements);
            sets.end();
        }
        final WriterStep ofCode = WriterStep.begin("code, methods, classes");
        this.code(directory, "code", reached, fields);
        final Set<JMethod> unreached = Collections.newSetFromMap(new IdentityHashMap<>());
        this.methods(directory, reached, unreached);
        this.code(directory, "unreached", unreached, fields);
        this.classes(directory, reached);
        ofCode.end();
        if (after != null) {
            // everything above only reads the solver; from here on entries may be made in it
            final WriterStep ofWaiting = WriterStep.begin("wait for the solved export");
            after.awaitExported();
            ofWaiting.end();
        }
        final RawPlaces places = new RawPlaces(current, reached, contextIds, sites);
        final Map<String, Long> besideCounts = new TreeMap<>();
        final int flowThreads = WriterThreads.flows(after != null && after.isExported());
        final java.util.concurrent.FutureTask<List<String>> beside = new java.util.concurrent.FutureTask<>(() -> {
            RawCalls.write(directory, places, this.rows, besideCounts);
            RawOpen.write(directory, places, records, this.rows, besideCounts);
            return RawDecided.write(directory, places, besideCounts);
        });
        if (after == null || !after.isExported() || !WriterThreads.isBeside(WriterThreads.Part.CALLS)) {
            // the solver may still lack entries that these make when they ask for them
            beside.run();
            this.close(directory, beside, besideCounts);
            RawFlows.write(directory, places, this.rows, this.helpers, objectIds, fields, this.counts, flowThreads);
            return;
        }
        WriterThreads.started(WriterThreads.Part.CALLS);
        new Thread(beside, "raw calls").start();
        try {
            RawFlows.write(directory, places, this.rows, this.helpers, objectIds, fields, this.counts, flowThreads);
        } finally {
            // if the flows fail, everything else stands and is known to be whole
            this.close(directory, beside, besideCounts);
        }
    }

    /** Waits for the calls, the open places and the decided calls, and closes the facts without the flows. */
    private void close(
            final Path directory,
            final java.util.concurrent.FutureTask<List<String>> beside,
            final Map<String, Long> besideCounts)
            throws IOException, InterruptedException {
        try {
            beside.get().forEach(this::fault);
        } catch (final java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException(
                    "the calls, the open places or the decided calls are not written", e.getCause());
        }
        this.counts.putAll(besideCounts);
        this.closed(directory);
    }

    /**
     * {@code facts.txt}: the files written so far with their sizes and hashes, and a last row that the flows are still to come. A folder with this file and without {@code flows.txt.gz} has all
     * facts but the flows. Rows {@code FAULT}: what is wrong with the facts; a reader refuses such a folder, but the solve is not lost.
     */
    private void closed(final Path directory) throws IOException {
        final StringBuilder text = new StringBuilder(head("facts"));
        final List<Path> files;
        try (java.util.stream.Stream<Path> all = Files.list(directory)) {
            files = all.filter(file -> file.getFileName().toString().endsWith(".gz")
                            && !file.getFileName().toString().equals("flows.txt.gz"))
                    .sorted()
                    .toList();
        }
        for (final Path file : files) {
            final MessageDigest digest;
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (final NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
            try (java.io.InputStream in = Files.newInputStream(file);
                    OutputStream sum = new java.security.DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
                in.transferTo(sum);
            }
            text.append(file.getFileName())
                    .append('\t')
                    .append(Files.size(file))
                    .append('\t')
                    .append(java.util.HexFormat.of().formatHex(digest.digest()))
                    .append('\n');
        }
        this.faults.forEach(fault ->
                text.append("FAULT\t").append(fault.replaceAll("\\s+", " ")).append('\n'));
        text.append("flows.txt.gz\tto come\n")
                .append(END)
                .append(files.size() + this.faults.size() + 1)
                .append('\n');
        Files.writeString(directory.resolve("facts.txt"), text);
    }

    /** What the facts cannot tell apart. The solve took hours, so the facts are written all the same and say it themselves. */
    private final List<String> faults = new ArrayList<>();

    private void fault(final String what) {
        this.faults.add(what);
        RunLog.line("RAW2 FAULT " + what);
    }

    /** Every method of the program with its state, in the order of methods.txt. */
    private Map<String, String> rows = Map.of();

    /** Writes the objects in the order of their texts; answers their ids by the solver's index. */
    private int[] objects(
            final Path directory,
            final List<CSObj> objects,
            final Map<Context, Integer> contexts,
            final ContextText.Sites sites)
            throws IOException {
        final IdentityHashMap<CSObj, String> texts = new IdentityHashMap<>();
        int largest = 0;
        for (final CSObj object : objects) {
            texts.put(
                    object,
                    object.getObject().getType().getName() + "\t" + ContextText.object(object.getObject(), sites) + "\t"
                            + contexts.get(object.getContext()));
            largest = Math.max(largest, object.getIndex());
        }
        final List<CSObj> sorted = new ArrayList<>(objects);
        sorted.sort(Comparator.comparing(texts::get, CallGraphText.BYTE_ORDER));
        final int[] ids = new int[largest + 1];
        Arrays.fill(ids, -1);
        for (int id = 0; id < sorted.size(); id++) {
            ids[sorted.get(id).getIndex()] = id;
            if (id > 0 && Objects.requireNonNull(texts.get(sorted.get(id))).equals(texts.get(sorted.get(id - 1)))) {
                this.fault("two objects of one text: " + texts.get(sorted.get(id)));
            }
        }
        lines(directory, "objects", sorted.stream().map(texts::get).toList());
        this.counts.put("objects", (long) sorted.size());
        return ids;
    }

    private Map<JField, Integer> fields(final Path directory, final CSManager manager, final Set<JMethod> reached)
            throws IOException {
        final Map<String, JField> byKey = new TreeMap<>(CallGraphText.BYTE_ORDER);
        manager.getInstanceFields().forEach(field -> byKey.put(key(field.getField()), field.getField()));
        manager.getStaticFields().forEach(field -> byKey.put(key(field.getField()), field.getField()));
        for (final JMethod method : reached) {
            if (!method.isAbstract()) {
                for (final Stmt stmt : method.getIR().getStmts()) {
                    final FieldAccess access = stmt instanceof StoreField store
                            ? store.getFieldAccess()
                            : stmt instanceof LoadField load ? load.getFieldAccess() : null;
                    final JField field =
                            access == null ? null : access.getFieldRef().resolveNullable();
                    if (field != null) {
                        byKey.put(key(field), field);
                    }
                }
            }
        }
        final Map<JField, Integer> ids = new HashMap<>();
        byKey.values().forEach(field -> ids.put(field, ids.size()));
        lines(
                directory,
                "fields",
                byKey.entrySet().stream()
                        .map(row -> row.getKey() + " " + flags(row.getValue().getModifiers()))
                        .toList());
        this.counts.put("fields", (long) ids.size());
        return ids;
    }

    /** The first number of a helper variable: above every variable the bytecode of a method can have. */
    private static final int HELPER = 100_000;

    /** The helper variables with the number each got. */
    private final IdentityHashMap<Var, Integer> helpers = new IdentityHashMap<>();

    /** Per variable of a method, in the method's own numbering, its sets by context. */
    private void variables(
            final Path directory, final CSManager manager, final Map<Context, Integer> contexts, final Sets sets)
            throws IOException {
        final Map<String, List<Var>> byMethod = new TreeMap<>(CallGraphText.BYTE_ORDER);
        for (final Var variable : manager.getVars()) {
            final JMethod method = variable.getMethod();
            byMethod.computeIfAbsent(method == null ? "-" : CallGraphDump.key(method), _ -> new ArrayList<>())
                    .add(variable);
        }
        long pointers = 0;
        try (Sink out = new Sink(directory, "variables")) {
            out.varint(byMethod.size());
            for (final Map.Entry<String, List<Var>> entry : byMethod.entrySet()) {
                final List<Var> variables = entry.getValue();
                sort(variables, manager, contexts, sets);
                int helper = HELPER;
                out.text(entry.getKey());
                out.varint(variables.size());
                for (final Var variable : variables) {
                    final List<CSVar> held = filled(variable, manager, contexts);
                    if (variable.getIndex() < 0) {
                        this.helpers.put(variable, helper);
                    }
                    out.varint((variable.getIndex() < 0 ? helper++ : variable.getIndex()) + 1L);
                    out.varint(held.size());
                    for (final CSVar element : held) {
                        out.varint(Objects.requireNonNull(contexts.get(element.getContext())));
                        out.varint(sets.id(element));
                    }
                    pointers += held.size();
                }
            }
            out.end();
        }
        this.counts.put("filled-variables", pointers);
    }

    /**
     * Sorts the variables of a method by their numbers, the helper variables behind them by what they hold: a helper variable
     * a plugin made has no number and a name with a running counter, and neither is stable between runs. Of two that hold
     * the same, the one of the earlier place comes first ({@link HelperNames}).
     */
    private static void sort(
            final List<Var> variables, final CSManager manager, final Map<Context, Integer> contexts, final Sets sets) {
        final IdentityHashMap<Var, HelperOrder.Held<PointsToSet>> contents = new IdentityHashMap<>();
        for (final Var variable : variables) {
            if (variable.getIndex() < 0) {
                contents.put(variable, Sets.held(variable, manager, contexts));
            }
        }
        final Comparator<Var> byContent = Comparator.comparing(contents::get, new HelperOrder<>(sets::sorted));
        variables.sort((one, other) -> {
            if (one.getIndex() >= 0 || other.getIndex() >= 0) {
                return Integer.compare(
                        one.getIndex() < 0 ? HELPER : one.getIndex(), other.getIndex() < 0 ? HELPER : other.getIndex());
            }
            final int content = byContent.compare(one, other);
            return content != 0 ? content : HelperNames.sortable(one).compareTo(HelperNames.sortable(other));
        });
    }

    /** What a variable holds, for each context in which it holds something, in the order of the contexts. */
    private static List<CSVar> filled(
            final Var variable, final CSManager manager, final Map<Context, Integer> contexts) {
        final List<CSVar> held = new ArrayList<>();
        for (final CSVar element : manager.getCSVarsOf(variable)) {
            if (isFilled(element)) {
                held.add(element);
            }
        }
        held.sort(Comparator.comparingInt(element -> contexts.get(element.getContext())));
        return held;
    }

    private void heap(
            final Path directory,
            final CSManager manager,
            final int[] objects,
            final Map<JField, Integer> fields,
            final Sets sets)
            throws IOException {
        final List<InstanceField> instance = new ArrayList<>(manager.getInstanceFields());
        instance.removeIf(field -> !isFilled(field));
        instance.sort(Comparator.comparingInt((InstanceField field) -> fields.get(field.getField()))
                .thenComparingInt(field -> objects[field.getBase().getIndex()]));
        final List<StaticField> statics = new ArrayList<>(manager.getStaticFields());
        statics.removeIf(field -> !isFilled(field));
        statics.sort(Comparator.comparingInt(field -> fields.get(field.getField())));
        final List<ArrayIndex> arrays = new ArrayList<>(manager.getArrayIndexes());
        arrays.removeIf(array -> !isFilled(array));
        arrays.sort(Comparator.comparingInt(array -> objects[array.getArray().getIndex()]));
        try (Sink out = new Sink(directory, "heap")) {
            out.varint(instance.size());
            for (final InstanceField field : instance) {
                out.varint(Objects.requireNonNull(fields.get(field.getField())));
                out.varint(objects[field.getBase().getIndex()]);
                out.varint(sets.id(field));
            }
            out.varint(statics.size());
            for (final StaticField field : statics) {
                out.varint(Objects.requireNonNull(fields.get(field.getField())));
                out.varint(sets.id(field));
            }
            out.varint(arrays.size());
            for (final ArrayIndex array : arrays) {
                out.varint(objects[array.getArray().getIndex()]);
                out.varint(sets.id(array));
            }
            out.end();
        }
        this.counts.put("filled-instance-fields", (long) instance.size());
        this.counts.put("filled-static-fields", (long) statics.size());
        this.counts.put("filled-arrays", (long) arrays.size());
    }

    /**
     * Every class of the program with its superclass, its kind, whether it has a start body (and the solve reaches it), whether
     * an interface has a default method (then a class start starts it too), and its interfaces.
     */
    private void classes(final Path directory, final Set<JMethod> reached) throws IOException {
        final Map<String, String> byName = new TreeMap<>(CallGraphText.BYTE_ORDER);
        pascal.taie.World.get().getClassHierarchy().allClasses().forEach(type -> {
            final List<String> interfaces = new ArrayList<>();
            type.getInterfaces().forEach(one -> interfaces.add(one.getName().replace('.', '/')));
            final JMethod start = type.getClinit();
            final boolean isDefault = type.isInterface()
                    && type.getDeclaredMethods().stream()
                            .anyMatch(method -> !method.isAbstract() && !method.isStatic());
            byName.put(
                    type.getName().replace('.', '/'),
                    (type.getSuperClass() == null
                                    ? "-"
                                    : type.getSuperClass().getName().replace('.', '/')) + "\t"
                            + (type.isInterface() ? "interface" : type.isAbstract() ? "abstract" : "class") + "\t"
                            + (start == null ? "-" : reached.contains(start) ? "start" : "start-unreached") + "\t"
                            + (isDefault ? "default" : "-") + "\t" + String.join(",", interfaces) + "\t"
                            + (type.isPhantom() ? "-" : Integer.toString(flags(type.getModifiers()) & ~NESTED)));
        });
        lines(
                directory,
                "classes",
                byName.entrySet().stream()
                        .map(row -> row.getKey() + "\t" + row.getValue())
                        .toList());
        this.counts.put("classes", (long) byName.size());
    }

    /** The methods whose bodies the export writes: the reached ones and every client method. */
    private static Set<JMethod> named(final Set<JMethod> reached) {
        final Set<JMethod> all = Collections.newSetFromMap(new IdentityHashMap<>());
        all.addAll(reached);
        final java.util.function.Predicate<JMethod> client = client();
        pascal.taie.World.get()
                .getClassHierarchy()
                .allClasses()
                .forEach(type ->
                        type.getDeclaredMethods().stream().filter(client).forEach(all::add));
        return all;
    }

    private static java.util.function.Predicate<JMethod> client() {
        return ClientMethods.ofRunningAnalysis();
    }

    /**
     * Every method of the program with why it has facts or none: reached, abstract, native, ignored (the solve answers its calls by
     * a model and never reads the body), not analysed (library code outside the scope of the run), or not reached.
     */
    private void methods(final Path directory, final Set<JMethod> reached, final Set<JMethod> unreached)
            throws IOException {
        final java.util.function.Predicate<JMethod> client = client();
        final Set<?> ignored;
        try { // the solver keeps this set to itself; the product needs a getter in the fork
            final var held = CallGraphDump.require(this.solver).getClass().getDeclaredField("ignoredMethods");
            held.setAccessible(true);
            ignored = (Set<?>) held.get(this.solver);
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        final boolean onlyApp = CallGraphDump.require(this.solver).getOptions().getBoolean("only-app");
        final Map<String, Integer> access = new HashMap<>();
        final Map<String, String> states = new TreeMap<>(CallGraphText.BYTE_ORDER);
        pascal.taie.World.get()
                .getClassHierarchy()
                .allClasses()
                .forEach(type -> type.getDeclaredMethods().forEach(method -> {
                    final String why = state(
                            method,
                            ignored.contains(method),
                            reached.contains(method),
                            onlyApp && !type.isApplication());
                    if (client.test(method)
                            && !reached.contains(method)
                            && !method.isAbstract()
                            && !method.isNative()) {
                        unreached.add(method);
                    }
                    states.put(CallGraphDump.key(method), why);
                    access.put(CallGraphDump.key(method), flags(method.getModifiers()));
                }));
        this.rows = states;
        lines(
                directory,
                "methods",
                states.entrySet().stream()
                        .map(row -> row.getKey() + "\t" + row.getValue() + "\t" + access.get(row.getKey()))
                        .toList());
        this.counts.put("methods", (long) states.size());
        this.counts.put("client-methods-not-reached", (long) unreached.size());
    }

    /** The word for a method in methods.txt. */
    private static String state(
            final JMethod method, final boolean isIgnored, final boolean isReached, final boolean isOutside) {
        if (method.isAbstract()) {
            return "abstract";
        }
        if (isIgnored) {
            return isReached ? "reached-model" : "model";
        }
        if (isReached) {
            return method.isNative() ? "reached-native" : "reached";
        }
        return isOutside ? "not-analysed" : "not-reached";
    }

    /** The statements of every reached method, a line each: kind, statement index, source line, operands by variable index. */
    private void code(
            final Path directory, final String name, final Set<JMethod> reached, final Map<JField, Integer> fields)
            throws IOException {
        final Map<String, JMethod> sorted = new TreeMap<>(CallGraphText.BYTE_ORDER);
        reached.forEach(method -> sorted.put(CallGraphDump.key(method), method));
        long statements = 0;
        try (RawParts out = new RawParts(directory, name)) {
            for (final Map.Entry<String, JMethod> entry : sorted.entrySet()) {
                final JMethod method = entry.getValue();
                if (method.isAbstract()) {
                    continue;
                }
                final Code code = rowsOf(
                        entry.getKey(), method, method.getIR(), field -> Objects.requireNonNull(fields.get(field)));
                out.method(entry.getKey());
                out.print(code.head());
                for (final String statement : code.statements()) {
                    out.statement(statement);
                }
                statements += code.statements().size();
                for (final String handler : code.handlers()) {
                    out.print(handler);
                }
            }
        }
        this.counts.put("statements-" + name, statements);
    }

    /**
     * A method as the code facts write it, each row with its end.
     *
     * @param head the row with its key and its variables
     * @param statements its statements
     * @param handlers its handlers
     */
    record Code(String head, List<String> statements, List<String> handlers) {}

    /** The rows of a method with this body; a field is named by its number. */
    static Code rowsOf(final String key, final JMethod method, final IR ir, final ToIntFunction<JField> fields) {
        final String head = "M " + key + " " + (method.isStatic() ? "s" : "i")
                + (method.isNative() ? "n" : "-")
                + " this=" + (ir.getThis() == null ? -1 : ir.getThis().getIndex()) + " params="
                + indexes(ir.getParams())
                + " returns="
                + indexes(ir.getReturnVars().stream()
                        .sorted(Comparator.comparingInt(Var::getIndex))
                        .toList()) + " numbers=" + numbers(ir) + "\n";
        final int[] indexes = pascal.taie.frontend.java.ir.BytecodeIndexes.of(ir);
        final java.util.BitSet added = pascal.taie.frontend.java.ir.BytecodeIndexes.addedCasts(ir);
        final List<String> statements = new ArrayList<>(ir.getStmts().size());
        for (final Stmt stmt : ir.getStmts()) {
            statements.add(text(stmt, fields, indexes, added) + "\n");
        }
        final List<String> handlers = new ArrayList<>();
        for (final ExceptionEntry handler : ir.getExceptionEntries()) {
            handlers.add("H " + handler.start().getIndex() + " "
                    + handler.end().getIndex() + " " + handler.handler().getIndex() + " "
                    + handler.catchType().getName() + "\n");
        }
        return new Code(head, statements, handlers);
    }

    /** The place is {@code statement@bytecode index}, or the statement alone if no instruction stands for it. */
    private static String text(
            final Stmt stmt, final ToIntFunction<JField> fields, final int[] indexes, final java.util.BitSet added) {
        final int index = stmt.getIndex() < indexes.length ? indexes[stmt.getIndex()] : -1;
        final String at = " " + stmt.getIndex() + (index < 0 ? "" : "@" + index) + " " + stmt.getLineNumber() + " ";
        return switch (stmt) {
            case StoreField store -> "S" + at + field(store.getFieldAccess(), fields) + " " + index(store.getRValue());
            case LoadField load -> "L" + at + field(load.getFieldAccess(), fields) + " " + index(load.getLValue());
            case StoreArray store ->
                "A" + at + array(store.getArrayAccess()) + " " + index(store.getRValue()) + " "
                        + index(store.getArrayAccess().getIndex());
            case LoadArray load ->
                "B" + at + array(load.getArrayAccess()) + " " + index(load.getLValue()) + " "
                        + index(load.getArrayAccess().getIndex()) + " "
                        + load.getLValue().getType().getName();
            case New made ->
                "N" + at + index(made.getLValue()) + " "
                        + made.getRValue().getType().getName() + lengths(made.getRValue());
            case Throw thrown -> "T" + at + index(thrown.getExceptionRef());
            case Catch caught -> "C" + at + index(caught.getExceptionRef());
            case AssignLiteral literal
            when literal.getRValue() instanceof ClassLiteral type ->
                "Y" + at + index(literal.getLValue()) + " "
                        + type.getTypeValue().getName();
            case Copy copy -> "=" + at + index(copy.getLValue()) + " " + index(copy.getRValue());
            case Cast cast -> cast(cast, at) + (added.get(cast.getIndex()) ? " added" : "");
            case Return result -> "R" + at + (result.getValue() == null ? -1 : index(result.getValue()));
            case pascal.taie.ir.stmt.If test ->
                "F" + at + index(test.getCondition().getOperand1()) + " "
                        + test.getCondition().getOperator() + " "
                        + index(test.getCondition().getOperand2()) + " "
                        + test.getTarget().getIndex();
            case pascal.taie.ir.stmt.SwitchStmt cases -> {
                final StringBuilder text = new StringBuilder("W" + at + index(cases.getVar()) + " "
                        + cases.getDefaultTarget().getIndex());
                cases.getCaseTargets()
                        .forEach(one -> text.append(' ')
                                .append(one.first())
                                .append('>')
                                .append(one.second().getIndex()));
                yield text.toString();
            }
            case Invoke call ->
                "I" + at
                        + (call.getLValue() == null ? -1 : index(call.getLValue())) + " "
                        + (call.getInvokeExp() instanceof InvokeInstanceExp on ? index(on.getBase()) : -1) + " "
                        + indexes(call.getInvokeExp().getArgs()) + " "
                        + (call.isDynamic()
                                ? "dynamic " + RawPlaces.dynamic((pascal.taie.ir.exp.InvokeDynamic) call.getInvokeExp())
                                : call.getMethodRef().getDeclaringClass().getName() + "#"
                                        + call.getMethodRef().getName() + " " + descriptor(call.getMethodRef()) + " "
                                        + (call.isStatic() ? "static" : call.isSpecial() ? "special" : "dispatch"));
            case AssignLiteral literal -> "V" + at + index(literal.getLValue()) + " " + literal(literal);
            case pascal.taie.ir.stmt.InstanceOf test ->
                "Q" + at + index(test.getLValue()) + " "
                        + index(test.getRValue().getValue()) + " "
                        + test.getRValue().getCheckedType().getName();
            case pascal.taie.ir.stmt.Monitor lock ->
                "E" + at + index(lock.getObjectRef()) + (lock.isEnter() ? " enter" : " exit");
            case pascal.taie.ir.stmt.Goto jump -> "G" + at + jump.getTarget().getIndex();
            case pascal.taie.ir.stmt.Binary two ->
                "O" + at + index(two.getLValue()) + " " + index(two.getRValue().getOperand1()) + " "
                        + two.getRValue().getOperator() + " "
                        + index(two.getRValue().getOperand2());
            case pascal.taie.ir.stmt.Unary one ->
                "O" + at + index(one.getLValue()) + " " + index(one.getRValue().getOperand())
                        + (one.getRValue() instanceof pascal.taie.ir.exp.ArrayLengthExp ? " length" : " -");
            case pascal.taie.ir.stmt.Nop _ -> "P" + at.stripTrailing();
            default ->
                throw new IllegalStateException(
                        "a statement of no known kind: " + stmt.getClass().getName() + " " + stmt);
        };
    }

    /** The variables of an array's lengths, the outermost first; nothing for an object that is no array. */
    private static String lengths(final pascal.taie.ir.exp.NewExp made) {
        return switch (made) {
            case pascal.taie.ir.exp.NewArray array -> " " + indexes(List.of(array.getLength()));
            case pascal.taie.ir.exp.NewMultiArray array -> " " + indexes(array.getLengths());
            default -> "";
        };
    }

    /** A constant without a blank in it, so that a line still splits at blanks. */
    private static String literal(final AssignLiteral literal) {
        return switch (literal.getRValue()) {
            case pascal.taie.ir.exp.StringLiteral string -> quoted(string.getString());
            case pascal.taie.ir.exp.Literal other -> other.toString().replaceAll("\\s", "\\\\_");
        };
    }

    /** A string constant in quotes, without a blank or a line end: a backslash and one sign stand for each of them, so nothing is lost. */
    static String quoted(final String text) {
        return "\"" + ContextText.escape(text).replace(" ", "\\_").replace("\u0000", "\\0") + "\"";
    }

    /** The variables that hold numbers, each with the letter of its type. */
    private static String numbers(final IR ir) {
        final StringBuilder text = new StringBuilder("[");
        for (final Var variable : ir.getVars()) {
            if (variable.getType() instanceof pascal.taie.language.type.PrimitiveType) {
                text.append(text.length() == 1 ? "" : ",")
                        .append(index(variable))
                        .append(CallGraphDump.descriptor(variable.getType()));
            }
        }
        return text.append(']').toString();
    }

    static String descriptor(final pascal.taie.ir.proginfo.MethodRef ref) {
        final StringBuilder text = new StringBuilder("(");
        ref.getParameterTypes().forEach(type -> text.append(CallGraphDump.descriptor(type)));
        return text.append(')')
                .append(CallGraphDump.descriptor(ref.getReturnType()))
                .toString();
    }

    private static String cast(final Cast cast, final String at) {
        final CastExp exp = cast.getRValue();
        return "K" + at + index(cast.getLValue()) + " " + index(exp.getValue()) + " "
                + exp.getCastType().getName();
    }

    private static String field(final FieldAccess access, final ToIntFunction<JField> fields) {
        final JField field = access.getFieldRef().resolveNullable();
        return (field == null ? "?" + access.getFieldRef() : Integer.toString(fields.applyAsInt(field))) + " "
                + (access instanceof InstanceFieldAccess on ? index(on.getBase()) : -1);
    }

    private static int array(final ArrayAccess access) {
        return index(access.getBase());
    }

    private static int index(final Var variable) {
        return variable.getIndex();
    }

    /** As SolvedExport#siteText (private there; one method when this becomes product code). */
    static String siteText(final Invoke site, final ObjectMethodsSites records) {
        final Invoke origin = inIr(site) ? null : records.origin(site);
        return origin == null
                ? place(site.getContainer(), site)
                : "objectmethods " + place(origin.getContainer(), origin) + "." + records.place(site);
    }

    /**
     * A statement of a method as the code facts write it: its number, and after an @ the bytecode index it was made of, if any. A statement the solver or a plugin added has the number -1 and, if it
     * stands for a call of the body, the bytecode index of that call.
     */
    static String place(final @Nullable JMethod method, final Stmt stmt) {
        final int number = stmt.getIndex();
        if (number < 0) {
            return number + (stmt.getBytecodeIndex() < 0 ? "" : "@" + stmt.getBytecodeIndex());
        }
        final int[] indexes = method == null ? new int[0] : pascal.taie.frontend.java.ir.BytecodeIndexes.of(method);
        return number + (number >= indexes.length || indexes[number] < 0 ? "" : "@" + indexes[number]);
    }

    static boolean inIr(final Invoke invoke) {
        if (invoke.getContainer().isAbstract()) {
            return false;
        }
        final IR ir = invoke.getContainer().getIR();
        final int index = invoke.getIndex();
        return index >= 0 && index < ir.getStmts().size() && invoke.equals(ir.getStmt(index));
    }

    private static String indexes(final List<Var> variables) {
        final StringBuilder text = new StringBuilder("[");
        variables.forEach(variable -> text.append(text.length() == 1 ? "" : ",").append(variable.getIndex()));
        return text.append(']').toString();
    }

    static boolean isFilled(final Pointer pointer) {
        final PointsToSet set = pointer.getPointsToSet();
        return set != null && !set.isEmpty();
    }

    /**
     * Private, protected and static: no flags of a class file's own class (JVMS 4.1). They stand in the InnerClasses attribute, and the solver has them for some nested classes and not for
     * others.
     */
    private static final int NESTED = 0x2 | 0x4 | 0x8;

    /**
     * The access flags as the number the class file has. The solver keeps every flag of a method and of a field; of a class it drops ACC_SUPER (0x20), which every class file has and
     * no JVM since 8 reads.
     */
    private static int flags(final java.util.Collection<pascal.taie.language.classes.Modifier> modifiers) {
        int flags = 0;
        for (final pascal.taie.language.classes.Modifier modifier : modifiers) {
            flags |= switch (modifier) {
                case PUBLIC -> 0x1;
                case PRIVATE -> 0x2;
                case PROTECTED -> 0x4;
                case STATIC -> 0x8;
                case FINAL -> 0x10;
                case SYNCHRONIZED -> 0x20;
                case VOLATILE, BRIDGE -> 0x40;
                case TRANSIENT, VARARGS -> 0x80;
                case NATIVE -> 0x100;
                case INTERFACE -> 0x200;
                case ABSTRACT -> 0x400;
                case STRICTFP -> 0x800;
                case SYNTHETIC -> 0x1000;
                case ANNOTATION -> 0x2000;
                case ENUM -> 0x4000;
                case MANDATED -> 0x8000;
            };
        }
        return flags;
    }

    static String key(final JField field) {
        return field.getDeclaringClass().getName().replace('.', '/') + "#" + field.getName() + ":"
                + CallGraphDump.descriptor(field.getType()) + (field.isStatic() ? " static" : "")
                + (field.isFinal() ? " final" : "");
    }

    /**
     * The bytes of a text. Half of a surrogate pair alone, as tables in string constants have it, has no bytes in UTF-8 and would become a question mark: it is written as a
     * backslash, u and four hex digits. No other text looks so: a backslash of a constant is written twice.
     */
    static byte[] utf8(final String text) {
        StringBuilder other = null;
        int at = 0;
        while (at < text.length()) {
            final char sign = text.charAt(at);
            final boolean isPair = Character.isHighSurrogate(sign)
                    && at + 1 < text.length()
                    && Character.isLowSurrogate(text.charAt(at + 1));
            final int length = isPair ? 2 : 1;
            if (Character.isSurrogate(sign) && !isPair) {
                other = other == null ? new StringBuilder(text.length() + 16).append(text, 0, at) : other;
                other.append(String.format(Locale.ROOT, "\\u%04x", (int) sign));
            } else if (other != null) {
                other.append(text, at, at + length);
            }
            at += length;
        }
        return (other == null ? text : other.toString()).getBytes(StandardCharsets.UTF_8);
    }

    static void lines(final Path directory, final String name, final List<String> lines) throws IOException {
        try (OutputStream out = new GZIPOutputStream(
                new BufferedOutputStream(Files.newOutputStream(directory.resolve(name + ".txt.gz"))))) {
            out.write(head(name).getBytes(StandardCharsets.UTF_8));
            for (final String line : lines) {
                out.write(utf8(line));
                out.write('\n');
            }
            out.write((END + lines.size() + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    /** The distinct sets, each written at its first use: size, then the differences of the sorted object ids. */
    static final class Sets {
        private final Sink out;
        private final int[] objects;
        private final IdentityHashMap<PointsToSet, Integer> shared = new IdentityHashMap<>();
        private final Map<Content, Integer> ids = new HashMap<>();
        private long elements;

        private record Content(long high, long low) {}

        Sets(final Sink out, final int[] objects) {
            this.out = out;
            this.objects = objects;
        }

        /** What a variable holds by context, in numbers that do not depend on the order of the solve. */
        static HelperOrder.Held<PointsToSet> held(
                final Var variable, final CSManager manager, final Map<Context, Integer> contexts) {
            final Map<Integer, PointsToSet> filled = new TreeMap<>(HelperOrder::byText);
            for (final CSVar element : manager.getCSVarsOf(variable)) {
                if (isFilled(element)) {
                    filled.put(contexts.get(element.getContext()), element.getPointsToSet());
                }
            }
            return new HelperOrder.Held<>(
                    variable.getType().toString(),
                    filled.keySet().stream().mapToInt(Integer::intValue).toArray(),
                    filled.values().toArray(PointsToSet[]::new));
        }

        private int[] sorted(final PointsToSet set) {
            final int[] sorted = new int[set.size()];
            int used = 0;
            for (final CSObj object : set) {
                sorted[used++] = this.objects[object.getIndex()];
            }
            Arrays.sort(sorted);
            return sorted;
        }

        int id(final Pointer pointer) throws IOException {
            final PointsToSet set = Objects.requireNonNull(pointer.getPointsToSet());
            final Integer known = this.shared.get(set);
            if (known != null) {
                return known;
            }
            final int[] sorted = this.sorted(set);
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream(sorted.length * 2 + 4);
            Sink.varint(bytes, sorted.length);
            int before = 0;
            for (final int object : sorted) {
                Sink.varint(bytes, (long) object - before);
                before = object;
            }
            final byte[] content = bytes.toByteArray();
            final byte[] digest = digest(content);
            final Content name = new Content(word(digest, 0), word(digest, 8));
            Integer id = this.ids.get(name);
            if (id == null) {
                id = this.ids.size();
                this.ids.put(name, id);
                this.out.bytes(content);
                this.elements += sorted.length;
            }
            this.shared.put(set, id);
            return id;
        }

        static byte[] digest(final byte[] content) {
            try {
                return MessageDigest.getInstance("SHA-256").digest(content);
            } catch (final NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        private static long word(final byte[] bytes, final int from) {
            long word = 0;
            for (int at = from; at < from + 8; at++) {
                word = (word << 8) | (bytes[at] & 0xFF);
            }
            return word;
        }
    }

    /** A gzip file of varints and texts. */
    static final class Sink implements AutoCloseable {
        private final OutputStream out;
        private long written;
        private boolean isWhole;

        Sink(final Path directory, final String name) throws IOException {
            this.out = new PackedBlocks(
                    new BufferedOutputStream(Files.newOutputStream(directory.resolve(name + ".bin.gz"))));
            this.out.write(head(name).getBytes(StandardCharsets.UTF_8));
        }

        void varint(final long value) throws IOException {
            this.written += value < 0 ? 0 : Math.max(1, (70 - Long.numberOfLeadingZeros(value)) / 7);
            varint(this.out, value);
        }

        static void varint(final OutputStream out, final long value) throws IOException {
            if (value < 0) {
                throw new IllegalArgumentException("negative: " + value);
            }
            long rest = value;
            while ((rest & ~0x7FL) != 0) {
                out.write((int) ((rest & 0x7F) | 0x80));
                rest >>>= 7;
            }
            out.write((int) rest);
        }

        void text(final String value) throws IOException {
            final byte[] bytes = utf8(value);
            this.varint(bytes.length);
            this.bytes(bytes);
        }

        void bytes(final byte[] bytes) throws IOException {
            this.written += bytes.length;
            this.out.write(bytes);
        }

        /** The last thing written: a file whose writing ended with an error has no last line. */
        void end() throws IOException {
            this.out.write((END + this.written + "\n").getBytes(StandardCharsets.UTF_8));
            this.isWhole = true;
        }

        @Override
        public void close() throws IOException {
            this.out.close();
            if (!this.isWhole) {
                RunLog.error("RAW2 a file without its last line: its writing did not end");
            }
        }
    }
}
