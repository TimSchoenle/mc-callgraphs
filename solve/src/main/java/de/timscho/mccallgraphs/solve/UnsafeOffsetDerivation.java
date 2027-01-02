package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SimpleVerifier;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;
import pascal.taie.config.JdkImage;

/**
 * The fields column of the rows of {@link UnsafeOffsetUses#LIST} marked {@value UnsafeOffsetUses#DERIVED}, derived from
 * the bytecode of the analysed jars and the analysed JDK ({@link AnalysedJdk}, which the run requires to be the client's
 * Java). A marked row's method is a root: for each of its {@code objectFieldOffset(Field)} calls the
 * {@code Field} argument is followed back through the bytecode (ASM {@link SourceInterpreter} for the producers,
 * {@link SimpleVerifier} for the static types):
 *
 * <ul>
 *   <li>{@code Class#getDeclaredField(name)}: a class constant (or {@code Class.forName} of a constant) and a constant
 *       name give {@code owner#name}, dropped when the owner is a class of the jars that does not declare the name (the
 *       lookup throws), a stop when it is a JDK class that does not; a class that is no constant gives
 *       {@code *#name}; {@code Class#getField(name)} gives {@code *#name};
 *   <li>an element of {@code Class#getDeclaredFields()} (also returned by a static helper of its parameter) gives
 *       {@code T+#*}, T the class or, for {@code getClass()} of a value, its static type ({@code getSuperclass()} stays
 *       in T+);
 *   <li>a parameter: every call of the method in the jars, the method then takes its callers ({@value
 *       UnsafeOffsetUses#CALLERS}) and every caller must be a row;
 *   <li>{@code AccessController.doPrivileged(new X(..))}: the returns of {@code X#run()} (X's run must be a row), a
 *       returned value whose static type cannot be a {@code Field} dropped.
 * </ul>
 *
 * Anything else stops the derivation: an unknown producer, a method that may be overridden or is referred to by a
 * method handle, a root without such a call. Each class is read from its first jar; the classes of every method the
 * derivation reads or names must be in one jar only ({@link #copied}).
 */
final class UnsafeOffsetDerivation {

    private static final String FIELD = "java/lang/reflect/Field";
    private static final String CLASS = "java/lang/Class";
    private static final String OBJECT = "java/lang/Object";
    private static final String CLASS_FILE = ".class";
    private static final String FIELD_OFFSET = "objectFieldOffset";
    private static final String FIELD_OFFSET_DESCRIPTOR = "(Ljava/lang/reflect/Field;)J";
    private static final List<String> OWNERS = List.of("sun/misc/Unsafe", "jdk/internal/misc/Unsafe");
    private static final String GET_DECLARED_FIELD =
            CLASS + "#getDeclaredField(Ljava/lang/String;)Ljava/lang/reflect/Field;";
    private static final String GET_FIELD = CLASS + "#getField(Ljava/lang/String;)Ljava/lang/reflect/Field;";
    private static final String GET_DECLARED_FIELDS = CLASS + "#getDeclaredFields()[Ljava/lang/reflect/Field;";
    private static final String GET_SUPERCLASS = CLASS + "#getSuperclass()Ljava/lang/Class;";
    private static final String FOR_NAME = CLASS + "#forName(Ljava/lang/String;)Ljava/lang/Class;";
    private static final String DO_PRIVILEGED =
            "java/security/AccessController#doPrivileged(Ljava/security/PrivilegedAction;)Ljava/lang/Object;";
    private static final String INVOKE =
            "java/lang/reflect/Method#invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String RUN = "#run()Ljava/lang/Object;";

    /** Each class file of the jars as ISO-8859-1 text (exact for the bytes), the first jar's copy. */
    private final Map<String, String> classes = new LinkedHashMap<>();

    /** The classes that are in more than one jar. */
    private final Set<String> copied = new HashSet<>();

    private final Map<String, ClassNode> nodes = new HashMap<>();
    private final Set<String> absent = new HashSet<>();
    private final JdkImage jrt = AnalysedJdk.image();
    private @Nullable List<Path> modules;

    private final Set<String> callers = new LinkedHashSet<>();
    private final Set<String> pinned = new LinkedHashSet<>();
    private final Set<String> watched = new LinkedHashSet<>();
    private final Set<String> active = new HashSet<>();

    /**
     * What the derivation gives.
     *
     * @param fields the field tokens of each root, sorted
     * @param callers the methods whose callers must be rows ({@value UnsafeOffsetUses#CALLERS})
     * @param watched the methods with no offset site of their own whose code the fields rely on (a helper or a
     *     privileged action): each must be a row with the last column
     * @param pinned every method that must be a row: the callers of the methods of {@code callers} and the watched ones
     */
    record Derivation(Map<String, Set<String>> fields, Set<String> callers, Set<String> watched, Set<String> pinned) {}

