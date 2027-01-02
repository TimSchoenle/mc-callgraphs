package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import pascal.taie.ir.exp.ClassLiteral;
import pascal.taie.ir.exp.InvokeExp;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.NullLiteral;
import pascal.taie.ir.exp.StringLiteral;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.AssignLiteral;
import pascal.taie.ir.stmt.Cast;
import pascal.taie.ir.stmt.Copy;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.LoadField;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.ir.stmt.StoreField;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.ReferenceType;
import pascal.taie.language.type.Type;

/**
 * The upcalls of the foreign function API in a program's class files: the calls of {@code Linker#upcallStub} with the
 * exception handlers of their handles and, in a program that has such a call, every call that binds an object to a
 * handle ({@code bindTo}, {@code insertArguments}): where a handle goes between the two is not followed, so each bound
 * object counts. Only the JDK's API is known here; which code uses it and how is read from the code, and a use this
 * reading does not cover fails the run before the analysis starts, all of them together ({@link Program#refusals}).
 *
 * <p>The handle passed to {@code upcallStub} is followed back inside the method: through {@code bindTo}, {@code
 * insertArguments}, {@code asType} and {@code catchException}, whose handler must come from the method's own class, until
 * a call of the program gives it, with an object bound on the way. The handler's targets are then every method that class
 * looks up by a constant name and whose first parameter is a throwable.
 *
 * <p>A handle without a bound object is covered in one case: {@code Lookup#findStatic} of the method's own class by a
 * constant name, if no static method of that name takes an object and no exception handler is put on the handle. The stub
 * then runs that method with numbers only ({@link Upcall#targets}).
 *
 * <p>Which method a bound object goes to is not followed either: it may be any static method a handle of the program
 * names ({@link Program#statics}) or any instance method of its own. A lookup whose target the code does not name can
 * give any other method, so each method that has one, and each that binds objects, must be on the list {@link #LIST},
 * with the jar it is in and the digest of the code that was read ({@link CodeDigest}): a program with a new or a changed
 * one is refused until somebody has read it.
 */
final class ForeignUpcalls {

    /** The resource of the expected uses, beside this class. A test adds its fixtures' with a resource of that name. */
    static final String LIST = "foreign-uses.tsv";

    private static final int COLUMNS = 5;
    private static final int DIGEST_COLUMN = 3;
    private static final String SEGMENT = "java.lang.foreign.MemorySegment";
    private static final String LAMBDA_METAFACTORY = "java.lang.invoke.LambdaMetafactory";
    private static final String LINKER = "java.lang.foreign.Linker";
    private static final String UPCALL_STUB = "upcallStub";
    private static final String CATCH_EXCEPTION = "catchException";
    private static final String METHOD_HANDLE = "java.lang.invoke.MethodHandle";
    private static final String HANDLE_DESCRIPTOR = "Ljava/lang/invoke/MethodHandle;";
    private static final String FUNCTION_DESCRIPTOR = "java.lang.foreign.FunctionDescriptor";
    private static final String METHOD_HANDLES = "java.lang.invoke.MethodHandles";
    private static final String LOOKUP = "java.lang.invoke.MethodHandles$Lookup";
    private static final String THROWABLE = "java.lang.Throwable";
    private static final String CLASS_FILE = ".class";
    private static final String NOT_COVERED = "an upcall of the foreign function API is not covered: ";

    private ForeignUpcalls() {}

    /**
     * One call that makes a stub or binds objects to a handle.
     *
     * @param site the call
     * @param objects the variables of the calling method that point to objects a handle runs on
     * @param handlers the methods that may run with what the callback throws
     * @param targets the static methods a stub without a bound object runs; none takes an object
     * @param leading the type every bound object is an instance of, as the handle's leading parameter has it ({@code
     *     MethodHandle#bindTo} casts the object to that type); null if the code does not prove one
     */
    record Upcall(
            Invoke site,
            List<Var> objects,
            List<JMethod> handlers,
            List<JMethod> targets,
            @Nullable Leading leading) {}

    /**
     * The leading parameter type of a bound handle.
     *
     * @param type the type
     * @param field the final instance field the handle is read from, whose single bytecode write the proof rests on: a
     *     write the analysis sees by another way ({@link FinalFieldWrites}) ends the narrowing; null if the type does not
     *     rest on a field
     * @param confined whether the method reads the field of an object nothing else has ({@link ConfinedReceiver#keeps})
     *     when it is called on a new one ({@link ConfinedReceiver#isFresh}): while the analysis sees only such calls of
     *     the method, no other write can have reached the object, so the narrowing holds in spite of one
     */
    record Leading(ClassType type, @Nullable JField field, boolean confined) {}

    /**
     * The upcalls of a program.
     *
     * @param byMethod the upcalls of each method that calls {@code upcallStub} or binds an object to a handle; empty when
     *     no method calls {@code upcallStub}
     * @param statics the program's static methods a handle names, with at least one parameter that takes an object
     * @param classes the internal names of the program's classes
     * @param refusals the uses that are not covered: the run must fail, naming each, as its graph misses what they do
     * @param unused the rows of the list for the program's jars that no use of the program needs
     */
    record Program(
            Map<JMethod, List<Upcall>> byMethod,
            Set<JMethod> statics,
            Set<String> classes,
            List<String> refusals,
            List<String> unused) {

        /** The program without a stub. */
        static Program none() {
            return new Program(Map.of(), Set.of(), Set.of(), List.of(), List.of());
        }

        /** Whether a class is the program's, not the JDK's. */
        boolean declares(final JClass type) {
            return this.classes.contains(type.getName().replace('.', '/'));
        }
    }

