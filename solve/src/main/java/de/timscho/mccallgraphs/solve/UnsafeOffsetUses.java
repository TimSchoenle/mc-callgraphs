package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * The pin of premise field-offsets-have-a-field in a program's class files: every field offset that code outside the JDK obtains
 * from {@code sun.misc.Unsafe} or {@code jdk.internal.misc.Unsafe} is of a field that has a {@code Field} object. The
 * option {@code unsafe-sun-misc-offsets} of {@link VarHandlePlugin} rests on it, and its record clause rests on this pin
 * alone: {@code sun.misc.Unsafe} refuses the offsets of record fields, {@code jdk.internal.misc.Unsafe} does not.
 *
 * <p>Every reference to a member of either class whose name starts with {@code objectFieldOffset},
 * {@code staticFieldOffset} or {@code staticFieldBase} is a site: a call, a method handle constant (also as a bootstrap
 * method or its argument), and every string constant that starts with such a name (a lookup by name). A call of
 * {@code sun.misc.Unsafe} whose only parameter is a {@code Field} is the form the premise names and is accepted. Every
 * other site, every site of {@code jdk.internal.misc.Unsafe} included, is on the list {@link #LIST} with its jar,
 * its method and the digest of the method's code ({@link CodeDigest}), read by hand, or the run finds out itself which
 * fields it means ({@link #made}). A program with a site that is neither is refused before the analysis starts. A name built at
 * run time is not seen. A row may also name the fields its method's sites obtain offsets of ({@link #namedFields}); the
 * accepted form needs no row, but once a method's key has a row that names fields, every method of that key with a site
 * of any form must be a row with its code ({@link #namingRefusals}). For the option {@code unsafe-offset-universe},
 * which reads the fields of each offset call from the bytecode only, every offset call that names its field by no
 * constants must be in a method whose row names fields, the accepted form included ({@link #unnamedRefusals}), and the
 * fields of every row marked {@value #DERIVED} must be what the run derives from the bytecode
 * ({@link #derivedRefusals}).
 *
 * <p>Every check reads only the rows that apply to the program ({@link #applying}): those of the release's client, of the
 * JDK and of the program's library jars. A row of another jar, such as one of another release's library version or
 * client, neither names fields nor asks for rows here, and is not in the key of the program's graph ({@link
 * CallGraphKey}).
 */
final class UnsafeOffsetUses {

    /** The resource of the read sites, beside this class. A test adds its fixtures' with a resource of that name. */
    static final String LIST = "unsafe-offset-uses.tsv";

    private static final String SUN_UNSAFE = "sun/misc/Unsafe";
    private static final List<String> OWNERS = List.of(SUN_UNSAFE, "jdk/internal/misc/Unsafe");
    private static final List<String> NAMES = List.of("objectFieldOffset", "staticFieldOffset", "staticFieldBase");
    private static final String FIELD_ONLY = "(Ljava/lang/reflect/Field;)";
    private static final String CLASS_FILE = ".class";
    private static final int COLUMNS = 4;
    private static final int DIGEST_COLUMN = 2;

    /**
     * The word of the last column of a row whose method's offset sites, or the values it passes on to them, come from
     * the method's callers: every method that refers to it must be a row too, with its code.
     */
    static final String CALLERS = "callers";

    /**
     * The word of the last column of a row whose method has no offset site but whose code a row's fields rely on (a
     * helper whose result goes to such a site): like every row with the last column, every method of that key must be
     * a row with its code.
     */
    static final String PIN = "pin";

    /**
     * The word of the last column of a row whose fields are derived from the bytecode ({@link UnsafeOffsetDerivation}):
     * with option {@code unsafe-offset-universe}, a run derives them again from the analysed jars and the analysed JDK
     * and is refused when the derivation stops or differs from the list ({@link #derivedRefusals}).
     */
    static final String DERIVED = "derived";

    /**
     * A token of the optional last column: a field ({@code owner#name}), every field of a name in the analysed world
     * ({@code *#name}), every field of a class, its subclasses and its superclasses ({@code owner+#*}),
     * {@value #CALLERS}, {@value #PIN} or {@value #DERIVED}.
     */
    private static final String TOKEN =
            "(?:[^#,\\s*+]+|\\*)#[^#,\\s*+]+|[^#,\\s*+]+\\+#\\*|" + CALLERS + "|" + PIN + "|" + DERIVED;
    /** The optional last column: tokens separated by a comma. */
    private static final String FIELDS = "(?:" + TOKEN + ")(?:,(?:" + TOKEN + "))*";

    private static final String NOT_COVERED = "an offset of Unsafe is not covered: ";

    /** The token of every field of the analysed world. Only a run itself makes it ({@link #made}); no row has it. */
    static final String EVERY_FIELD = "*#*";

    /** The start of a line about a method the run settled itself ({@link #told}). */
    static final String SETTLED = "offsets read from the bytecode: ";

    private static final String CALL = "call ";

    /** The start of the text of a string that names an offset method, in {@link #scan}. */
    static final String BY_NAME = "string ";

    /** The start of the text of a site the form accepts, in {@link #scan}. */
    static final String ACCEPTED = "accepted ";

    /** The texts of the offset sites the derivation traces ({@link #derivedRefusals}). */
    private static final Set<String> TRACED = Set.of(
            ACCEPTED + "call sun/misc/Unsafe#objectFieldOffset(Ljava/lang/reflect/Field;)J",
            ACCEPTED + "call sun/misc/Unsafe#staticFieldOffset(Ljava/lang/reflect/Field;)J",
            ACCEPTED + "call sun/misc/Unsafe#staticFieldBase(Ljava/lang/reflect/Field;)Ljava/lang/Object;",
            "call jdk/internal/misc/Unsafe#objectFieldOffset(Ljava/lang/reflect/Field;)J");

    /** The start of the text of a reference to a method whose row names fields from its callers, in {@link #scan}. */
    static final String INVOKES = "invokes ";

    /**
     * The text of a watched callee that is neither static nor private nor a constructor, in {@link #scan}: a call that
     * names another owner may reach it or an override, so its callers cannot be read by its key.
     */
    static final String OVERRIDABLE = "overridable";

    /**
     * The start of the text of an offset call that does not name its field by constants, in {@link #scan}: given beside
     * the call's site, for the option {@code unsafe-offset-universe} ({@link #unnamedRefusals}). A call names its field
     * by constants when its {@code Field} argument is the result of {@code Class#getDeclaredField} or
     * {@code Class#getField} called right before it on a class constant with a string constant
     * ({@code ldc}, {@code ldc}, {@code invokevirtual}, then the call), or its {@code (Class, String)} arguments are a
     * class constant and a string constant loaded right before it; no jump target or exception handler between. A method
     * handle constant of an offset member never names its field so.
     */
    static final String UNNAMED = "unnamed ";

    private static final String CLASS = "java/lang/Class";
    private static final String CLASS_AND_NAME = "(Ljava/lang/Class;Ljava/lang/String;)";
    private static final String FIELD_LOOKUP = "(Ljava/lang/String;)Ljava/lang/reflect/Field;";

    private UnsafeOffsetUses() {}

    /**
     * A method with sites that must be read by hand: a row of the list.
     *
     * @param library the jar of the method: {@code client@<release>} for the client's ({@link HandReadTables#client}), else
     *     the jar's file name
     * @param method the method's key
     * @param digest the digest of the method's code
     */
    record Row(String library, String method, String digest) {}

    /**
     * Returns why a program is refused: each method with a site that is not accepted by its form and not on the list;
     * for the option {@code unsafe-offset-universe} also each method with an offset call that names its field by no
     * constants and has no row that names fields ({@link #unnamedRefusals}).
     *
     * @param client the client's jar, as the analysis reads it
     * @param libraries the libraries' jars, as the analysis reads them
     * @param universe whether the option {@code unsafe-offset-universe} is set
     * @return one text per refused method, empty if the program is not refused
     * @throws IOException if a jar or the list cannot be read
     */
    static List<String> refusals(final Path client, final List<Path> libraries, final boolean universe)
            throws IOException {
        return refusals(client, libraries, universe, lines());
    }

    /**
     * Returns why a program is refused under the given row lines, as {@link #refusals(Path, List, boolean)} does under
     * those of the lists.
     *
     * @param client the client's jar, as the analysis reads it
     * @param libraries the libraries' jars, as the analysis reads them
     * @param universe whether the option {@code unsafe-offset-universe} is set
     * @param all the row lines of every jar; only those that apply to the program ({@link #applying}) are read
     * @return one text per refused method, empty if the program is not refused
     * @throws IOException if a jar cannot be read
     * @throws IllegalStateException if a line is no row or a row repeats
     */
    static List<String> refusals(
            final Path client, final List<Path> libraries, final boolean universe, final List<String> all)
            throws IOException {
        rows(all);
        final List<String> lines = applying(all, libraries);
        final Set<String> naming = namingMethods(lines);
        final Set<String> callers = callerMethods(lines);
        final Map<Row, List<String>> every = scan(client, libraries, naming, callers);
        final Set<Row> rows = new LinkedHashSet<>(rows(lines));
        final Made made = made(client, libraries, lines);
        rows.addAll(made.rows());
        final List<String> refusals = new ArrayList<>(made.stops());
        refusals.addAll(refusals(unaccepted(every), union(rows, made.stopped())));
        refusals.addAll(namingRefusals(every, rows, naming));
        refusals.addAll(callerRefusals(every, rows, callers));
        if (universe) {
            final Set<String> named = new HashSet<>(namedFields(lines).keySet());
            named.addAll(made.fields().keySet());
            made.stopped().forEach(row -> named.add(row.method()));
            refusals.addAll(unnamedRefusals(every, named));
            refusals.addAll(derivedRefusals(client, libraries, lines, every));
        }
        return List.copyOf(refusals);
    }

    /**
     * Returns why the sites are refused under the rows.
     *
     * @param sites the sites of each method that must be read, as {@link #sites} gives them
     * @param rows the rows that were read
     * @return one text per method whose row is missing
     */
    static List<String> refusals(final Map<Row, List<String>> sites, final Set<Row> rows) {
        final List<String> refusals = new ArrayList<>();
        sites.forEach((row, uses) -> {
            if (!rows.contains(row)) {
                refusals.add(NOT_COVERED + LIST + " has no row of " + row.method() + " in " + row.library()
                        + " with the code " + row.digest() + ": " + String.join(", ", uses));
            }
        });
        return List.copyOf(refusals);
    }

    private static Set<Row> union(final Set<Row> first, final Set<Row> second) {
        final Set<Row> all = new LinkedHashSet<>(first);
        all.addAll(second);
        return all;
    }

    /**
     * What a run finds out itself about the methods nobody has read.
     *
     * @param rows the methods that are settled
     * @param fields the fields of each of them by its key, as tokens of the last column; empty for a method that
     *     obtains no offset
     * @param wide the keys of the methods whose offsets may be of every field
     * @param stopped the methods that refuse the run
     * @param stops why, one text each
     */
    record Made(
            Set<Row> rows, Map<String, List<String>> fields, Set<String> wide, Set<Row> stopped, List<String> stops) {}

    /**
     * Settles every method with a site that needs a row and has none ({@link UnsafeOffsetDerivation}): a site the form
     * does not accept, or an offset call that names its field by no constants. A method whose key has a row in another
     * jar of the program, or with other code, is not settled here: the row names fields for its key, so it stays
     * refused ({@link #namingRefusals}).
     *
     * <p>Where the bytecode does not tell the fields of an offset of {@code sun.misc.Unsafe}, every field counts
     * ({@value #EVERY_FIELD}): the graph gets wider, and no call is missing. That does not hold for {@code
     * jdk.internal.misc.Unsafe}, which also gives offsets of fields of records, nor for a lookup of an offset method by
     * its name. Those refuse the run.
     *
     * <p>That also holds for an offset call for which no field is found, for instance in a method that no code calls: only
     * a method that asks whether an offset method exists, and calls none, has no fields.
     *
     * @param client the client's jar, as the analysis reads it
     * @param libraries the libraries' jars, as the analysis reads them
     * @param lines the row lines that apply to the program ({@link #applying})
     * @return what was found
     * @throws IOException if a jar cannot be read
     */
    static Made made(final Path client, final List<Path> libraries, final List<String> lines) throws IOException {
        final Set<String> rowed = new HashSet<>();
        lines.forEach(line -> rowed.add(row(line).method()));
        final Map<Row, List<String>> open = new LinkedHashMap<>();
        scan(client, libraries).forEach((row, uses) -> {
            if (!rowed.contains(row.method()) && uses.stream().anyMatch(use -> !use.startsWith(ACCEPTED))) {
                open.put(row, uses);
            }
        });
        final Made made = new Made(
                new LinkedHashSet<>(),
                new LinkedHashMap<>(),
                new LinkedHashSet<>(),
                new LinkedHashSet<>(),
                new ArrayList<>());
        if (!open.isEmpty()) {
            final UnsafeOffsetDerivation derivation = new UnsafeOffsetDerivation(client, libraries);
            open.forEach((row, uses) -> settle(derivation, row, uses, made));
        }
        return made;
    }

    /**
     * The lines that say which methods a run settles itself, one each, for its log; none if every method has a row.
     *
     * @param client the client's jar, as the analysis reads it
     * @param libraries the libraries' jars, as the analysis reads them
     * @return the lines
     * @throws IOException if a list or a jar cannot be read
     */
    static List<String> told(final Path client, final List<Path> libraries) throws IOException {
        return made(client, libraries, applying(lines(), libraries)).fields().entrySet().stream()
                .map(entry -> SETTLED + entry.getKey() + ": "
                        + (entry.getValue().isEmpty() ? "no offset" : String.join(",", entry.getValue())))
                .toList();
    }

    /** {@link #made} of one method. */
    private static void settle(
            final UnsafeOffsetDerivation derivation, final Row row, final List<String> uses, final Made made) {
        final boolean isSunMisc = uses.stream()
                .allMatch(use -> use.startsWith(ACCEPTED + CALL + SUN_UNSAFE + "#")
                        || use.startsWith(UNNAMED + CALL + SUN_UNSAFE + "#"));
        List<String> fields;
        try {
            fields = List.copyOf(derivation.offsetsOf(row.method(), uses));
        } catch (final IllegalStateException stop) {
            if (!isSunMisc) {
                made.stopped().add(row);
                made.stops()
                        .add(NOT_COVERED + LIST + " has no row of " + row.method() + " in " + row.library()
                                + ", and the bytecode does not tell its fields: " + stop.getMessage());
                return;
            }
            made.wide().add(row.method());
            fields = List.of(EVERY_FIELD);
        }
        made.rows().add(row);
        made.fields().put(row.method(), fields);
    }

    /**
     * The row lines that apply to a program ({@link HandReadTables#applying}): those of the release's client, of the JDK
     * and of its library jars. Every check of this class reads only these, so a row of a jar the program lacks changes
     * neither the run nor the key of its graph ({@link CallGraphKey}). That is sound because the analysis takes fields only from these
     * rows ({@link #namedFields}): a key that only rows of other jars name fields of, or mark {@value #CALLERS},
     * {@value #PIN} or {@value #DERIVED}, has no fields in this program, so the checks that guard such fields have
     * nothing to guard there. The check that a method the derivation pins has a row asks for a row of the program's
     * own jars, which is stricter than a row of any jar.
     *
     * @param lines the row lines of every jar
     * @param libraries the libraries of the analysed program
     * @return the row lines that apply
     */
    static List<String> applying(final List<String> lines, final Collection<Path> libraries) {
        return HandReadTables.applying(
                HandReadTables.Table.UNSAFE_OFFSET_USES,
                lines,
                HandReadTables.jarNames(HandReadTables.release(), libraries));
    }

    /**
     * Returns why the rows whose fields are derived from the bytecode ({@value #DERIVED}) are refused: the run derives
     * them again ({@link UnsafeOffsetDerivation}) from every such row whose method is in the jars, a root, and refuses
     * when the derivation stops, when a root has an offset site the derivation does not trace (the
     * analysis takes the row's fields at every offset call of the method), when a root's fields differ from the list,
     * when the methods that take their callers differ from the rows with {@value #CALLERS} in the jars, when a helper
     * or privileged action the fields rely on has no row with the last column or a row with {@value #PIN} in the jars
     * is none of them, and when a method the derivation pins has no row. The rows stay the reviewed record; the run
     * checks that each is what the bytecode gives.
     *
     * @param client the client's jar, as the analysis reads it
     * @param libraries the libraries' jars, as the analysis reads them
     * @param lines the row lines that apply to the program ({@link #applying})
     * @param every the sites of each method as {@link #scan} gives them with the keys of {@link #namingMethods} watched
     * @return one text per difference, empty if the derived rows are what the bytecode gives
     * @throws IOException if a jar cannot be read
     */
    static List<String> derivedRefusals(
            final Path client, final List<Path> libraries, final List<String> lines, final Map<Row, List<String>> every)
            throws IOException {
        final Set<String> present = new HashSet<>();
        every.keySet().forEach(row -> present.add(row.method()));
        final Set<String> roots = new LinkedHashSet<>(keysWith(lines, DERIVED));
        roots.retainAll(present);
        final Set<String> listedCallers = new LinkedHashSet<>(callerMethods(lines));
        listedCallers.retainAll(present);
        final Set<String> listedPins = new LinkedHashSet<>(keysWith(lines, PIN));
        listedPins.retainAll(present);
        if (roots.isEmpty() && listedCallers.isEmpty() && listedPins.isEmpty()) {
            return List.of();
        }
        final String derived = NOT_COVERED + LIST + " derives fields from the bytecode, but ";
        final UnsafeOffsetDerivation.Derivation derivation;
        try {
            derivation = new UnsafeOffsetDerivation(client, libraries).derive(roots);
        } catch (final IllegalStateException stop) {
            return List.of(derived + "the derivation of " + roots + " stops: " + stop.getMessage());
        }
        final List<String> refusals = new ArrayList<>();
        every.forEach((row, uses) -> {
            if (roots.contains(row.method())) {
                uses.stream()
                        .filter(use -> !use.startsWith(INVOKES)
                                && !use.startsWith(UNNAMED)
                                && !use.equals(OVERRIDABLE)
                                && !TRACED.contains(use))
                        .forEach(use -> refusals.add(derived + row.method() + " in " + row.library()
                                + " has an offset site the derivation does not trace: " + use));
            }
        });
        final Map<String, List<String>> named = namedFields(lines);
        derivation.fields().forEach((root, fields) -> {
            final Set<String> listed = new TreeSet<>(named.getOrDefault(root, List.of()));
            if (!listed.equals(fields)) {
                refusals.add(derived + "the fields of " + root + " are " + listed + " there and " + fields
                        + " in the bytecode");
            }
        });
        new TreeSet<>(derivation.callers())
                .stream()
                        .filter(key -> !listedCallers.contains(key))
                        .forEach(key -> refusals.add(derived + "has no row of " + key + " with " + CALLERS
                                + ", whose callers its fields come from"));
        listedCallers.stream()
                .filter(key -> !derivation.callers().contains(key))
                .forEach(key -> refusals.add(derived + "the bytecode takes no fields from the callers of " + key
                        + ", whose row has " + CALLERS));
        final Set<String> naming = namingMethods(lines);
        new TreeSet<>(derivation.watched())
                .stream()
                        .filter(key -> !naming.contains(key))
                        .forEach(key -> refusals.add(derived + "has no row of " + key
                                + " with the last column, whose code" + " the fields rely on"));
        listedPins.stream()
                .filter(key -> !derivation.watched().contains(key))
                .forEach(key ->
                        refusals.add(derived + "the fields rely on no code of " + key + ", whose row has " + PIN));
        final Set<String> rowed = new HashSet<>();
        lines.forEach(line -> rowed.add(row(line).method()));
        new TreeSet<>(derivation.pinned())
                .stream()
                        .filter(key -> !rowed.contains(key))
                        .forEach(key ->
                                refusals.add(derived + "has no row of " + key + ", whose code the fields rely on"));
        return List.copyOf(refusals);
    }

    /** The keys of the methods with a row whose last column has a word. */
    private static Set<String> keysWith(final List<String> lines, final String word) {
        final Set<String> keys = new LinkedHashSet<>();
        for (final String line : lines) {
            row(line);
            final String[] columns = line.split("\t", -1);
            if (columns.length == COLUMNS + 1
                    && List.of(columns[COLUMNS].split(",", -1)).contains(word)) {
                keys.add(columns[1]);
            }
        }
        return keys;
    }

    /**
     * Returns why the callers of the methods whose rows name fields from their callers ({@value #CALLERS}) are refused:
     * such a row's fields hold only for the callers that were read, so every method that refers to one (a call or a
     * method handle) must be a row with its code.
     *
     * @param every the methods as {@link #scan} gives them with those methods as callees
     * @param rows the rows that were read
     * @param callers the keys of the methods whose rows name fields from their callers
     * @return one text per referring method that is no row
     */
    static List<String> callerRefusals(
            final Map<Row, List<String>> every, final Set<Row> rows, final Set<String> callers) {
        final List<String> refusals = new ArrayList<>();
        every.forEach((row, uses) -> {
            if (uses.contains(OVERRIDABLE) && callers.contains(row.method())) {
                refusals.add(NOT_COVERED + LIST + " names fields from the callers of " + row.method() + " in "
                        + row.library() + ", which is neither static nor private, so a call by another name may reach"
                        + " an override");
            }
            final List<String> refers = uses.stream()
                    .filter(use -> use.startsWith(INVOKES) && callers.contains(use.substring(INVOKES.length())))
                    .toList();
            if (!refers.isEmpty() && !rows.contains(row)) {
                refusals.add(NOT_COVERED + LIST + " names fields from the callers of a method, but has no row of the"
                        + " caller " + row.method() + " in " + row.library() + " with the code " + row.digest() + ": "
                        + String.join(", ", refers));
            }
        });
        return List.copyOf(refusals);
    }

    /** The keys of the methods with a row whose fields come from their callers ({@value #CALLERS}). */
    static Set<String> callerMethods(final List<String> lines) {
        return keysWith(lines, CALLERS);
    }

    /**
     * Returns why the offset calls that name their field by no constants ({@value #UNNAMED}) are refused for the option
     * {@code unsafe-offset-universe}: the option reads the fields of each offset call from the bytecode only, from the
     * call's constants or from the row of its method that names fields, never from the objects its argument holds, so
     * each such call must be in a method whose key names fields ({@link #namedFields}; {@link #namingRefusals} pins
     * every method of that key to its code).
     *
     * @param every the sites of each method as {@link #scan} gives them
     * @param named the keys of the methods whose rows name fields
     * @return one text per method with such a call whose key names no fields
     */
    static List<String> unnamedRefusals(final Map<Row, List<String>> every, final Set<String> named) {
        final List<String> refusals = new ArrayList<>();
        every.forEach((row, uses) -> {
            final List<String> unnamed =
                    uses.stream().filter(use -> use.startsWith(UNNAMED)).toList();
            if (!unnamed.isEmpty() && !named.contains(row.method())) {
                refusals.add(NOT_COVERED + row.method() + " in " + row.library() + " has an offset call that names its"
                        + " field by no constants, and " + LIST + " has no row of it that names fields: "
                        + String.join(", ", unnamed));
            }
        });
        return List.copyOf(refusals);
    }

    /**
     * Returns why the rows that name fields ({@link #namedFields}) are refused: the analysis takes the fields of such a
     * row by the method's key at every offset call in a method of that key, of any form, so every method of that key
     * with a site, in every jar of the program, must be a row itself, with the code that was read.
     *
     * @param every the sites of each method, the accepted ones included, as {@link #scan} gives them
     * @param rows the rows that were read
     * @param naming the keys of the methods whose rows name fields
     * @return one text per method of such a key that is no row
     */
    static List<String> namingRefusals(
            final Map<Row, List<String>> every, final Set<Row> rows, final Set<String> naming) {
        final List<String> refusals = new ArrayList<>();
        every.forEach((row, uses) -> {
            if (naming.contains(row.method()) && !rows.contains(row)) {
                refusals.add(NOT_COVERED + LIST + " names fields of " + row.method() + ", but has no row of it in "
                        + row.library() + " with the code " + row.digest() + ": " + String.join(", ", uses));
            }
        });
        return List.copyOf(refusals);
    }

    /** The keys of the methods with a row that has the last column. */
    static Set<String> namingMethods(final List<String> lines) {
        final Set<String> naming = new LinkedHashSet<>();
        for (final String line : lines) {
            row(line);
            final String[] columns = line.split("\t", -1);
            if (columns.length == COLUMNS + 1) {
                naming.add(columns[1]);
            }
        }
        return naming;
    }

    /**
     * Returns the sites the form does not accept, by method: one row per method and jar, so a class in two jars has
     * two.
     *
     * @param client the client's jar
     * @param libraries the libraries' jars
     * @return the sites of each method, in the order of the jars and their entries
     * @throws IOException if a jar cannot be read
     */
    static Map<Row, List<String>> sites(final Path client, final List<Path> libraries) throws IOException {
        return unaccepted(scan(client, libraries));
    }

    /**
     * Returns every site by method, those the form accepts included (their text starts with {@value #ACCEPTED}): one
     * row per method and jar.
     *
     * @param client the client's jar
     * @param libraries the libraries' jars
     * @return the sites of each method, in the order of the jars and their entries
     * @throws IOException if a jar cannot be read
     */
    static Map<Row, List<String>> scan(final Path client, final List<Path> libraries) throws IOException {
        return scan(client, libraries, Set.of(), Set.of());
    }

    /**
     * Returns every site by method as {@link #scan(Path, List)} does, and also every method of a watched key, with or
     * without a site, and every reference to a callee (a call or a method handle; its text starts with
     * {@value #INVOKES}).
     *
     * @param client the client's jar
     * @param libraries the libraries' jars
     * @param watched the keys of the methods to give even without a site
     * @param callees the keys of the methods whose references to give
     * @return the sites and references of each method, in the order of the jars and their entries
     * @throws IOException if a jar cannot be read
     */
    static Map<Row, List<String>> scan(
            final Path client, final List<Path> libraries, final Set<String> watched, final Set<String> callees)
            throws IOException {
        final Watch watch = new Watch(watched, callees, new HashMap<>(), new HashSet<>());
        final Map<Row, List<String>> sites = new LinkedHashMap<>();
        read(client, HandReadTables.client(HandReadTables.release()), sites, watch);
        for (final Path jar : libraries) {
            read(jar, jar.getFileName().toString(), sites, watch);
        }
        sites.values().forEach(watch::resolveReferences);
        sites.entrySet()
                .removeIf(entry -> entry.getValue().isEmpty()
                        && !watched.contains(entry.getKey().method()));
        return sites;
    }

    /**
     * The methods a scan gives beyond those with sites, and the callees whose references it gives.
     *
     * @param methods the keys of the methods to give even without a site
     * @param callees the keys of the methods whose references to give
     * @param supers the superclass of each class read, the first copy's
     * @param declared the methods read that have the name and descriptor of a callee
     */
    private record Watch(Set<String> methods, Set<String> callees, Map<String, String> supers, Set<String> declared) {

        /** Whether a member (name and descriptor) is a callee's. */
        private boolean isCalleeMember(final String member) {
            return this.callees.stream().anyMatch(key -> key.endsWith("#" + member));
        }

        /**
         * Replaces each reference ({@value #INVOKES} owner#member, the owner the reference names) by the callee it
         * resolves to, as the JVM resolves it: the owner and then its superclasses up to the first that declares the
         * member; drops it when that is no callee or the chain leaves the classes read (a JDK class extends no class of
         * the program).
         */
        private void resolveReferences(final List<String> uses) {
            final List<String> resolved = new ArrayList<>();
            for (final String use : uses) {
                if (!use.startsWith(INVOKES)) {
                    resolved.add(use);
                    continue;
                }
                final String reference = use.substring(INVOKES.length());
                final String callee = this.resolve(
                        reference.substring(0, reference.indexOf('#')), reference.substring(reference.indexOf('#')));
                if (callee != null) {
                    resolved.add(INVOKES + callee);
                }
            }
            uses.clear();
            uses.addAll(resolved);
        }

        private @Nullable String resolve(final String owner, final String member) {
            for (String type = owner; type != null; type = this.supers.get(type)) {
                if (this.callees.contains(type + member)) {
                    return type + member;
                }
                if (this.declared.contains(type + member)) {
                    return null;
                }
            }
            return null;
        }

        /** The texts one of which a class file holds if it has a site, a watched method or a reference. */
        private List<String> needles() {
            final List<String> needles = new ArrayList<>(NAMES);
            for (final String key : this.methods) {
                needles.add(simpleName(key));
            }
            for (final String key : this.callees) {
                needles.add(simpleName(key));
            }
            return needles;
        }

        private static String simpleName(final String key) {
            return key.substring(key.indexOf('#') + 1, key.indexOf('('));
        }
    }

    /** The sites the form does not accept, of the methods that have one (no reference to a callee is a site). */
    static Map<Row, List<String>> unaccepted(final Map<Row, List<String>> every) {
        final Map<Row, List<String>> sites = new LinkedHashMap<>();
        every.forEach((row, uses) -> {
            final List<String> read = uses.stream()
                    .filter(use -> !use.startsWith(ACCEPTED)
                            && !use.startsWith(INVOKES)
                            && !use.startsWith(UNNAMED)
                            && !use.equals(OVERRIDABLE))
                    .toList();
            if (!read.isEmpty()) {
                sites.put(row, read);
            }
        });
        return sites;
    }

    /** The rows of every list of that name on the class path, of every jar. */
    static Set<Row> rows() throws IOException {
        return rows(lines());
    }

    /**
     * The rows of row lines.
     *
     * @throws IllegalStateException if a line is no row or a row repeats
     */
    private static Set<Row> rows(final List<String> lines) {
        final Set<Row> rows = new LinkedHashSet<>();
        for (final String line : lines) {
            if (!rows.add(row(line))) {
                throw new IllegalStateException("a row of " + LIST + " twice: " + line);
            }
        }
        return rows;
    }

    /**
     * The fields the read offset sites of each method name, by the method's key, from the optional last column of the
     * rows of every list of that name on the class path ({@code owner#name}, {@code *#name}, {@code owner+#*},
     * separated by a comma; the words {@value #CALLERS} and {@value #PIN} left out): every field the method's offset calls may obtain an offset or a
     * static base of; the option {@code unsafe-offset-universe} adds them at every offset call of the method, beside
     * the fields a call names by its constants. A method without that column names none.
     * The rows hold a method by jar and code, the analysis by its key alone: a key names fields only when every row of
     * it names the same ones, so that a copy of the method in another jar, whose code was read apart, never takes the
     * fields of a row it is not.
     *
     * @param client the client's jar, as the analysis reads it
     * @param libraries the libraries of the analysed program: the rows of other jars, whose classes may declare other
     *     fields, name nothing here
     * @return the named fields of each method that has them, in the order of the lists, then those the run finds out
     *     itself ({@link #made})
     * @throws IOException if a list or a jar cannot be read
     */
    static Map<String, List<String>> namedFields(final Path client, final List<Path> libraries) throws IOException {
        final List<String> lines = applying(lines(), libraries);
        final Map<String, List<String>> named = new LinkedHashMap<>(namedFields(lines));
        made(client, libraries, lines).fields().forEach((method, fields) -> {
            if (!fields.isEmpty()) {
                named.put(method, fields);
            }
        });
        return named;
    }

    /** The fields that the given row lines name. */
    static Map<String, List<String>> namedFields(final List<String> lines) {
        final Map<String, @Nullable List<String>> named = new LinkedHashMap<>();
        for (final String line : lines) {
            row(line);
            final String[] columns = line.split("\t", -1);
            final @Nullable List<String> fields = columns.length == COLUMNS + 1 ? fieldTokens(columns[COLUMNS]) : null;
            if (!named.containsKey(columns[1])) {
                named.put(columns[1], fields);
            } else if (!Objects.equals(named.get(columns[1]), fields)) {
                named.put(columns[1], null);
            }
        }
        final Map<String, List<String>> agreed = new LinkedHashMap<>();
        named.forEach((method, fields) -> {
            if (fields != null && !fields.isEmpty()) {
                agreed.put(method, fields);
            }
        });
        return agreed;
    }

    /**
     * The field tokens of a last column, each once, without the words {@value #CALLERS}, {@value #PIN} and
     * {@value #DERIVED}.
     */
    private static List<String> fieldTokens(final String column) {
        final Set<String> tokens = new LinkedHashSet<>(List.of(column.split(",", -1)));
        tokens.remove(CALLERS);
        tokens.remove(PIN);
        tokens.remove(DERIVED);
        return List.copyOf(tokens);
    }

    /** The lines of every list of that name on the class path that are rows (no blank line, no comment). */
    private static List<String> lines() throws IOException {
        return HandReadTables.resourceRows(HandReadTables.Table.UNSAFE_OFFSET_USES);
    }

    /**
     * The row of a line: jar, method key, digest, why the sites are read as they are, and optionally the fields they
     * name ({@link #namedFields}).
     */
    private static Row row(final String line) {
        final String[] columns = line.split("\t", -1);
        if ((columns.length != COLUMNS && columns.length != COLUMNS + 1)
                || columns[0].isBlank()
                || columns[1].indexOf('#') <= 0
                || !columns[DIGEST_COLUMN].matches("[0-9a-f]{64}")
                || columns[COLUMNS - 1].isBlank()
                || (columns.length == COLUMNS + 1 && !columns[COLUMNS].matches(FIELDS))) {
            throw new IllegalStateException("not a row of " + LIST + ": " + line);
        }
        return new Row(columns[0], columns[1], columns[DIGEST_COLUMN]);
    }

    private static void read(
            final Path jar, final String library, final Map<Row, List<String>> sites, final Watch watch)
            throws IOException {
        final List<String> needles = watch.needles();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (final ZipEntry entry : zip.stream().toList()) {
                final String name = entry.getName();
                if (name.endsWith(CLASS_FILE) && !name.startsWith("META-INF/")) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        final byte[] bytes = in.readAllBytes();
                        // Each site, watched method and reference has one of the names in the class file's constants,
                        // as ASCII.
                        final String text = new String(bytes, StandardCharsets.ISO_8859_1);
                        if (!watch.callees().isEmpty()) {
                            final ClassReader header = new ClassReader(bytes);
                            if (header.getSuperName() != null) {
                                watch.supers().putIfAbsent(header.getClassName(), header.getSuperName());
                            }
                        }
                        if (needles.stream().anyMatch(text::contains)) {
                            scanClass(bytes, library, sites, watch);
                        }
                    }
                }
            }
        }
    }

    private static void scanClass(
            final byte[] bytes, final String library, final Map<Row, List<String>> sites, final Watch watch) {
        final ClassReader reader = new ClassReader(bytes);
        reader.accept(
                new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public MethodVisitor visitMethod(
                            final int access,
                            final String name,
                            final String descriptor,
                            final @Nullable String signature,
                            final String @Nullable [] exceptions) {
                        final String key = reader.getClassName() + "#" + name + descriptor;
                        final Sites method = new Sites(key, library, sites, watch);
                        if (watch.isCalleeMember(name + descriptor)) {
                            watch.declared().add(key);
                        }
                        if (watch.callees().contains(key)
                                && (access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) == 0
                                && !"<init>".equals(name)) {
                            method.found.add(OVERRIDABLE);
                        }
                        return method;
                    }
                },
                ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    /** Whether a member of a class is one that gives a field offset or a static base. */
    private static boolean isOffsetMember(final String owner, final String name) {
        return OWNERS.contains(owner) && isOffsetName(name);
    }

    private static boolean isOffsetHandle(final Handle handle) {
        return isOffsetMember(handle.getOwner(), handle.getName());
    }

    private static String handleText(final Handle handle) {
        return "handle " + handle.getOwner() + "#" + handle.getName() + handle.getDesc();
    }

    static boolean isOffsetName(final String name) {
        return NAMES.stream().anyMatch(name::startsWith);
    }

    /** An instruction as the constant naming of an offset call's field sees it ({@link #UNNAMED}). */
    private enum Step {
        /** {@code ldc} of a class constant (an object type). */
        CLASS_CONSTANT,
        /** {@code ldc} of a string constant. */
        STRING_CONSTANT,
        /** {@code invokevirtual} of {@code Class#getDeclaredField} or {@code Class#getField}. */
        FIELD_LOOKUP,
        /** Any other instruction, a jump target or the bounds of a handler's range. */
        OTHER
    }

    /** Collects the sites of one method's code. */
    private static final class Sites extends MethodVisitor {

        /** The steps a {@code Field} argument named by constants is made of, oldest first. */
        private static final List<Step> FIELD_NAMING =
                List.of(Step.CLASS_CONSTANT, Step.STRING_CONSTANT, Step.FIELD_LOOKUP);

        /** The steps {@code (Class, String)} arguments named by constants are made of, oldest first. */
        private static final List<Step> CLASS_AND_NAME_NAMING = List.of(Step.CLASS_CONSTANT, Step.STRING_CONSTANT);

        private final String method;
        private final String library;
        private final Map<Row, List<String>> sites;
        private final Watch watch;
        private final CodeDigest digest;
        private final List<String> found = new ArrayList<>();

        /** The last steps of the code, newest last, at most as many as a naming has. */
        private final List<Step> recent = new ArrayList<>(FIELD_NAMING.size() + 1);

        private Sites(
                final String method, final String library, final Map<Row, List<String>> sites, final Watch watch) {
            this(method, library, sites, watch, new CodeDigest());
        }

        private Sites(
                final String method,
                final String library,
                final Map<Row, List<String>> sites,
                final Watch watch,
                final CodeDigest digest) {
            super(Opcodes.ASM9, digest);
            this.method = method;
            this.library = library;
            this.sites = sites;
            this.watch = watch;
            this.digest = digest;
        }

        @Override
        public void visitEnd() {
            super.visitEnd();
            if (!this.found.isEmpty() || this.watch.methods().contains(this.method)) {
                this.sites
                        .computeIfAbsent(
                                new Row(this.library, this.method, this.digest.hex()), row -> new ArrayList<>())
                        .addAll(this.found);
            }
        }

        @Override
        public void visitMethodInsn(
                final int opcode,
                final String owner,
                final String name,
                final String descriptor,
                final boolean isInterface) {
            super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
            this.reference(owner, name, descriptor);
            if (isOffsetMember(owner, name)) {
                final String call = "call " + owner + "#" + name + descriptor;
                this.found.add(owner.equals(SUN_UNSAFE) && descriptor.startsWith(FIELD_ONLY) ? ACCEPTED + call : call);
                if (!this.namesByConstants(descriptor)) {
                    this.found.add(UNNAMED + call);
                }
            }
            this.step(
                    opcode == Opcodes.INVOKEVIRTUAL
                                    && owner.equals(CLASS)
                                    && (name.equals("getDeclaredField") || name.equals("getField"))
                                    && descriptor.equals(FIELD_LOOKUP)
                            ? Step.FIELD_LOOKUP
                            : Step.OTHER);
        }

        @Override
        public void visitInvokeDynamicInsn(
                final String name, final String descriptor, final Handle bootstrap, final Object... arguments) {
            super.visitInvokeDynamicInsn(name, descriptor, bootstrap, arguments);
            this.step(Step.OTHER);
            this.constant(name);
            this.constant(bootstrap);
            for (final Object argument : arguments) {
                this.constant(argument);
            }
        }

        @Override
        public void visitLdcInsn(final Object value) {
            super.visitLdcInsn(value);
            this.step(
                    switch (value) {
                        case Type type when type.getSort() == Type.OBJECT -> Step.CLASS_CONSTANT;
                        case String _ -> Step.STRING_CONSTANT;
                        default -> Step.OTHER;
                    });
            this.constant(value);
        }

        @Override
        public void visitInsn(final int opcode) {
            super.visitInsn(opcode);
            this.step(Step.OTHER);
        }

        @Override
        public void visitIntInsn(final int opcode, final int operand) {
            super.visitIntInsn(opcode, operand);
            this.step(Step.OTHER);
        }

        @Override
        public void visitVarInsn(final int opcode, final int varIndex) {
            super.visitVarInsn(opcode, varIndex);
            this.step(Step.OTHER);
        }

        @Override
        public void visitTypeInsn(final int opcode, final String type) {
            super.visitTypeInsn(opcode, type);
            this.step(Step.OTHER);
        }

        @Override
        public void visitFieldInsn(final int opcode, final String owner, final String name, final String descriptor) {
            super.visitFieldInsn(opcode, owner, name, descriptor);
            this.step(Step.OTHER);
        }

        @Override
        public void visitJumpInsn(final int opcode, final Label label) {
            super.visitJumpInsn(opcode, label);
            this.step(Step.OTHER);
        }

        @Override
        public void visitLabel(final Label label) {
            // Read without debug information, a label is a jump target or a bound of a handler's range.
            super.visitLabel(label);
            this.step(Step.OTHER);
        }

        @Override
        public void visitIincInsn(final int varIndex, final int increment) {
            super.visitIincInsn(varIndex, increment);
            this.step(Step.OTHER);
        }

        @Override
        public void visitTableSwitchInsn(final int min, final int max, final Label dflt, final Label... labels) {
            super.visitTableSwitchInsn(min, max, dflt, labels);
            this.step(Step.OTHER);
        }

        @Override
        public void visitLookupSwitchInsn(final Label dflt, final int[] keys, final Label[] labels) {
            super.visitLookupSwitchInsn(dflt, keys, labels);
            this.step(Step.OTHER);
        }

        @Override
        public void visitMultiANewArrayInsn(final String descriptor, final int numDimensions) {
            super.visitMultiANewArrayInsn(descriptor, numDimensions);
            this.step(Step.OTHER);
        }

        /** Whether the offset call of a descriptor just met names its field by constants ({@link #UNNAMED}). */
        private boolean namesByConstants(final String descriptor) {
            final List<Step> naming;
            if (descriptor.startsWith(FIELD_ONLY)) {
                naming = FIELD_NAMING;
            } else if (descriptor.startsWith(CLASS_AND_NAME)) {
                naming = CLASS_AND_NAME_NAMING;
            } else {
                return false;
            }
            final int size = this.recent.size();
            return size >= naming.size()
                    && this.recent.subList(size - naming.size(), size).equals(naming);
        }

        private void step(final Step step) {
            this.recent.add(step);
            if (this.recent.size() > FIELD_NAMING.size()) {
                this.recent.remove(0);
            }
        }

        /** Records a reference that may reach a callee, by the owner it names ({@link Watch#resolveReferences}). */
        private void reference(final String owner, final String name, final String descriptor) {
            if (this.watch.isCalleeMember(name + descriptor)) {
                this.found.add(INVOKES + owner + "#" + name + descriptor);
            }
        }

        private void constant(final Object value) {
            if (value instanceof Handle handle) {
                this.reference(handle.getOwner(), handle.getName(), handle.getDesc());
            }
            switch (value) {
                case String text when isOffsetName(text) -> this.found.add(BY_NAME + text);
                case Handle handle -> {
                    if (isOffsetHandle(handle)) {
                        // The analysis follows no call through the handle, so it reads no constants there.
                        this.found.add(handleText(handle));
                        this.found.add(UNNAMED + handleText(handle));
                    }
                }
                case ConstantDynamic dynamic -> {
                    this.constant(dynamic.getName());
                    this.constant(dynamic.getBootstrapMethod());
                    for (int index = 0; index < dynamic.getBootstrapMethodArgumentCount(); index++) {
                        this.constant(dynamic.getBootstrapMethodArgument(index));
                    }
                }
                default -> {
                    // A number or a type names no member.
                }
            }
        }
    }
}