    /** The classes a {@code Class} value may be: exactly, with their subclasses (trees), or unknown. */
    private record Classes(Set<String> exact, Set<String> trees, boolean unknown) {
        private static Classes none() {
            return new Classes(new LinkedHashSet<>(), new LinkedHashSet<>(), false);
        }
    }

    /** A method's code with its frames (null in dead code), indexed by instruction. */
    private static final class Code {

        private final ClassNode owner;
        private final MethodNode method;
        private final @Nullable Frame<SourceValue>[] sources;
        private final @Nullable Frame<BasicValue>[] types;

        private Code(
                final ClassNode owner,
                final MethodNode method,
                final @Nullable Frame<SourceValue>[] sources,
                final @Nullable Frame<BasicValue>[] types) {
            this.owner = owner;
            this.method = method;
            this.sources = sources;
            this.types = types;
        }

        private String key() {
            return this.owner.name + "#" + this.method.name + this.method.desc;
        }
    }

    /**
     * Reads the class files of the jars.
     *
     * @param client the client's jar, as the analysis reads it
     * @param libraries the libraries' jars, as the analysis reads them
     * @throws IOException if a jar cannot be read
     */
    UnsafeOffsetDerivation(final Path client, final List<Path> libraries) throws IOException {
        this.load(client);
        for (final Path jar : libraries) {
            this.load(jar);
        }
    }

    /**
     * Derives the fields of the roots, and the methods they rest on.
     *
     * @param roots the keys of the root methods
     * @return the derivation
     * @throws IllegalStateException if the derivation stops, with the reason
     */
    Derivation derive(final Set<String> roots) {
        final Map<String, Set<String>> fields = new LinkedHashMap<>();
        for (final String root : roots) {
            fields.put(root, this.root(root));
        }
        final Set<String> read = new LinkedHashSet<>(roots);
        read.addAll(this.callers);
        read.addAll(this.pinned);
        for (final String key : read) {
            final String owner = key.substring(0, key.indexOf('#'));
            if (this.copied.contains(owner)) {
                throw new IllegalStateException("a second copy of " + owner + " in the jars, whose code " + key
                        + " the derivation did not read");
            }
        }
        return new Derivation(fields, Set.copyOf(this.callers), Set.copyOf(this.watched), Set.copyOf(this.pinned));
    }