    /**
     * Returns the upcalls of the analysed program.
     *
     * @param client the client's jars, as the analysis reads them
     * @param libraries the libraries' jars, as the analysis reads them
     * @param hierarchy the analysed program
     * @return the upcalls
     * @throws IOException if a jar cannot be read
     */
    static Program of(final List<Path> client, final List<Path> libraries, final ClassHierarchy hierarchy)
            throws IOException {
        final String release = HandReadTables.release();
        final String clientJar = HandReadTables.client(release);
        final Scan scan = new Scan(
                new TreeMap<>(),
                new TreeSet<>(),
                new TreeSet<>(),
                new TreeSet<>(),
                new TreeSet<>(),
                new HashSet<>(),
                new HashMap<>(),
                new TreeSet<>(Set.of(clientJar)),
                new HashMap<>());
        for (final Path jar : client) {
            scan.read(jar, clientJar);
        }
        for (final Path jar : libraries) {
            scan.read(jar, jar.getFileName().toString());
        }
        if (!scan.users().containsValue(true)) {
            return Program.none();
        }
        final List<String> refusals = new ArrayList<>(scan.uncovered());
        final Map<JMethod, List<Upcall>> upcalls = new LinkedHashMap<>();
        final HandleFields fields = new HandleFields(hierarchy, scan.handleWrites());
        for (final Map.Entry<String, Boolean> user : scan.users().entrySet()) {
            read(hierarchy, fields, user.getKey(), user.getValue(), upcalls, refusals);
        }
        final Targets targets = new Targets(new LinkedHashSet<>(), new TreeSet<>());
        scan.named().forEach(key -> targets.add(declared(hierarchy, key)));
        scan.lookups().forEach(key -> targets.addLookups(declared(hierarchy, key)));
        final Set<JMethod> statics = new LinkedHashSet<>(targets.statics());
        statics.removeIf(target ->
                !scan.classes().contains(target.getDeclaringClass().getName().replace('.', '/')));
        final Rows rows = rows(HandReadTables.jarNames(release, libraries));
        final Set<Row> found = new LinkedHashSet<>();
        scan.users().keySet().forEach(key -> scan.rows("bind", key).forEach(found::add));
        targets.unnamed().forEach(key -> scan.rows("lookup", key).forEach(found::add));
        for (final Row use : found) {
            if (!rows.rows().contains(use)) {
                refusals.add(NOT_COVERED + LIST + " has no " + use.kind() + " row of " + use.method() + " in "
                        + use.library() + " with the code " + use.digest());
            }
        }
        listed(hierarchy, rows, found, upcalls, refusals);
        return new Program(
                upcalls,
                Collections.unmodifiableSet(statics),
                scan.classes(),
                List.copyOf(refusals),
                unused(rows.rows(), found, scan.libraries(), clientJar));
    }

    /** Reads the uses of one method, or adds why they cannot be read to the refusals. */
    private static void read(
            final ClassHierarchy hierarchy,
            final HandleFields fields,
            final String key,
            final boolean stub,
            final Map<JMethod, List<Upcall>> upcalls,
            final List<String> refusals) {
        if (owner(hierarchy, key) == null) {
            // Nothing of the program names the class, so nothing of it is reached.
            return;
        }
        final JMethod method = declared(hierarchy, key);
        if (method == null) {
            if (stub) {
                refusals.add(NOT_COVERED + "the analysed class does not declare " + key);
            }
            return;
        }
        try {
            upcalls.put(method, stub ? stubsAndBindings(method, fields) : bindings(method, fields));
        } catch (final NotCoveredException e) {
            refusals.add(e.getMessage());
        }
    }

    /**
     * The rows no use of the program needs, of the jars it has. A client row is unused only when no use has its method:
     * the list holds one row per client with other code.
     */
    private static List<String> unused(
            final Set<Row> rows, final Set<Row> found, final Set<String> libraries, final String clientJar) {
        final Set<String> client = new HashSet<>();
        found.forEach(use -> client.add(use.kind() + " " + use.method()));
        return rows.stream()
                .filter(row -> libraries.contains(row.library()) && !found.contains(row))
                .filter(row -> !row.library().equals(clientJar) || !client.contains(row.kind() + " " + row.method()))
                .map(Row::toString)
                .sorted()
                .toList();
    }

    private static @Nullable JClass owner(final ClassHierarchy hierarchy, final String key) {
        return hierarchy.getClass(key.substring(0, key.indexOf('#')).replace('/', '.'));
    }

    /** The method a key names, or null if the analysed program does not declare it. */
    private static @Nullable JMethod declared(final ClassHierarchy hierarchy, final String key) {
        final JClass owner = owner(hierarchy, key);
        return owner == null
                ? null
                : owner.getDeclaredMethods().stream()
                        .filter(method -> CallGraphDump.key(method).equals(key))
                        .findFirst()
                        .orElse(null);
    }

    /**
     * A use that was read by hand: a row of the list.
     *
     * @param kind the kind of the use
     * @param library the jar of the method
     * @param method the method's key
     * @param digest the digest of the method's code
     */
    private record Row(String kind, String library, String method, String digest) {}

    /**
     * The rows of the list, and the leading type a bind row gives in its optional last column.
     *
     * @param rows the rows, by kind, library, method and digest
     * @param leading the column {@code <ordinal>:<class>} of a bind row: the {@code ordinal}-th call of {@code
     *     MethodHandle#bindTo} in the method's code (from 0) binds only instances of the class
     */
    private record Rows(Set<Row> rows, Map<Row, Listed> leading) {}

    /**
     * A leading type a row of the list gives.
     *
     * @param ordinal the index of the {@code bindTo} call among those of the method, in code order
     * @param type the name of the class every object it binds is an instance of
     */
    private record Listed(int ordinal, String type) {}

