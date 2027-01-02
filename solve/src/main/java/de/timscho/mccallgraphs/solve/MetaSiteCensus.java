package de.timscho.mccallgraphs.solve;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import pascal.taie.analysis.pta.core.cs.element.ArrayIndex;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.reflection.LazyMembers;
import pascal.taie.analysis.pta.plugin.util.CSObjs;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.ClassLiteral;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.StringLiteral;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.AssignLiteral;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadArray;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.ClassMember;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;

/**
 * Measurement of where the reflection meta objects of class members come from: for every reached call of a {@code
 * java.lang.Class} method that returns a {@code Field}, {@code Method} or {@code Constructor} or an array of them (the
 * calls Tai-e's reflection model answers), the meta objects it produced, the receiver's points-to set and where the
 * receiver's value comes from in the caller's code. Part of {@link PointerCensusPlugin}'s finish; it only reads.
 *
 * <p>A member meta object (a {@code Field}, {@code Method} or {@code Constructor} meta object, or an unknown one) is one
 * object per member, shared by every call that returns that member, so a call "produced" the meta objects it returns:
 * those in the points-to set of its result variable (every context), and for an array call the elements of the call's
 * own member array (one per call). A meta object produced by exactly one call counts as exclusive to it. Meta objects of
 * {@code java.lang.Class} are the class constants and not counted here.
 *
 * <p>With Tai-e's lazy members (option {@code reflection-members-lazy}) a call site puts one placeholder object per call
 * context in place of the member objects of its later receiver classes. A placeholder counts as one meta object of the
 * site; the columns {@code placeholders} and {@code placeholder_members} give how many of the site's meta objects are
 * placeholders and how many members they stand for together, and {@code member_classes} counts the declaring classes of
 * the concrete members and of the placeholders' members alike.
 *
 * <p>The receiver's source is the set of statements that define the receiver variable in the caller: {@code ldc} (a
 * class constant), {@code forName-const} or {@code forName-flow} ({@code Class.forName} of a string constant or of
 * another value), {@code getClass}, {@code call:<owner>.<name>} (another call), {@code field:<name>}, {@code array},
 * {@code copy}, {@code cast}, {@code param} and {@code this}; several are joined with {@code +}.
 */
final class MetaSiteCensus {

    /** The file of the census, written beside {@link PointerCensusPlugin#FINAL}. */
    static final String FILE = "census-meta-sites.tsv";

    /** The receiver class counts at which the share of the meta objects from larger receivers is reported. */
    static final int[] THRESHOLDS = {10, 100, 1000, 10000};

    /** The columns of a site's row. */
    static final String HEADER =
            "site\tapi\tsource\tcontexts\treceiver_objects\treceiver_classes\tmeta\tmeta_exclusive\tmember_classes"
                    + "\tplaceholders\tplaceholder_members";

    private static final String CLASS = "java.lang.Class";
    private static final Set<String> MEMBER_TYPES = Set.of(
            "java.lang.reflect.Field",
            "java.lang.reflect.Method",
            "java.lang.reflect.Constructor",
            "java.lang.reflect.Field[]",
            "java.lang.reflect.Method[]",
            "java.lang.reflect.Constructor[]");

    private final List<Obj> metaObjects;
    private final int metaArrays;
    private final List<Site> sites;

    private MetaSiteCensus(final List<Obj> metaObjects, final int metaArrays, final List<Site> sites) {
        this.metaObjects = metaObjects;
        this.metaArrays = metaArrays;
        this.sites = sites;
    }

    /** One reached call that a reflection model answers with member meta objects. */
    record Site(
            String key,
            String api,
            String source,
            int contexts,
            int receiverObjects,
            int receiverClasses,
            BitSet produced,
            int memberClasses,
            int placeholders,
            int placeholderMembers) {}