    private void load(final Path jar) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (final ZipEntry entry : zip.stream().toList()) {
                final String name = entry.getName();
                if (name.endsWith(CLASS_FILE) && !name.startsWith("META-INF/")) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        final String type = name.substring(0, name.length() - CLASS_FILE.length());
                        final String text = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
                        if (this.classes.putIfAbsent(type, text) != null) {
                            this.copied.add(type);
                        }
                    }
                }
            }
        }
    }

    /** The class node of a type of the jars or the analysed JDK; null if there is none. */
    private @Nullable ClassNode node(final String type) {
        final ClassNode known = this.nodes.get(type);
        if (known != null || this.absent.contains(type)) {
            return known;
        }
        final String text = this.classes.get(type);
        final byte @Nullable [] data = text != null ? text.getBytes(StandardCharsets.ISO_8859_1) : this.jdkBytes(type);
        if (data == null) {
            this.absent.add(type);
            return null;
        }
        final ClassNode node = new ClassNode();
        new ClassReader(data).accept(node, ClassReader.SKIP_FRAMES);
        this.nodes.put(type, node);
        return node;
    }

    private byte @Nullable [] jdkBytes(final String type) {
        try {
            List<Path> listed = this.modules;
            if (listed == null) {
                try (Stream<Path> stream = Files.list(this.jrt.getPath("/modules"))) {
                    listed = stream.toList();
                }
                this.modules = listed;
            }
            for (final Path module : listed) {
                final Path file = module.resolve(type + CLASS_FILE);
                if (Files.exists(file)) {
                    return Files.readAllBytes(file);
                }
            }
            return null;
        } catch (final IOException e) {
            throw new UncheckedIOException("the runtime image cannot be read", e);
        }
    }

    private ClassNode require(final String type) {
        final ClassNode node = this.node(type);
        if (node == null) {
            throw new IllegalStateException("no class " + type);
        }
        return node;
    }

    private boolean isInterface(final String type) {
        return (this.require(type).access & Opcodes.ACC_INTERFACE) != 0;
    }

    private Code code(final String key) {
        final int hash = key.indexOf('#');
        final int paren = key.indexOf('(');
        final ClassNode owner = this.require(key.substring(0, hash));
        for (final MethodNode method : owner.methods) {
            if (method.name.equals(key.substring(hash + 1, paren)) && method.desc.equals(key.substring(paren))) {
                return this.code(owner, method);
            }
        }
        throw new IllegalStateException("no method " + key);
    }

    private Code code(final ClassNode owner, final MethodNode method) {
        try {
            final Frame<SourceValue>[] sources = new Analyzer<>(new SourceInterpreter()).analyze(owner.name, method);
            final Type superType = owner.superName == null ? null : Type.getObjectType(owner.superName);
            final List<Type> interfaces =
                    owner.interfaces.stream().map(Type::getObjectType).toList();
            final Frame<BasicValue>[] types = new Analyzer<>(new Verifier(
                            Type.getObjectType(owner.name),
                            superType,
                            interfaces,
                            (owner.access & Opcodes.ACC_INTERFACE) != 0))
                    .analyze(owner.name, method);
            return new Code(owner, method, sources, types);
        } catch (final AnalyzerException e) {
            throw new IllegalStateException(
                    "the code of " + owner.name + "#" + method.name + method.desc + " cannot be analysed: " + e, e);
        }
    }

    /** {@link SimpleVerifier} on the jars and the analysed JDK. */
    private final class Verifier extends SimpleVerifier {

        private Verifier(
                final Type current,
                final @Nullable Type superType,
                final List<Type> interfaces,
                final boolean isInterface) {
            super(Opcodes.ASM9, current, superType, interfaces, isInterface);
        }

        @Override
        protected boolean isInterface(final Type type) {
            final ClassNode node =
                    type.getSort() == Type.OBJECT ? UnsafeOffsetDerivation.this.node(type.getInternalName()) : null;
            return node != null && (node.access & Opcodes.ACC_INTERFACE) != 0;
        }

        @Override
        protected @Nullable Type getSuperClass(final Type type) {
            if (type.getSort() != Type.OBJECT) {
                return Type.getObjectType(OBJECT);
            }
            final ClassNode node = UnsafeOffsetDerivation.this.node(type.getInternalName());
            if (node == null) {
                // A class missing from the jars and the JDK: its values merge to Object, the widest static type.
                return type.getInternalName().equals(OBJECT) ? null : Type.getObjectType(OBJECT);
            }
            return node.superName == null ? null : Type.getObjectType(node.superName);
        }

        @Override
        protected boolean isAssignableFrom(final Type type1, final Type type2) {
            if (type1.equals(type2) || type1.getInternalName().equals(OBJECT)) {
                return true;
            }
            if (type1.getSort() == Type.ARRAY || type2.getSort() == Type.ARRAY) {
                return this.isArrayAssignableFrom(type1, type2);
            }
            if (this.isInterface(type1)) {
                return true;
            }
            for (Type type = type2; type != null; type = this.getSuperClass(type)) {
                if (type.equals(type1)) {
                    return true;
                }
            }
            return false;
        }

        /** {@link #isAssignableFrom} when one of the types is an array. */
        private boolean isArrayAssignableFrom(final Type type1, final Type type2) {
            if (type1.getSort() != Type.ARRAY
                    || type2.getSort() != Type.ARRAY
                    || type1.getDimensions() != type2.getDimensions()) {
                return false;
            }
            final Type element1 = type1.getElementType();
            final Type element2 = type2.getElementType();
            if (element1.getSort() != Type.OBJECT || element2.getSort() != Type.OBJECT) {
                return element1.equals(element2);
            }
            return this.isAssignableFrom(element1, element2);
        }
    }

    /** The field tokens of the {@code Field} argument of every {@code objectFieldOffset(Field)} call in a root. */
    private Set<String> root(final String key) {
        final Code code = this.code(key);
        final Set<String> tokens = new TreeSet<>();
        int calls = 0;
        for (int index = 0; index < code.method.instructions.size(); index++) {
            if (code.method.instructions.get(index) instanceof MethodInsnNode call
                    && call.name.equals(FIELD_OFFSET)
                    && call.desc.equals(FIELD_OFFSET_DESCRIPTOR)
                    && OWNERS.contains(call.owner)) {
                calls++;
                tokens.addAll(this.fields(code, index, 0));
            }
        }
        if (calls == 0) {
            throw new IllegalStateException("no objectFieldOffset(Field) in " + key);
        }
        return tokens;
    }

    /** The frame of the sources before an instruction; a stop where no value reaches it. */
    private static Frame<SourceValue> sources(final Code code, final int index) {
        final Frame<SourceValue> frame = code.sources[index];
        if (frame == null) {
            throw new IllegalStateException("dead code at " + index + " in " + code.key());
        }
        return frame;
    }

    /** The producers of a stack value before an instruction, {@code fromTop} 0 the top; none in dead code. */
    private static List<Integer> producers(final Code code, final int index, final int fromTop) {
        final Frame<SourceValue> frame = code.sources[index];
        if (frame == null) {
            return List.of();
        }
        final SourceValue value = frame.getStack(frame.getStackSize() - 1 - fromTop);
        return value.insns.stream()
                .map(insn -> code.method.instructions.indexOf(insn))
                .sorted()
                .toList();
    }

    /** The static type of a stack value before an instruction. */
    private static Type staticType(final Code code, final int index, final int fromTop) {
        final Frame<BasicValue> frame = code.types[index];
        if (frame == null) {
            throw new IllegalStateException("dead code at " + index + " in " + code.key());
        }
        final Type type = frame.getStack(frame.getStackSize() - 1 - fromTop).getType();
        if (type == null) {
            throw new IllegalStateException("a value without a type at " + index + " in " + code.key());
        }
        return type;
    }

    /** The local slots of the receiver and the parameters. */
    private static int parameterSlots(final Code code) {
        int slots = (code.method.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        for (final Type argument : Type.getArgumentTypes(code.method.desc)) {
            slots += argument.getSize();
        }
        return slots;
    }

    /** The parameter index of a parameter slot, or -1 for {@code this}. */
    private static int parameter(final Code code, final int slot) {
        int next = (code.method.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        if (next == 1 && slot == 0) {
            return -1;
        }
        final Type[] arguments = Type.getArgumentTypes(code.method.desc);
        for (int parameter = 0; parameter < arguments.length; parameter++) {
            if (next == slot) {
                return parameter;
            }
            next += arguments[parameter].getSize();
        }
        throw new IllegalStateException("slot " + slot + " is no parameter of " + code.key());
    }

    /**
     * The value producers behind a producer, through {@code DUP}, {@code ALOAD} of stored locals and
     * {@code CHECKCAST}: the instruction indices that make a value, and, as a negative number {@code -1 - p},
     * parameter p.
     */
    private List<Integer> origins(final Code code, final int producer) {
        return this.origins(code, producer, new HashSet<>());
    }

    private List<Integer> origins(final Code code, final int producer, final Set<Integer> stores) {
        final AbstractInsnNode insn = code.method.instructions.get(producer);
        final List<Integer> origins = new ArrayList<>();
        if (insn.getOpcode() == Opcodes.DUP || insn.getOpcode() == Opcodes.CHECKCAST) {
            for (final int inner : producers(code, producer, 0)) {
                origins.addAll(this.origins(code, inner, stores));
            }
        } else if (insn instanceof VarInsnNode load && insn.getOpcode() == Opcodes.ALOAD) {
            origins.addAll(this.localOrigins(code, producer, load.var, stores));
        } else {
            origins.add(producer);
        }
        return origins;
    }

    /** {@link #origins} of a load of a local slot. */
    private List<Integer> localOrigins(final Code code, final int producer, final int slot, final Set<Integer> stores) {
        final List<Integer> origins = new ArrayList<>();
        final SourceValue local = sources(code, producer).getLocal(slot);
        // A parameter slot keeps the parameter on a path without a store, which SourceInterpreter's merge does not
        // show once a store reaches the load: every parameter slot counts the parameter too.
        if (slot < parameterSlots(code)) {
            final int parameter = parameter(code, slot);
            if (parameter < 0) {
                throw new IllegalStateException("a value from this in " + code.key());
            }
            origins.add(-1 - parameter);
        } else if (local.insns.isEmpty()) {
            throw new IllegalStateException("a local without a store at " + producer + " in " + code.key());
        }
        for (final AbstractInsnNode store : local.insns) {
            final int storeIndex = code.method.instructions.indexOf(store);
            if (stores.add(storeIndex)) {
                for (final int inner : producers(code, storeIndex, 0)) {
                    origins.addAll(this.origins(code, inner, stores));
                }
            }
        }
        return origins;
    }

    /**
     * The calls of a method in the jars, which must be static, private or a constructor and have no method handle;
     * marks it as taking its callers and pins each caller.
     *
     * @param callee the method
     * @param callerCodes receives the code of each calling method
     * @return per call, the index of its method in {@code callerCodes} and the index of its instruction
     */
    private List<int[]> callSites(final Code callee, final List<Code> callerCodes) {
        final String key = callee.key();
        if ((callee.method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) == 0
                && !callee.method.name.equals("<init>")) {
            throw new IllegalStateException(key + " may be overridden");
        }
        this.callers.add(key);
        final List<int[]> sites = new ArrayList<>();
        for (final Map.Entry<String, String> entry : this.classes.entrySet()) {
            // A call or a method handle of the method holds its name in the class file's constants.
            if (!entry.getValue().contains(callee.method.name)) {
                continue;
            }
            final ClassNode node = this.require(entry.getKey());
            for (final MethodNode method : node.methods) {
                this.addCallSites(key, node, method, callerCodes, sites);
            }
        }
        return sites;
    }

    /** {@link #callSites} in one method: adds its code and its calls of the method of a key, and pins it. */
    private void addCallSites(
            final String key,
            final ClassNode node,
            final MethodNode method,
            final List<Code> callerCodes,
            final List<int[]> sites) {
        @Nullable Code code = null;
        for (int index = 0; index < method.instructions.size(); index++) {
            final AbstractInsnNode insn = method.instructions.get(index);
            if (insn instanceof MethodInsnNode call && this.reaches(call.owner, call.name + call.desc, key)) {
                if (code == null) {
                    code = this.code(node, method);
                    callerCodes.add(code);
                }
                sites.add(new int[] {callerCodes.size() - 1, index});
            }
            if (refersByHandle(insn, key)) {
                throw new IllegalStateException(
                        "a method handle of " + key + " in " + node.name + "#" + method.name + method.desc);
            }
        }
        if (code != null) {
            this.pinned.add(code.key());
        }
    }

    /**
     * Whether a call that names an owner and a member resolves to the method of a key: same member, and the owner is
     * the declaring class or a subclass of it that does not declare that member itself (resolution walks up the
     * superclasses and stops at the first declaration). A class missing from the jars and the JDK counts as reaching
     * it.
     */
    private boolean reaches(final String owner, final String member, final String key) {
        if (!key.endsWith("#" + member)) {
            return false;
        }
        final String declaring = key.substring(0, key.indexOf('#'));
        for (String type = owner; type != null; ) {
            if (type.equals(declaring)) {
                return true;
            }
            final ClassNode node = this.node(type);
            if (node == null) {
                return true;
            }
            if (node.methods.stream().anyMatch(method -> member.equals(method.name + method.desc))) {
                return false;
            }
            type = node.superName;
        }
        return false;
    }

    private static boolean refersByHandle(final AbstractInsnNode insn, final String key) {
        final List<Object> constants = new ArrayList<>();
        if (insn instanceof LdcInsnNode ldc) {
            constants.add(ldc.cst);
        } else if (insn instanceof InvokeDynamicInsnNode indy) {
            constants.add(indy.bsm);
            constants.addAll(List.of(indy.bsmArgs));
        }
        for (int index = 0; index < constants.size(); index++) {
            final Object constant = constants.get(index);
            if (constant instanceof Handle handle && key.endsWith("#" + handle.getName() + handle.getDesc())) {
                return true;
            }
            if (constant instanceof ConstantDynamic dynamic) {
                constants.add(dynamic.getBootstrapMethod());
                for (int argument = 0; argument < dynamic.getBootstrapMethodArgumentCount(); argument++) {
                    constants.add(dynamic.getBootstrapMethodArgument(argument));
                }
            }
        }
        return false;
    }

    /** The stack position, from the top, of argument p of a call to a method of that descriptor. */
    private static int argumentFromTop(final String descriptor, final int parameter) {
        return Type.getArgumentTypes(descriptor).length - 1 - parameter;
    }

    /** The field tokens of a {@code Field} value on the stack before an instruction. */
    private Set<String> fields(final Code code, final int index, final int fromTop) {
        final Set<String> tokens = new TreeSet<>();
        for (final int producer : producers(code, index, fromTop)) {
            for (final int origin : this.origins(code, producer)) {
                tokens.addAll(this.fieldsOf(code, origin));
            }
        }
        return tokens;
    }

    private Set<String> fieldsOf(final Code code, final int origin) {
        if (origin < 0) {
            final List<Code> callerCodes = new ArrayList<>();
            final Set<String> tokens = new TreeSet<>();
            for (final int[] site : this.callSites(code, callerCodes)) {
                tokens.addAll(
                        this.fields(callerCodes.get(site[0]), site[1], argumentFromTop(code.method.desc, -1 - origin)));
            }
            return tokens;
        }
        final AbstractInsnNode insn = code.method.instructions.get(origin);
        if (insn.getOpcode() == Opcodes.ACONST_NULL) {
            return Set.of();
        }
        if (insn instanceof MethodInsnNode call) {
            final String target = call.owner + "#" + call.name + call.desc;
            if (target.equals(GET_DECLARED_FIELD)) {
                return this.declaredField(code, origin);
            }
            if (target.equals(GET_FIELD)) {
                final Set<String> tokens = new TreeSet<>();
                this.strings(code, origin, 0).forEach(name -> tokens.add("*#" + name));
                return tokens;
            }
            if (target.equals(DO_PRIVILEGED)) {
                return this.privileged(code, origin);
            }
        }
        if (insn.getOpcode() == Opcodes.AALOAD) {
            return this.elementFields(code, origin);
        }
        throw new IllegalStateException("a Field from " + describe(insn) + " at " + origin + " in " + code.key());
    }

    /** The field tokens of an element an {@code AALOAD} reads from a {@code Field[]}. */
    private Set<String> elementFields(final Code code, final int load) {
        final Set<String> tokens = new TreeSet<>();
        for (final int array : producers(code, load, 1)) {
            for (final int arrayOrigin : this.origins(code, array)) {
                tokens.addAll(this.declaredFields(code, arrayOrigin));
            }
        }
        return tokens;
    }

    private Set<String> declaredField(final Code code, final int call) {
        final Set<String> names = this.strings(code, call, 0);
        final Classes owners = this.classes(code, call, 1);
        final Set<String> tokens = new TreeSet<>();
        for (final String name : names) {
            if (owners.unknown() || !owners.trees().isEmpty()) {
                tokens.add("*#" + name);
            }
            for (final String owner : owners.exact()) {
                if (declares(this.require(owner), name)) {
                    tokens.add(owner.replace('/', '.') + "#" + name);
                } else if (!this.classes.containsKey(owner)) {
                    throw new IllegalStateException(
                            owner + " declares no " + name + " in the analysed JDK, in " + code.key());
                }
                // A class of the jars that does not declare the name: getDeclaredField throws, no offset.
            }
        }
        return tokens;
    }

    private static boolean declares(final ClassNode node, final String name) {
        for (final FieldNode field : node.fields) {
            if (field.name.equals(name)) {
                return true;
            }
        }
        return false;
    }

    private Set<String> declaredFields(final Code code, final int origin) {
        final AbstractInsnNode insn = code.method.instructions.get(origin);
        if (insn instanceof MethodInsnNode call
                && (call.owner + "#" + call.name + call.desc).equals(GET_DECLARED_FIELDS)) {
            final Classes owners = this.classes(code, origin, 0);
            if (owners.unknown()) {
                throw new IllegalStateException("getDeclaredFields of an unknown class in " + code.key());
            }
            return trees(owners);
        }
        if (insn instanceof MethodInsnNode call
                && call.getOpcode() == Opcodes.INVOKESTATIC
                && call.desc.endsWith(")[Ljava/lang/reflect/Field;")) {
            return this.helperFields(code, origin, call);
        }
        throw new IllegalStateException("a Field[] from " + describe(insn) + " in " + code.key());
    }

    /** The tokens {@code T+#*} of the exact classes and the trees of a value. */
    private static Set<String> trees(final Classes owners) {
        final Set<String> tokens = new TreeSet<>();
        owners.exact().forEach(owner -> tokens.add(owner.replace('/', '.') + "+#*"));
        owners.trees().forEach(owner -> tokens.add(owner.replace('/', '.') + "+#*"));
        return tokens;
    }

    /**
     * The fields of a static helper's returned array, for one call: each return must be {@code getDeclaredFields()}
     * of a parameter, whose classes are those this call passes (the helper's other callers do not reach this call's
     * result at run time). The helper is watched.
     */
    private Set<String> helperFields(final Code code, final int callIndex, final MethodInsnNode call) {
        final Code helper = this.code(call.owner + "#" + call.name + call.desc);
        this.pinned.add(helper.key());
        this.watched.add(helper.key());
        final Set<String> tokens = new TreeSet<>();
        for (int index = 0; index < helper.method.instructions.size(); index++) {
            if (helper.method.instructions.get(index).getOpcode() == Opcodes.ARETURN && helper.types[index] != null) {
                for (final int producer : producers(helper, index, 0)) {
                    for (final int origin : this.origins(helper, producer)) {
                        tokens.addAll(this.returnedTrees(code, callIndex, call, helper, origin));
                    }
                }
            }
        }
        return tokens;
    }

    /**
     * {@link #helperFields} of one origin of a returned value: it must be {@code getDeclaredFields()} of a parameter,
     * whose classes are those the call passes.
     */
    private Set<String> returnedTrees(
            final Code code, final int callIndex, final MethodInsnNode call, final Code helper, final int origin) {
        final AbstractInsnNode insn = helper.method.instructions.get(Math.max(origin, 0));
        if (origin < 0
                || !(insn instanceof MethodInsnNode lookup)
                || !(lookup.owner + "#" + lookup.name + lookup.desc).equals(GET_DECLARED_FIELDS)) {
            throw new IllegalStateException("a helper's Field[] from " + describe(insn) + " in " + helper.key());
        }
        final Classes owners = Classes.none();
        for (final int receiver : producers(helper, origin, 0)) {
            for (final int parameter : this.origins(helper, receiver)) {
                if (parameter >= 0) {
                    throw new IllegalStateException("a helper's lookup of no parameter in " + helper.key());
                }
                final Classes passed = this.classes(code, callIndex, argumentFromTop(call.desc, -1 - parameter));
                if (passed.unknown()) {
                    throw new IllegalStateException("getDeclaredFields of an unknown class in " + code.key());
                }
                owners.exact().addAll(passed.exact());
                owners.trees().addAll(passed.trees());
            }
        }
        return trees(owners);
    }

    private Set<String> privileged(final Code code, final int call) {
        final Set<String> tokens = new TreeSet<>();
        for (final int producer : producers(code, call, 0)) {
            for (final int origin : this.origins(code, producer)) {
                final AbstractInsnNode insn = code.method.instructions.get(Math.max(origin, 0));
                if (origin < 0 || !(insn instanceof TypeInsnNode created) || insn.getOpcode() != Opcodes.NEW) {
                    throw new IllegalStateException("doPrivileged of no new action in " + code.key());
                }
                final Code run = this.code(created.desc + RUN);
                this.pinned.add(run.key());
                this.watched.add(run.key());
                for (int index = 0; index < run.method.instructions.size(); index++) {
                    if (run.method.instructions.get(index).getOpcode() == Opcodes.ARETURN && run.types[index] != null) {
                        if (!this.cannotBeField(staticType(run, index, 0))) {
                            tokens.addAll(this.fields(run, index, 0));
                        }
                    }
                }
            }
        }
        return tokens;
    }

    /** Whether a value of a static type is never a {@code Field}: a class that is neither Field nor a superclass. */
    private boolean cannotBeField(final Type type) {
        if (type.getSort() != Type.OBJECT || type.getInternalName().equals("null")) {
            return true;
        }
        if (this.isInterface(type.getInternalName())) {
            return false;
        }
        for (String name = FIELD; name != null; name = this.require(name).superName) {
            if (name.equals(type.getInternalName())) {
                return false;
            }
        }
        return true;
    }

    /** The constant strings a {@code String} value may be; a stop at any other. */
    private Set<String> strings(final Code code, final int index, final int fromTop) {
        final Set<String> strings = new TreeSet<>();
        for (final int producer : producers(code, index, fromTop)) {
            for (final int origin : this.origins(code, producer)) {
                if (origin < 0) {
                    final List<Code> callerCodes = new ArrayList<>();
                    for (final int[] site : this.callSites(code, callerCodes)) {
                        strings.addAll(this.strings(
                                callerCodes.get(site[0]), site[1], argumentFromTop(code.method.desc, -1 - origin)));
                    }
                } else if (code.method.instructions.get(origin) instanceof LdcInsnNode ldc
                        && ldc.cst instanceof String text) {
                    strings.add(text);
                } else {
                    throw new IllegalStateException(
                            "a name from " + describe(code.method.instructions.get(origin)) + " in " + code.key());
                }
            }
        }
        return strings;
    }

    /** The classes a {@code Class} value may be. */
    private Classes classes(final Code code, final int index, final int fromTop) {
        final Classes found = Classes.none();
        boolean unknown = false;
        for (final int producer : producers(code, index, fromTop)) {
            for (final int origin : this.origins(code, producer)) {
                final Classes one = this.classesOf(code, origin);
                unknown |= one.unknown();
                found.exact().addAll(one.exact());
                found.trees().addAll(one.trees());
            }
        }
        return new Classes(found.exact(), found.trees(), unknown);
    }

    private Classes classesOf(final Code code, final int origin) {
        if (origin < 0) {
            return this.callerClasses(code, -1 - origin);
        }
        final AbstractInsnNode insn = code.method.instructions.get(origin);
        if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof Type type && type.getSort() == Type.OBJECT) {
            return new Classes(new LinkedHashSet<>(Set.of(type.getInternalName())), new LinkedHashSet<>(), false);
        }
        final String target = target(insn);
        if (target.endsWith("#getClass()Ljava/lang/Class;")) {
            final Set<String> types = this.types(code, origin, 0);
            return types == null
                    ? new Classes(new LinkedHashSet<>(), new LinkedHashSet<>(), true)
                    : new Classes(new LinkedHashSet<>(), new LinkedHashSet<>(types), false);
        }
        if (target.equals(GET_SUPERCLASS)) {
            return this.superclasses(code, origin);
        }
        if (target.equals(FOR_NAME)) {
            final Set<String> exact = new LinkedHashSet<>();
            this.strings(code, origin, 0).forEach(name -> exact.add(name.replace('.', '/')));
            return new Classes(exact, new LinkedHashSet<>(), false);
        }
        return new Classes(new LinkedHashSet<>(), new LinkedHashSet<>(), true);
    }

    /** The classes a parameter of a method may be: those every call of the method in the jars passes. */
    private Classes callerClasses(final Code code, final int parameter) {
        final List<Code> callerCodes = new ArrayList<>();
        final Classes found = Classes.none();
        boolean unknown = false;
        for (final int[] site : this.callSites(code, callerCodes)) {
            final Classes one =
                    this.classes(callerCodes.get(site[0]), site[1], argumentFromTop(code.method.desc, parameter));
            unknown |= one.unknown();
            found.exact().addAll(one.exact());
            found.trees().addAll(one.trees());
        }
        return new Classes(found.exact(), found.trees(), unknown);
    }

    /** The classes {@code Class#getSuperclass()} may give at an instruction: the trees of its receiver's classes. */
    private Classes superclasses(final Code code, final int call) {
        // A loop (type = type.getSuperclass()) meets this call again: the superclass of a class of T+ is in T+, so the
        // inner visit adds nothing.
        final String at = code.key() + "@" + call;
        if (!this.active.add(at)) {
            return Classes.none();
        }
        final Classes receiver = this.classes(code, call, 0);
        this.active.remove(at);
        final Set<String> trees = new LinkedHashSet<>(receiver.trees());
        trees.addAll(receiver.exact());
        return new Classes(new LinkedHashSet<>(), trees, receiver.unknown());
    }

    /** The static classes (no interface, no Object) a value may be an instance of a subclass of; null when unknown. */
    private @Nullable Set<String> types(final Code code, final int index, final int fromTop) {
        final Type type = staticType(code, index, fromTop);
        if (type.getSort() == Type.OBJECT
                && !type.getInternalName().equals(OBJECT)
                && !this.isInterface(type.getInternalName())) {
            return new LinkedHashSet<>(Set.of(type.getInternalName()));
        }
        final Set<String> types = new LinkedHashSet<>();
        for (final int producer : producers(code, index, fromTop)) {
            for (final int origin : this.origins(code, producer)) {
                if (origin >= 0) {
                    final Set<String> returned = this.reflectiveReturnTypes(code, origin);
                    if (returned == null) {
                        return null;
                    }
                    types.addAll(returned);
                    continue;
                }
                final List<Code> callerCodes = new ArrayList<>();
                for (final int[] site : this.callSites(code, callerCodes)) {
                    final Set<String> one = this.types(
                            callerCodes.get(site[0]), site[1], argumentFromTop(code.method.desc, -1 - origin));
                    if (one == null) {
                        return null;
                    }
                    types.addAll(one);
                }
            }
        }
        return types;
    }

    /**
     * The declared return classes of a reflective call {@code Method#invoke} whose {@code Method} is
     * {@code getMethod} or {@code getDeclaredMethod} of a constant class and a constant name: the result is an
     * instance of the return type of the method found (every method of that name the class declares). Null unless
     * every such return type is a class.
     */
    private @Nullable Set<String> reflectiveReturnTypes(final Code code, final int origin) {
        if (!(code.method.instructions.get(origin) instanceof MethodInsnNode invoke)
                || !(invoke.owner + "#" + invoke.name + invoke.desc).equals(INVOKE)) {
            return null;
        }
        final Set<String> types = new LinkedHashSet<>();
        for (final int producer : producers(code, origin, 2)) {
            for (final int lookup : this.origins(code, producer)) {
                final Set<String> returned = this.lookupReturnTypes(code, lookup);
                if (returned == null) {
                    return null;
                }
                types.addAll(returned);
            }
        }
        return types;
    }

    /**
     * {@link #reflectiveReturnTypes} of one origin of the {@code Method}: a {@code getMethod} or
     * {@code getDeclaredMethod} of constant classes and names; null otherwise or unless every return type is a class.
     */
    private @Nullable Set<String> lookupReturnTypes(final Code code, final int lookup) {
        final String target = lookup < 0 ? "" : target(code.method.instructions.get(lookup));
        if (!target.startsWith(CLASS + "#getMethod(") && !target.startsWith(CLASS + "#getDeclaredMethod(")) {
            return null;
        }
        final Classes owners = this.classes(code, lookup, 2);
        if (owners.unknown() || !owners.trees().isEmpty()) {
            return null;
        }
        final Set<String> types = new LinkedHashSet<>();
        for (final String name : this.strings(code, lookup, 1)) {
            for (final String owner : owners.exact()) {
                final Set<String> returned = this.declaredReturnTypes(owner, name);
                if (returned == null) {
                    return null;
                }
                types.addAll(returned);
            }
        }
        return types;
    }

    /** The return classes of the methods of a name a class declares; null if none or one is no class. */
    private @Nullable Set<String> declaredReturnTypes(final String owner, final String name) {
        final List<Type> returns = this.require(owner).methods.stream()
                .filter(method -> method.name.equals(name))
                .map(method -> Type.getReturnType(method.desc))
                .toList();
        if (returns.isEmpty()) {
            return null;
        }
        final Set<String> types = new LinkedHashSet<>();
        for (final Type returned : returns) {
            if (returned.getSort() != Type.OBJECT
                    || returned.getInternalName().equals(OBJECT)
                    || this.isInterface(returned.getInternalName())) {
                return null;
            }
            types.add(returned.getInternalName());
        }
        return types;
    }

    /** The method a call instruction names ({@code owner#name descriptor}), empty for any other instruction. */
    private static String target(final AbstractInsnNode insn) {
        return insn instanceof MethodInsnNode call ? call.owner + "#" + call.name + call.desc : "";
    }

    private static String describe(final AbstractInsnNode insn) {
        if (insn instanceof MethodInsnNode call) {
            return "call " + call.owner + "#" + call.name + call.desc;
        }
        if (insn instanceof LdcInsnNode ldc) {
            return "ldc " + ldc.cst;
        }
        return "opcode " + insn.getOpcode();
    }
}