    /** A use that no reading covers. */
    private static final class NotCoveredException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private NotCoveredException(final String message) {
            super(message);
        }
    }

    /**
     * The rows of the list that apply to the program ({@link HandReadTables#applying}), after every row of every jar is
     * checked for its form and against repeats. A use is matched by its jar too, so the rows of other jars could match
     * none; reading only these keeps the run to what the key of its graph covers ({@link CallGraphKey}).
     *
     * @param jars the program's jar names ({@link HandReadTables#jarNames})
     */
    private static Rows rows(final Set<String> jars) throws IOException {
        final List<String> lines = HandReadTables.resourceRows(HandReadTables.Table.FOREIGN_USES);
        // Every row of every jar, built only for the checks of form and repeats that row() makes.
        final Rows every = new Rows(new LinkedHashSet<>(), new HashMap<>());
        lines.forEach(line -> row(line, every));
        final Rows rows = new Rows(new LinkedHashSet<>(), new HashMap<>());
        HandReadTables.applying(HandReadTables.Table.FOREIGN_USES, lines, jars).forEach(line -> row(line, rows));
        return rows;
    }

    /** Adds a line's row, and its leading type if the line has one. */
    private static void row(final String line, final Rows rows) {
        final String[] columns = line.split("\t", -1);
        if (!isRow(columns)) {
            throw new IllegalStateException("not a row of " + LIST + ": " + line);
        }
        final Row row = new Row(columns[0], columns[1], columns[2], columns[DIGEST_COLUMN]);
        if (!rows.rows().add(row)) {
            throw new IllegalStateException("a row of " + LIST + " twice: " + line);
        }
        if (columns.length > COLUMNS) {
            final String leading = columns[COLUMNS];
            final int colon = leading.indexOf(':');
            rows.leading()
                    .put(row, new Listed(Integer.parseInt(leading.substring(0, colon)), leading.substring(colon + 1)));
        }
    }

    /** Whether the columns of a line are a row: kind, library, method, digest, reason, and a bind row's leading type. */
    private static boolean isRow(final String[] columns) {
        return (columns.length == COLUMNS || columns.length == COLUMNS + 1)
                && (columns[0].equals("bind") || columns[0].equals("lookup"))
                && columns[2].indexOf('#') > 0
                && columns[DIGEST_COLUMN].matches("[0-9a-f]{64}")
                && !columns[COLUMNS - 1].isBlank()
                && (columns.length == COLUMNS || isLeadingColumn(columns));
    }

    /** Whether the column after a row's reason names a leading type: a bind row's {@code ordinal:class}. */
    private static boolean isLeadingColumn(final String[] columns) {
        return columns[0].equals("bind") && columns[COLUMNS].matches("[0-9]{1,4}:[\\w$.]+");
    }

    /**
     * Gives the bindings of each method its found bind rows list a leading type for ({@link Rows#leading}) that type,
     * when every found row of the method lists the same one and the code proves none ({@link HandleFields} wins). A
     * listed call that is not there, or a class the analysis does not hold, is a refusal.
     */
    private static void listed(
            final ClassHierarchy hierarchy,
            final Rows rows,
            final Set<Row> found,
            final Map<JMethod, List<Upcall>> upcalls,
            final List<String> refusals) {
        final Map<String, Set<Listed>> byMethod = new TreeMap<>();
        final Set<String> unlisted = new HashSet<>();
        for (final Row use : found) {
            if (use.kind().equals("bind")) {
                final Listed listed = rows.leading().get(use);
                if (listed == null) {
                    unlisted.add(use.method());
                } else {
                    byMethod.computeIfAbsent(use.method(), key -> new LinkedHashSet<>())
                            .add(listed);
                }
            }
        }
        for (final Map.Entry<String, Set<Listed>> entry : byMethod.entrySet()) {
            final JMethod method = declared(hierarchy, entry.getKey());
            final List<Upcall> read = method == null ? null : upcalls.get(method);
            if (method == null || read == null) {
                // Nothing of the program reaches the method's class.
                continue;
            }
            final List<Invoke> binds = method.getIR()
                    .invokes(false)
                    .filter(invoke -> calls(invoke, METHOD_HANDLE, "bindTo"))
                    .toList();
            refuseListed(hierarchy, entry.getKey(), entry.getValue(), binds, refusals);
            if (entry.getValue().size() == 1 && !unlisted.contains(entry.getKey())) {
                upcalls.put(
                        method,
                        leadListed(hierarchy, entry.getValue().iterator().next(), binds, read));
            }
        }
    }

    /** Adds a refusal for each leading type a method's rows list on a call it does not have or of a class not held. */
    private static void refuseListed(
            final ClassHierarchy hierarchy,
            final String method,
            final Set<Listed> listedTypes,
            final List<Invoke> binds,
            final List<String> refusals) {
        for (final Listed listed : listedTypes) {
            if (listed.ordinal() >= binds.size()) {
                refusals.add(NOT_COVERED + LIST + " names bindTo call " + listed.ordinal() + " of " + method
                        + ", which has " + binds.size());
            } else if (hierarchy.getClass(listed.type()) == null) {
                refusals.add(NOT_COVERED + LIST + " names the leading type " + listed.type() + " of " + method
                        + ", which the analysis does not hold");
            }
        }
    }

    /** A method's bindings with the listed leading type on the listed {@code bindTo} call, if it has it and it is held. */
    private static List<Upcall> leadListed(
            final ClassHierarchy hierarchy, final Listed listed, final List<Invoke> binds, final List<Upcall> read) {
        final JClass type = hierarchy.getClass(listed.type());
        if (listed.ordinal() >= binds.size() || type == null) {
            return read;
        }
        final Invoke site = binds.get(listed.ordinal());
        final Leading leading = new Leading(type.getType(), null, false);
        return read.stream()
                .map(upcall -> site.equals(upcall.site()) && upcall.leading() == null
                        ? new Upcall(site, upcall.objects(), upcall.handlers(), upcall.targets(), leading)
                        : upcall)
                .toList();
    }

    /**
     * The targets of the program's handles.
     *
     * @param statics the static methods
     * @param unnamed the keys of the methods with a lookup whose target the code does not name
     */
    private record Targets(Set<JMethod> statics, Set<String> unnamed) {

        private void add(final @Nullable JMethod target) {
            if (target != null
                    && target.isStatic()
                    && target.getParamTypes().stream().anyMatch(ReferenceType.class::isInstance)) {
                this.statics.add(target);
            }
        }

        private void addLookups(final @Nullable JMethod method) {
            if (method == null) {
                return;
            }
            for (final Invoke invoke : method.getIR().invokes(false).toList()) {
                if (!invoke.isDynamic()
                        && looksUp(
                                invoke.getMethodRef().getDeclaringClass().getName(),
                                invoke.getMethodRef().getName())) {
                    this.addLookup(method, invoke);
                }
            }
        }

        /** An instance method is entered as one of the bound object's, so only what is no method's name is unnamed. */
        private void addLookup(final JMethod method, final Invoke invoke) {
            final String finder = invoke.getMethodRef().getName();
            final InvokeExp call = invoke.getInvokeExp();
            if ((finder.equals("findStatic") || finder.equals("findVirtual"))
                    && Reading.constant(call.getArg(0)) instanceof ClassLiteral owner
                    && Reading.constant(call.getArg(1)) instanceof StringLiteral name
                    && owner.getTypeValue() instanceof ClassType type) {
                // A static method is found in a superclass too.
                UpcallPlugin.types(type.getJClass()).stream()
                        .flatMap(declaring -> declaring.getDeclaredMethods().stream())
                        .filter(target -> target.getName().equals(name.getString()))
                        .forEach(this::add);
            } else {
                this.unnamed.add(CallGraphDump.key(method));
            }
        }
    }

    /**
     * The uses in the class files of the program.
     *
     * @param users the methods that call {@code upcallStub} (true) and those that only bind an object to a handle (false)
     * @param catching the methods that make an exception handler's handle
     * @param refused the uses no reading covers
     * @param named the static methods a handle constant names
     * @param lookups the methods that look up handles of code
     * @param classes the internal names of the classes
     * @param code the jar and the digest of each method that has a use, of every jar that has the class: which of two
     *     copies the analysis reads does not matter
     * @param libraries the jars
     * @param handleWrites the {@code putfield} instructions into a field of type {@code MethodHandle}, by the field's
     *     name: one entry per instruction of every jar
     */
    private record Scan(
            Map<String, Boolean> users,
            Set<String> catching,
            Set<String> refused,
            Set<String> named,
            Set<String> lookups,
            Set<String> classes,
            Map<String, Set<Row>> code,
            Set<String> libraries,
            Map<String, List<FieldWrite>> handleWrites) {

        private Stream<Row> rows(final String kind, final String method) {
            return Objects.requireNonNull(this.code.get(method), method).stream()
                    .map(read -> new Row(kind, read.library(), method, read.digest()));
        }

        private void read(final Path jar, final String library) throws IOException {
            this.libraries.add(library);
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                for (final ZipEntry entry : zip.stream().toList()) {
                    final String name = entry.getName();
                    if (name.endsWith(CLASS_FILE) && !name.startsWith("META-INF/")) {
                        this.classes.add(name.substring(0, name.length() - CLASS_FILE.length()));
                        try (InputStream in = zip.getInputStream(entry)) {
                            final byte[] bytes = in.readAllBytes();
                            final String text = new String(bytes, StandardCharsets.ISO_8859_1);
                            if (text.contains(UPCALL_STUB) || text.contains(METHOD_HANDLE.replace('.', '/'))) {
                                scanClass(bytes, library, this);
                            }
                        }
                    }
                }
            }
        }

        private List<String> uncovered() {
            this.catching.removeIf(method -> Boolean.TRUE.equals(this.users.get(method)));
            return Stream.of(this.refused, this.catching)
                    .flatMap(Set::stream)
                    .map(use -> NOT_COVERED + use)
                    .toList();
        }
    }

    private static void scanClass(final byte[] bytes, final String library, final Scan scan) {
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
                        return new Uses(reader.getClassName() + "#" + name + descriptor, library, scan);
                    }
                },
                ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    /** Collects the uses of one method's code. */
    private static final class Uses extends MethodVisitor {

        private final String method;
        private final String library;
        private final Scan scan;
        private final CodeDigest digest;

        private Uses(final String method, final String library, final Scan scan) {
            this(method, library, scan, new CodeDigest());
        }

        private Uses(final String method, final String library, final Scan scan, final CodeDigest digest) {
            super(Opcodes.ASM9, digest);
            this.method = method;
            this.library = library;
            this.scan = scan;
            this.digest = digest;
        }

        @Override
        public void visitEnd() {
            if (this.scan.users().containsKey(this.method)
                    || this.scan.lookups().contains(this.method)) {
                this.scan
                        .code()
                        .computeIfAbsent(this.method, key -> new LinkedHashSet<>())
                        .add(new Row("", this.library, this.method, this.digest.hex()));
            }
        }

        @Override
        public void visitMethodInsn(
                final int opcode,
                final String internalOwner,
                final String name,
                final String descriptor,
                final boolean isInterface) {
            super.visitMethodInsn(opcode, internalOwner, name, descriptor, isInterface);
            final String owner = internalOwner.replace('/', '.');
            if (owner.equals(LINKER) && name.equals(UPCALL_STUB)) {
                this.scan.users().put(this.method, true);
            } else if (binds(owner, name)) {
                this.scan.users().putIfAbsent(this.method, false);
            } else if (owner.equals(METHOD_HANDLES) && name.equals(CATCH_EXCEPTION)) {
                this.scan.catching().add(this.method);
            } else if (owner.equals(LOOKUP) && name.equals("bind")) {
                this.scan.refused().add(this.method + " calls Lookup#bind");
            } else if (looksUp(owner, name)) {
                this.scan.lookups().add(this.method);
            }
        }

        @Override
        public void visitFieldInsn(
                final int opcode, final String internalOwner, final String name, final String descriptor) {
            super.visitFieldInsn(opcode, internalOwner, name, descriptor);
            if (opcode == Opcodes.PUTFIELD && descriptor.equals(HANDLE_DESCRIPTOR)) {
                this.scan
                        .handleWrites()
                        .computeIfAbsent(name, key -> new ArrayList<>())
                        .add(new FieldWrite(internalOwner, this.method));
            }
        }

        @Override
        public void visitInvokeDynamicInsn(
                final String name, final String descriptor, final Handle bootstrap, final Object... arguments) {
            super.visitInvokeDynamicInsn(name, descriptor, bootstrap, arguments);
            // The implementation of a lambda goes into the lambda's object only.
            final boolean lambda = bootstrap.getOwner().replace('/', '.').equals(LAMBDA_METAFACTORY);
            for (final Object argument : arguments) {
                this.require(argument);
                if (!lambda) {
                    this.add(argument);
                }
            }
        }

        @Override
        public void visitLdcInsn(final Object constant) {
            super.visitLdcInsn(constant);
            this.require(constant);
            this.add(constant);
        }

        private void add(final Object constant) {
            if (constant instanceof Handle handle) {
                if (handle.getTag() == Opcodes.H_INVOKESTATIC) {
                    this.scan.named().add(handle.getOwner() + "#" + handle.getName() + handle.getDesc());
                }
            } else if (constant instanceof ConstantDynamic dynamic) {
                for (int index = 0; index < dynamic.getBootstrapMethodArgumentCount(); index++) {
                    this.require(dynamic.getBootstrapMethodArgument(index));
                    this.add(dynamic.getBootstrapMethodArgument(index));
                }
            }
        }

        private void require(final Object constant) {
            if (namesUpcallStub(constant)) {
                this.scan.refused().add(this.method + " names upcallStub without calling it");
            } else if (constant instanceof Handle handle
                    && (binds(handle.getOwner().replace('/', '.'), handle.getName())
                            || (handle.getOwner().replace('/', '.').equals(LOOKUP)
                                    && handle.getName().equals("bind")))) {
                this.scan.refused().add(this.method + " holds a method handle of " + handle.getName());
            }
        }
    }

    private static boolean namesUpcallStub(final Object constant) {
        return UPCALL_STUB.equals(constant)
                || (constant instanceof Handle handle && handle.getName().equals(UPCALL_STUB));
    }

    /** Whether a method of the JDK makes a handle that runs on an object it is given. */
    private static boolean binds(final String owner, final String name) {
        return (owner.equals(METHOD_HANDLE) && name.equals("bindTo"))
                || (owner.equals(METHOD_HANDLES) && name.equals("insertArguments"));
    }

    /** Whether a method of the JDK finds a handle that runs code. */
    private static boolean looksUp(final String owner, final String name) {
        return owner.equals(LOOKUP)
                && (name.startsWith("find") || name.startsWith("unreflect"))
                && !name.endsWith("Getter")
                && !name.endsWith("Setter")
                && !name.endsWith("VarHandle")
                && !name.equals("findClass");
    }

    /** The stubs a method makes, and what it binds besides. */
    private static List<Upcall> stubsAndBindings(final JMethod method, final HandleFields fields) {
        final List<Upcall> upcalls = new ArrayList<>(bindings(method, fields));
        for (final Invoke site : method.getIR().invokes(false).toList()) {
            if (calls(site, LINKER, UPCALL_STUB)) {
                final Reading reading = new Reading(method);
                reading.handle(site.getInvokeExp().getArg(0), false);
                if (!reading.targets.isEmpty() && !reading.handlers.isEmpty()) {
                    // A handler gets the stub's arguments too, boxed ones among them, and need not name Throwable.
                    throw reading.notCovered("an exception handler on a stub without an object: " + site);
                }
                upcalls.add(
                        new Upcall(site, List.of(), List.copyOf(reading.handlers), List.copyOf(reading.targets), null));
            }
        }
        return List.copyOf(upcalls);
    }

    /** The objects a method binds to handles. */
    private static List<Upcall> bindings(final JMethod method, final HandleFields fields) {
        final Reading reading = new Reading(method);
        final List<Upcall> upcalls = new ArrayList<>();
        for (final Invoke site : method.getIR().invokes(false).toList()) {
            final String owner = site.getMethodRef().getDeclaringClass().getName();
            final String name = site.getMethodRef().getName();
            if (binds(owner, name)) {
                final boolean inserts = name.equals("insertArguments");
                final List<Var> objects = inserts
                        ? reading.stored(site.getInvokeExp().getArg(2))
                        : List.of(site.getInvokeExp().getArg(0));
                final Leading leading =
                        inserts ? null : fields.leading(method, ((InvokeInstanceExp) site.getInvokeExp()).getBase());
                upcalls.add(new Upcall(site, objects, List.of(), List.of(), leading));
            }
        }
        return List.copyOf(upcalls);
    }

    /**
     * A {@code putfield} instruction into a field of type {@code MethodHandle}.
     *
     * @param owner the internal name of the class the instruction names
     * @param writer the key of the method that holds it
     */
    private record FieldWrite(String owner, String writer) {}

    /**
     * The leading parameter type of a handle that a method reads from a field, proved from the class files and the JDK's
     * specification alone. {@code Linker#downcallHandle(FunctionDescriptor, Option...)} gives a handle whose type
     * "features an additional leading parameter of type {@link java.lang.foreign.MemorySegment}" (JDK 25 {@code
     * Linker.java}, the method's javadoc; its overload with an address is specified as that handle {@code
     * .bindTo(address)}), and {@code MethodHandle#bindTo} casts the bound object to the leading parameter type, throwing
     * {@code ClassCastException} otherwise ({@code type.leadingReferenceParameter().cast(x)}). So a handle that only such
     * a call can have made binds memory segments only. The field must be a private final instance field whose single
     * {@code putfield} in all the jars (counted under every class that may name it: its own and the classes below it, or a
     * class the analysis does not hold) is in a constructor of its class and stores the result of that call, and the
     * method must read the handle from that field and from nothing else. Bytecode writes a final field only there (JVMS
     * 6.5 {@code putfield}); its default {@code null} binds nothing. Reflection and {@code Unsafe} may write it too: the
     * proof gives the field ({@link Leading#field}), and the narrowing holds only while the analysis sees no such write
     * ({@link FinalFieldWrites}), or while the object is one no such writer can have ({@link Leading#confined}).
     */
    private static final class HandleFields {

        private final ClassHierarchy hierarchy;
        private final Map<String, List<FieldWrite>> writes;

        private HandleFields(final ClassHierarchy hierarchy, final Map<String, List<FieldWrite>> writes) {
            this.hierarchy = hierarchy;
            this.writes = writes;
        }

        /** The leading type of the handle a method holds in a variable, or null if this reading does not prove it. */
        private @Nullable Leading leading(final JMethod method, final Var handle) {
            final JClass segment = this.hierarchy.getClass(SEGMENT);
            final JField field = this.field(method, handle);
            if (segment == null || field == null || !this.storesDowncallHandle(field)) {
                return null;
            }
            final List<LoadField> reads = definitions(method, handle).stream()
                    .map(LoadField.class::cast)
                    .toList();
            return new Leading(segment.getType(), field, ConfinedReceiver.keeps(this.hierarchy, method, reads));
        }

        /** The private final handle field every definition of a variable reads, or null. */
        private @Nullable JField field(final JMethod method, final Var handle) {
            final List<Stmt> definitions = definitions(method, handle);
            if (definitions.isEmpty() || method.getIR().isParam(handle)) {
                return null;
            }
            final JField read = loaded(definitions);
            return read != null && read.isPrivate() && read.isFinal() && !read.isStatic() ? read : null;
        }

        private static List<Stmt> definitions(final JMethod method, final Var handle) {
            return method.getIR()
                    .stmts()
                    .filter(stmt -> stmt.getDef().filter(handle::equals).isPresent())
                    .toList();
        }

        /** The instance field every one of the definitions loads, or null if one is no such load or loads another. */
        private static @Nullable JField loaded(final List<Stmt> definitions) {
            JField read = null;
            for (final Stmt definition : definitions) {
                if (!(definition instanceof LoadField load) || load.isStatic()) {
                    return null;
                }
                final JField field = load.getFieldRef().resolveNullable();
                if (field == null || (read != null && !read.equals(field))) {
                    return null;
                }
                read = field;
            }
            return read;
        }

        /** Whether the single write of a field stores what {@code downcallHandle(FunctionDescriptor, ...)} returns. */
        private boolean storesDowncallHandle(final JField field) {
            final JClass declaring = field.getDeclaringClass();
            final List<FieldWrite> named = this.writes.getOrDefault(field.getName(), List.of()).stream()
                    .filter(write -> this.mayName(write.owner(), declaring))
                    .toList();
            if (named.size() != 1) {
                return false;
            }
            final JMethod writer = declared(this.hierarchy, named.getFirst().writer());
            if (writer == null
                    || !writer.isConstructor()
                    || !writer.getDeclaringClass().equals(declaring)) {
                return false;
            }
            final List<StoreField> stores = writer.getIR()
                    .stmts()
                    .filter(StoreField.class::isInstance)
                    .map(StoreField.class::cast)
                    .filter(store -> field.equals(store.getFieldRef().resolveNullable()))
                    .toList();
            if (stores.size() != 1) {
                return false;
            }
            final Var value = stores.getFirst().getRValue();
            final List<Stmt> definitions = writer.getIR()
                    .stmts()
                    .filter(stmt -> stmt.getDef().filter(value::equals).isPresent())
                    .toList();
            return definitions.size() == 1
                    && definitions.getFirst() instanceof Invoke invoke
                    && calls(invoke, LINKER, "downcallHandle")
                    && !invoke.getMethodRef().getParameterTypes().isEmpty()
                    && invoke.getMethodRef()
                            .getParameterTypes()
                            .getFirst()
                            .getName()
                            .equals(FUNCTION_DESCRIPTOR);
        }

        /** Whether a {@code putfield} that names a class may write a field of {@code declaring}. */
        private boolean mayName(final String owner, final JClass declaring) {
            final JClass named = this.hierarchy.getClass(owner.replace('/', '.'));
            return named == null || this.hierarchy.isSubclass(declaring, named);
        }
    }

    private static boolean calls(final Invoke invoke, final String owner, final String name) {
        return !invoke.isDynamic()
                && invoke.getMethodRef().getDeclaringClass().getName().equals(owner)
                && invoke.getMethodRef().getName().equals(name);
    }

    /** The reading of one handle. */
    private static final class Reading {

        private final JMethod method;
        private final Set<Var> seen = new HashSet<>();
        private final Set<Var> seenBound = new HashSet<>();
        private final Set<JMethod> handlers = new LinkedHashSet<>();
        private final Set<JMethod> targets = new LinkedHashSet<>();

        private Reading(final JMethod method) {
            this.method = method;
        }

        private NotCoveredException notCovered(final Object what) {
            return new NotCoveredException(NOT_COVERED + what + " in " + this.method.getSignature());
        }

        /** The statements that define a variable; none for a parameter. */
        private List<Stmt> definitions(final Var variable) {
            return this.method
                    .getIR()
                    .stmts()
                    .filter(stmt -> stmt.getDef().filter(variable::equals).isPresent())
                    .toList();
        }

        /** The variables stored in an array the method itself makes. */
        private List<Var> stored(final Var array) {
            if (this.isParameter(array) || !this.definitions(array).stream().allMatch(New.class::isInstance)) {
                throw this.notCovered("the objects bound by insertArguments");
            }
            return array.getStoreArrays().stream().map(StoreArray::getRValue).toList();
        }

        /**
         * Follows a handle back to where the method gets it from.
         *
         * @param bound whether the method binds an object to the handle on the way; a handle the program gives must be,
         *     since what is bound to it elsewhere is not followed
         */
        private void handle(final Var handle, final boolean bound) {
            if (!(bound ? this.seenBound : this.seen).add(handle)) {
                return;
            }
            if (this.isParameter(handle)) {
                throw this.notCovered("a handle that is a parameter");
            }
            for (final Stmt definition : this.definitions(handle)) {
                if (definition instanceof Copy copy) {
                    this.handle(copy.getRValue(), bound);
                } else if (definition instanceof Cast cast) {
                    this.handle(cast.getRValue().getValue(), bound);
                } else if (definition instanceof Invoke invoke && !invoke.isDynamic()) {
                    this.handleOf(invoke, bound);
                } else if (!isNull(definition)) {
                    throw this.notCovered(definition);
                }
            }
        }

        private void handleOf(final Invoke invoke, final boolean bound) {
            final InvokeExp call = invoke.getInvokeExp();
            if (calls(invoke, METHOD_HANDLE, "bindTo")) {
                this.handle(((InvokeInstanceExp) call).getBase(), bound || !isSegment(call.getArg(0)));
            } else if (calls(invoke, METHOD_HANDLES, "insertArguments")) {
                final boolean object = this.stored(call.getArg(2)).stream().anyMatch(stored -> !isSegment(stored));
                this.handle(call.getArg(0), bound || object);
            } else if (calls(invoke, METHOD_HANDLE, "asType")) {
                this.handle(((InvokeInstanceExp) call).getBase(), bound);
            } else if (calls(invoke, METHOD_HANDLES, CATCH_EXCEPTION)) {
                this.handle(call.getArg(0), bound);
                this.handler(call.getArg(2), new HashSet<>());
            } else if (invoke.getMethodRef().getDeclaringClass().getName().startsWith("java.")) {
                this.addTargets(invoke, bound);
            } else if (!bound) {
                throw this.notCovered("no object bound to " + invoke);
            }
        }

        /**
         * Adds the methods a stub of a looked up static method runs; refuses any other combinator or lookup of the JDK,
         * whose target this reading does not know. The methods are those of the constant name in the method's own class,
         * where a static method of a superclass is found too, so every superclass has to be there. (One of an
         * interface is taken as well; the JDK would not find it.) The lookup's type is not read, so none of them may
         * take an object: where that came from is not followed. Another class's initialiser would run with the stub.
         */
        private void addTargets(final Invoke lookup, final boolean bound) {
            final InvokeExp call = lookup.getInvokeExp();
            final JClass own = this.method.getDeclaringClass();
            if (bound
                    || !calls(lookup, LOOKUP, "findStatic")
                    || !(constant(call.getArg(0)) instanceof ClassLiteral owner)
                    || !owner.getTypeValue().equals(own.getType())
                    || !hasAllSuperclasses(own)
                    || !(constant(call.getArg(1)) instanceof StringLiteral name)) {
                throw this.notCovered(lookup);
            }
            final List<JMethod> named = UpcallPlugin.types(own).stream()
                    .flatMap(declaring -> declaring.getDeclaredMethods().stream())
                    .filter(target -> target.isStatic() && target.getName().equals(name.getString()))
                    .toList();
            if (named.isEmpty()
                    || named.stream()
                            .flatMap(target -> target.getParamTypes().stream())
                            .anyMatch(ReferenceType.class::isInstance)) {
                throw this.notCovered(lookup);
            }
            this.targets.addAll(named);
        }

        /** Whether the analysed program holds every superclass: an absent one declares no methods here. */
        private static boolean hasAllSuperclasses(final JClass type) {
            JClass next = type;
            while (next.getSuperClass() != null && !next.isPhantom()) {
                next = next.getSuperClass();
            }
            return !next.isPhantom() && next.getName().equals("java.lang.Object");
        }

        private boolean isParameter(final Var variable) {
            return this.method.getIR().isParam(variable)
                    || variable.equals(this.method.getIR().getThis());
        }

        /** Requires a handler handle to come from the method's class, and adds the class's handler methods. */
        private void handler(final Var handler, final Set<Var> visited) {
            if (!visited.add(handler)) {
                return;
            }
            if (this.isParameter(handler)) {
                throw this.notCovered("an exception handler that is a parameter");
            }
            final JClass own = this.method.getDeclaringClass();
            for (final Stmt definition : this.definitions(handler)) {
                if (definition instanceof Copy copy) {
                    this.handler(copy.getRValue(), visited);
                } else if (definition instanceof Cast cast) {
                    this.handler(cast.getRValue().getValue(), visited);
                } else if (isOwnMember(definition, own)) {
                    this.addHandlers(own);
                } else {
                    throw this.notCovered(definition);
                }
            }
        }

        /** Whether a definition is a call (not dynamic) or a field load of a member the class itself declares. */
        private static boolean isOwnMember(final Stmt definition, final JClass own) {
            return (definition instanceof Invoke invoke
                            && !invoke.isDynamic()
                            && invoke.getMethodRef().getDeclaringClass().equals(own))
                    || (definition instanceof LoadField load
                            && load.getFieldRef().getDeclaringClass().equals(own));
        }

        /**
         * Every method the class looks up by a constant class and name whose first parameter is a throwable. Each handle
         * the class works with must be one of those: a lookup's, one of its own private fields or methods, or what an
         * {@code Optional} of such gives; only the stub's own method may also work with the callback's handle.
         */
        private void addHandlers(final JClass own) {
            for (final JMethod user : own.getDeclaredMethods()) {
                if (user.isAbstract() || user.isNative()) {
                    continue;
                }
                if (!user.equals(this.method) && user.getParamTypes().stream().anyMatch(Reading::isHandle)) {
                    throw this.notCovered("a handle parameter of " + user.getSignature());
                }
                for (final Stmt stmt : user.getIR()) {
                    this.addHandlers(own, new Reading(user), stmt);
                }
            }
            if (this.handlers.isEmpty()) {
                throw this.notCovered("an exception handler of unknown target");
            }
        }

        private void addHandlers(final JClass own, final Reading user, final Stmt stmt) {
            if (stmt instanceof AssignLiteral literal
                    && literal.getRValue() instanceof pascal.taie.ir.exp.MethodHandle) {
                throw user.notCovered(stmt);
            } else if (stmt instanceof Invoke invoke && !invoke.isDynamic()) {
                this.addCalledHandlers(own, user, invoke);
            } else if (this.isRefusedHandle(own, user, stmt)) {
                throw user.notCovered(stmt);
            }
        }

        /** Adds the handlers a lookup call finds; refuses another class's handle in a method other than the stub's. */
        private void addCalledHandlers(final JClass own, final Reading user, final Invoke invoke) {
            final JClass owner = invoke.getMethodRef().getDeclaringClass();
            if (owner.getName().equals(LOOKUP)) {
                this.addLookedUp(invoke);
            } else if (!user.method.equals(this.method)
                    && isHandle(invoke.getMethodRef().getReturnType())
                    && !owner.equals(own)) {
                throw user.notCovered(invoke);
            }
        }

        /** Whether a statement loads a handle from no private field of the class, or casts to a handle no optional gives. */
        private boolean isRefusedHandle(final JClass own, final Reading user, final Stmt stmt) {
            return (stmt instanceof LoadField load
                            && isHandle(load.getFieldRef().getType())
                            && !this.isOwnPrivate(own, load))
                    || (stmt instanceof Cast cast
                            && isHandle(cast.getRValue().getCastType())
                            && !user.isOptionals(cast.getRValue().getValue()));
        }

        private boolean isOwnPrivate(final JClass own, final LoadField load) {
            final JField field = load.getFieldRef().resolveNullable();
            return field != null
                    && field.isPrivate()
                    && field.getDeclaringClass().equals(own);
        }

        /** Whether every definition of a variable is a call of {@code Optional}. */
        private boolean isOptionals(final Var variable) {
            final List<Stmt> definitions = this.definitions(variable);
            return !this.isParameter(variable)
                    && !definitions.isEmpty()
                    && definitions.stream()
                            .allMatch(definition -> definition instanceof Invoke invoke
                                    && !invoke.isDynamic()
                                    && invoke.getMethodRef()
                                            .getDeclaringClass()
                                            .getName()
                                            .equals("java.util.Optional"));
        }

        /** Whether a variable holds memory segments only, which are no objects a callback runs on. */
        private static boolean isSegment(final Var variable) {
            return variable.getType() instanceof ClassType type && isSubclass(type.getJClass(), SEGMENT);
        }

        private static boolean isHandle(final Type type) {
            return type.getName().equals(METHOD_HANDLE);
        }

        private void addLookedUp(final Invoke invoke) {
            final String finder = invoke.getMethodRef().getName();
            if (!looksUp(LOOKUP, finder)) {
                return;
            }
            final InvokeExp call = invoke.getInvokeExp();
            if (!finder.equals("findStatic")
                    || !(constant(call.getArg(0)) instanceof ClassLiteral owner)
                    || !(constant(call.getArg(1)) instanceof StringLiteral name)
                    || !(owner.getTypeValue() instanceof ClassType type)) {
                throw this.notCovered(invoke);
            }
            for (final JMethod target : type.getJClass().getDeclaredMethods()) {
                if (isHandlerMethod(target, name.getString())) {
                    this.handlers.add(target);
                }
            }
        }

        /** Whether a method is a static method of that name whose first parameter is a throwable. */
        private static boolean isHandlerMethod(final JMethod target, final String name) {
            return target.getName().equals(name)
                    && target.isStatic()
                    && target.getParamCount() > 0
                    && isThrowable(target.getParamType(0));
        }

        private static @Nullable Object constant(final Var variable) {
            return variable.isConst() ? variable.getConstValue() : null;
        }

        private static boolean isThrowable(final Object parameter) {
            return parameter instanceof ClassType type && isSubclass(type.getJClass(), THROWABLE);
        }

        private static boolean isSubclass(final JClass type, final String superType) {
            return UpcallPlugin.types(type).stream()
                    .anyMatch(above -> above.getName().equals(superType));
        }

        private static boolean isNull(final Stmt definition) {
            return definition instanceof AssignLiteral literal && literal.getRValue() instanceof NullLiteral;
        }
    }
}