    /** Counts the census from the solver's final state. */
    static MetaSiteCensus of(final Solver solver) {
        final CSManager manager = solver.getCSManager();
        final Map<Obj, Integer> index = new HashMap<>();
        final List<Obj> metaObjects = new ArrayList<>();
        int metaArrays = 0;
        for (final CSObj object : manager.getObjects()) {
            final Obj obj = object.getObject();
            final PointerCensusPlugin.Category category = PointerCensusPlugin.Category.of(obj);
            if (category == PointerCensusPlugin.Category.META_ARRAY) {
                metaArrays++;
            } else if (isMember(category) && index.putIfAbsent(obj, metaObjects.size()) == null) {
                metaObjects.add(obj);
            }
        }
        final Map<Invoke, BitSet> elements = new HashMap<>();
        for (final ArrayIndex pointer : manager.getArrayIndexes()) {
            final Obj array = pointer.getArray().getObject();
            if (PointerCensusPlugin.Category.of(array) == PointerCensusPlugin.Category.META_ARRAY
                    && array.getAllocation() instanceof Invoke invoke) {
                addMembers(pointer.getPointsToSet(), index, elements.computeIfAbsent(invoke, k -> new BitSet()));
            }
        }
        final List<Site> sites = new ArrayList<>();
        solver.getCallGraph()
                .reachableMethods()
                .map(CSMethod::getMethod)
                .distinct()
                .forEach(method -> method.getIR()
                        .invokes(false)
                        .filter(MetaSiteCensus::isMemberCall)
                        .forEach(invoke -> sites.add(site(manager, invoke, index, elements, metaObjects))));
        sites.sort(Comparator.comparingInt((Site site) -> site.produced().cardinality())
                .reversed()
                .thenComparing(Site::key));
        return new MetaSiteCensus(metaObjects, metaArrays, sites);
    }

    private static boolean isMember(final PointerCensusPlugin.Category category) {
        return category.isMeta()
                && category != PointerCensusPlugin.Category.META_ARRAY
                && category != PointerCensusPlugin.Category.META_CLASS;
    }

    /** Whether the call is a {@code java.lang.Class} instance method that returns members or an array of them. */
    static boolean isMemberCall(final Invoke invoke) {
        final MethodRef ref = invoke.getMethodRef();
        return !invoke.isStatic()
                && CLASS.equals(ref.getDeclaringClass().getName())
                && MEMBER_TYPES.contains(ref.getReturnType().getName());
    }

    private static Site site(
            final CSManager manager,
            final Invoke invoke,
            final Map<Obj, Integer> index,
            final Map<Invoke, BitSet> elements,
            final List<Obj> metaObjects) {
        final BitSet produced = new BitSet();
        final BitSet array = elements.get(invoke);
        if (array != null) {
            produced.or(array);
        }
        final Var result = invoke.getResult();
        if (result != null) {
            for (final CSVar pointer : manager.getCSVarsOf(result)) {
                addMembers(pointer.getPointsToSet(), index, produced);
            }
        }
        final Var base = ((InvokeInstanceExp) invoke.getInvokeExp()).getBase();
        final BitSet receivers = new BitSet();
        final Set<JClass> classes = new HashSet<>();
        int contexts = 0;
        for (final CSVar pointer : manager.getCSVarsOf(base)) {
            contexts++;
            final PointsToSet pts = pointer.getPointsToSet();
            if (pts == null) {
                continue;
            }
            for (final CSObj object : pts) {
                if (!receivers.get(object.getIndex())) {
                    receivers.set(object.getIndex());
                    final JClass clazz = CSObjs.toClass(object);
                    if (clazz != null) {
                        classes.add(clazz);
                    }
                }
            }
        }
        final Members members = members(produced, metaObjects);
        final JMethod container = invoke.getContainer();
        return new Site(
                CallGraphDump.key(container) + "@L" + invoke.getLineNumber() + "#" + invoke.getIndex(),
                invoke.getMethodRef().getName(),
                source(container.getIR(), base),
                contexts,
                receivers.cardinality(),
                classes.size(),
                produced,
                members.classes(),
                members.placeholders(),
                members.placeholderMembers());
    }

    /** The declaring classes of some meta objects' members, and how many placeholders and placeholder members. */
    private record Members(int classes, int placeholders, int placeholderMembers) {}

    /** Counts the members of the produced meta objects, a placeholder standing for each of its members. */
    private static Members members(final BitSet produced, final List<Obj> metaObjects) {
        final Set<JClass> classes = new HashSet<>();
        int placeholders = 0;
        int placeholderMembers = 0;
        for (int bit = produced.nextSetBit(0); bit >= 0; bit = produced.nextSetBit(bit + 1)) {
            final Obj meta = metaObjects.get(bit);
            if (LazyMembers.isPlaceholder(meta)) {
                final List<ClassMember> members = LazyMembers.members(meta);
                placeholders++;
                placeholderMembers += members.size();
                for (final ClassMember member : members) {
                    classes.add(member.getDeclaringClass());
                }
            } else if (meta.getAllocation() instanceof ClassMember member) {
                classes.add(member.getDeclaringClass());
            }
        }
        return new Members(classes.size(), placeholders, placeholderMembers);
    }

    private static void addMembers(final PointsToSet pts, final Map<Obj, Integer> index, final BitSet target) {
        if (pts == null) {
            return;
        }
        for (final CSObj object : pts) {
            final Integer bit = index.get(object.getObject());
            if (bit != null) {
                target.set(bit);
            }
        }
    }

    /** The sources of the variable's value in the method: the labels of its definitions, sorted, joined by +. */
    static String source(final IR ir, final Var var) {
        final Set<String> labels = new TreeSet<>();
        if (var.equals(ir.getThis())) {
            labels.add("this");
        }
        if (ir.getParams().contains(var)) {
            labels.add("param");
        }
        for (final Stmt stmt : ir.getStmts()) {
            if (stmt.getDef().filter(var::equals).isPresent()) {
                labels.add(label(ir, stmt));
            }
        }
        return labels.isEmpty() ? "none" : String.join("+", labels);
    }

    private static String label(final IR ir, final Stmt stmt) {
        if (stmt instanceof AssignLiteral literal) {
            return literal.getRValue() instanceof ClassLiteral ? "ldc" : "literal";
        }
        if (stmt instanceof Invoke invoke) {
            return callLabel(ir, invoke);
        }
        if (stmt instanceof LoadField load) {
            return "field:" + load.getFieldRef().getName();
        }
        if (stmt instanceof LoadArray) {
            return "array";
        }
        if (stmt instanceof Copy) {
            return "copy";
        }
        if (stmt instanceof Cast) {
            return "cast";
        }
        return stmt.getClass().getSimpleName();
    }

    /** The label of a call that defines the variable: Class.forName by its argument, getClass, or any other call. */
    private static String callLabel(final IR ir, final Invoke invoke) {
        final MethodRef ref = invoke.getMethodRef();
        final String owner = ref.getDeclaringClass().getName();
        if (CLASS.equals(owner) && "forName".equals(ref.getName())) {
            final Var name = invoke.getInvokeExp().getArg(0);
            return isStringConstant(ir, name) ? "forName-const" : "forName-flow";
        }
        if ("getClass".equals(ref.getName()) && ref.getParameterTypes().isEmpty()) {
            return "getClass";
        }
        return "call:" + owner + "." + ref.getName();
    }

    /** Whether every definition of the variable in the method assigns a string constant. */
    private static boolean isStringConstant(final IR ir, final Var var) {
        boolean defined = false;
        for (final Stmt stmt : ir.getStmts()) {
            if (stmt.getDef().filter(var::equals).isPresent()) {
                if (!(stmt instanceof AssignLiteral literal && literal.getRValue() instanceof StringLiteral)) {
                    return false;
                }
                defined = true;
            }
        }
        return defined;
    }

    /** The sites, most meta objects first. */
    List<Site> sites() {
        return this.sites;
    }

    /**
     * The number of each site's meta objects that no other site produced, in the order of {@link #sites()}; and in the
     * last slot the number of meta objects that several sites produced.
     */
    int[] exclusives() {
        final int[] producers = new int[this.metaObjects.size()];
        for (final Site site : this.sites) {
            site.produced().stream().forEach(bit -> producers[bit]++);
        }
        final int[] exclusives = new int[this.sites.size() + 1];
        for (int i = 0; i < this.sites.size(); i++) {
            final int[] own = {0};
            this.sites.get(i).produced().stream().forEach(bit -> {
                if (producers[bit] == 1) {
                    own[0]++;
                }
            });
            exclusives[i] = own[0];
        }
        for (final int count : producers) {
            if (count > 1) {
                exclusives[this.sites.size()]++;
            }
        }
        return exclusives;
    }

    /** The summary lines: totals, the meta objects by API, and the share from the sites of large receivers. */
    List<String> summary(final int[] exclusives) {
        final int total = this.metaObjects.size();
        final BitSet attributed = new BitSet();
        final Map<String, BitSet> byApi = new TreeMap<>();
        final Map<String, Integer> sitesByApi = new TreeMap<>();
        for (final Site site : this.sites) {
            attributed.or(site.produced());
            byApi.computeIfAbsent(site.api(), k -> new BitSet()).or(site.produced());
            sitesByApi.merge(site.api(), 1, Integer::sum);
        }
        final List<String> lines = new ArrayList<>();
        lines.add("total\tmeta_members=" + total + "\tmeta_arrays=" + this.metaArrays + "\tsites=" + this.sites.size()
                + "\tattributed=" + attributed.cardinality() + "\tunattributed=" + (total - attributed.cardinality()));
        byApi.forEach((api, bits) -> lines.add("api\t" + api + "\tsites=" + sitesByApi.get(api) + "\tmeta="
                + bits.cardinality() + "\tshare=" + share(bits.cardinality(), total)));
        for (final int threshold : THRESHOLDS) {
            final BitSet large = new BitSet();
            int count = 0;
            for (final Site site : this.sites) {
                if (site.receiverClasses() >= threshold) {
                    large.or(site.produced());
                    count++;
                }
            }
            lines.add("receiver_classes>=" + threshold + "\tsites=" + count + "\tmeta=" + large.cardinality()
                    + "\tshare=" + share(large.cardinality(), total));
        }
        lines.add("shared\tmeta_from_several_sites=" + exclusives[this.sites.size()]);
        int placeholders = 0;
        long placeholderMembers = 0;
        for (final Obj meta : this.metaObjects) {
            if (LazyMembers.isPlaceholder(meta)) {
                placeholders++;
                placeholderMembers += LazyMembers.members(meta).size();
            }
        }
        lines.add("lazy\tplaceholders=" + placeholders + "\tplaceholder_members=" + placeholderMembers);
        return lines;
    }

    private static String share(final int part, final int total) {
        return total == 0 ? "0.0" : String.format(Locale.ROOT, "%.1f", 100.0 * part / total);
    }

    /** The row of a site in the file and the log, in the columns of {@link #HEADER}. */
    static String row(final Site site, final int exclusive) {
        return site.key().replace('\t', ' ')
                + '\t'
                + site.api()
                + '\t'
                + site.source()
                + '\t'
                + site.contexts()
                + '\t'
                + site.receiverObjects()
                + '\t'
                + site.receiverClasses()
                + '\t'
                + site.produced().cardinality()
                + '\t'
                + exclusive
                + '\t'
                + site.memberClasses()
                + '\t'
                + site.placeholders()
                + '\t'
                + site.placeholderMembers();
    }

    /** Writes the summary and every site's row to {@link #FILE} in the directory. */
    void write(final Path directory, final int[] exclusives) throws IOException {
        Files.createDirectories(directory);
        try (BufferedWriter out = Files.newBufferedWriter(directory.resolve(FILE), StandardCharsets.UTF_8)) {
            for (final String line : this.summary(exclusives)) {
                out.write("# " + line + "\n");
            }
            out.write(HEADER + "\n");
            for (int i = 0; i < this.sites.size(); i++) {
                out.write(row(this.sites.get(i), exclusives[i]) + "\n");
            }
        }
    }
}
