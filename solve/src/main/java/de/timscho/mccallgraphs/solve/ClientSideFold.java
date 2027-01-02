package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * The premise that every level the client analyses is client-side, applied to a copy of the client jar before the
 * analysis reads it. The client-side getter is the probe profile's ({@code "clientSideGetter"}, a method key {@code
 * owner#name(descriptor)} that returns a boolean); under the premise every {@code invokevirtual} of it on a receiver
 * typed as its owner or a subclass of the owner returns true. A test of the result right after the call ({@code ifeq}
 * or {@code ifne}, with no other instruction and no label between them, so no other path merges a value into the test)
 * is folded: the call becomes {@code pop nop nop}, a test that jumps on false three {@code nop}s, a test that jumps on
 * true a {@code goto} to its target. The frames are then computed anew, which replaces the code that no path reaches
 * any more by {@code nop ... athrow} of the same length and takes it out of the exception handler ranges, so the
 * analysis's front end leaves it out of the intermediate form.
 *
 * <p>Every rewrite keeps each instruction's length, so no bytecode index moves: the call sites the graph keeps are at
 * their indices in the client jar, which {@link #write} checks. Not folded, and so analysed with both branches: a
 * result stored or merged before its test, and a call through an interface or a class outside the owner's hierarchy
 * (an implementation there may answer false). The folded call itself is no call site of the graph any more: the getter
 * reads a field and has no other effect, which the premise replaces by its value.
 */
final class ClientSideFold {

    /** The file name of the folded copy in the analysis's scratch directory. */
    static final String JAR = "client-side-folded.jar";

    private static final System.Logger LOG = System.getLogger(ClientSideFold.class.getName());
    private static final String CLASS_SUFFIX = ".class";
    private static final String OBJECT = "java/lang/Object";
    private static final int NOPS_PER_INSTRUCTION = 3;
    /** A getter without parameters: the fold's one {@code pop} takes exactly its receiver off the stack. */
    private static final String GETTER_DESCRIPTOR = "()Z";

    private final String owner;
    private final String name;
    private final String descriptor;
    private final Map<String, String> superclasses = new HashMap<>();
    private final Set<String> hierarchy = new HashSet<>();

    private final Set<String> instanceless;
    private int foldedInstanceOfs;
    private final List<FoldLoss> losses = new ArrayList<>();

    /** What the last fold of this program took out; the solve that follows it writes the rows. */
    private static volatile List<FoldLoss> last = List.of();

    /** What the last {@link #write} took out of the client, per premise and method; empty before the first one. */
    static List<FoldLoss> lastLosses() {
        return last;
    }

    private ClientSideFold(final String getter, final Set<String> instanceless) {
        this.instanceless = instanceless;
        final int hash = getter.indexOf('#');
        final int open = getter.indexOf('(', hash + 1);
        if (hash <= 0 || open <= hash + 1 || !getter.substring(open).equals(GETTER_DESCRIPTOR)) {
            throw new IllegalArgumentException("not a method key owner#name()Z of a boolean getter: " + getter);
        }
        this.owner = getter.substring(0, hash);
        this.name = getter.substring(hash + 1, open);
        this.descriptor = getter.substring(open);
    }

    /**
     * Writes the folded copy of a client jar: every entry as it is, the classes with a folded test rewritten.
     *
     * @param client the client jar
     * @param target the copy to write
     * @param getter the client-side getter, as a method key {@code owner#name(descriptor)} returning a boolean
     * @return the count of folded tests
     * @throws IllegalArgumentException if the getter is no such method key
     * @throws IllegalStateException if the client declares no class of the getter's owner, the owner declares no such
     *     method, a subclass of the owner overrides it, no test of it is folded, or a rewrite moved a call or allocation
     *     site
     * @throws IOException if the jar cannot be read or the copy cannot be written
     */
    static int write(final Path client, final Path target, final String getter) throws IOException {
        return write(client, target, getter, Set.of());
    }

    /**
     * Writes the folded copy of a client jar as {@link #write(Path, Path, String)} does, with the {@code instanceof}
     * tests of classes without an instance ({@link InstancelessClasses}) folded too: an {@code instanceof} of such a
     * class, tested right after it by {@code ifeq} or {@code ifne}, is false. A stored or merged result stays, as does
     * a test of an array of the class.
     *
     * @param client the client jar
     * @param target the copy to write
     * @param getter the client-side getter, as a method key {@code owner#name(descriptor)} returning a boolean
     * @param instanceless the internal names of the classes without an instance, empty to fold no {@code instanceof}
     * @return the count of folded tests of the getter
     * @throws IllegalArgumentException as {@link #write(Path, Path, String)}
     * @throws IllegalStateException as {@link #write(Path, Path, String)}, or if there are classes without an instance
     *     but no {@code instanceof} of them is folded
     * @throws IOException if the jar cannot be read or the copy cannot be written
     */
    static int write(final Path client, final Path target, final String getter, final Set<String> instanceless)
            throws IOException {
        final ClientSideFold fold = new ClientSideFold(getter, instanceless);
        int folded = 0;
        try (ZipFile jar = new ZipFile(client.toFile())) {
            fold.readSuperclasses(jar);
            Files.createDirectories(target.toAbsolutePath().getParent());
            try (OutputStream file = Files.newOutputStream(target);
                    ZipOutputStream out = new ZipOutputStream(file)) {
                final Enumeration<? extends ZipEntry> entries = jar.entries();
                while (entries.hasMoreElements()) {
                    final ZipEntry entry = entries.nextElement();
                    byte[] bytes = read(jar, entry);
                    if (entry.getName().endsWith(CLASS_SUFFIX)) {
                        final ClassNode node = new ClassNode();
                        final ClassReader reader = new ClassReader(bytes);
                        reader.accept(node, 0);
                        final int count = fold.fold(node);
                        final int instanceOfs = fold.foldInstanceOfs(node);
                        fold.foldedInstanceOfs += instanceOfs;
                        if (count > 0 || instanceOfs > 0) {
                            final byte[] original = bytes;
                            bytes = fold.rewrite(reader, node, original);
                            folded += count;
                            fold.tellLosses(node.name, original, count > 0, instanceOfs > 0, bytes);
                        }
                    }
                    out.putNextEntry(ArchiveEntries.named(entry.getName()));
                    out.write(bytes);
                    out.closeEntry();
                }
            }
        }
        if (folded == 0) {
            throw new IllegalStateException("no test of the client-side getter " + getter
                    + " is folded: the premise would be a key line without effect");
        }
        fold.reportInstanceOfs();
        last = List.copyOf(fold.losses);
        return folded;
    }

    /**
     * Keeps what the fold of one class took out, by premise. In a class with tests of both kinds, the calls and
     * allocations missing after a fold of the getter's tests alone are the getter's; those missing only with both rest
     * on the classes without an instance.
     */
    private void tellLosses(
            final String type, final byte[] original, final boolean getter, final boolean instanceOf, final byte[] both)
            throws IOException {
        final Map<String, BciIndex.Code> before = BciIndex.parse(original);
        final Map<String, BciIndex.Code> after = BciIndex.parse(both);
        Map<String, BciIndex.Code> getterOnly = getter ? after : before;
        if (getter && instanceOf) {
            final ClassReader reader = new ClassReader(original);
            final ClassNode node = new ClassNode();
            reader.accept(node, 0);
            this.fold(node);
            getterOnly = BciIndex.parse(this.rewrite(reader, node, original));
        }
        this.losses.addAll(FoldLoss.between(CallGraphRun.CLIENT_SIDE_GETTER_LINE, type, before, getterOnly));
        this.losses.addAll(FoldLoss.between(CallGraphRun.INSTANCE_OF_FOLD_OPTION, type, getterOnly, after));
    }

    /** Logs the count of folded {@code instanceof} tests; fails if there are classes to fold but no test was. */
    private void reportInstanceOfs() {
        if (this.instanceless.isEmpty()) {
            return;
        }
        if (this.foldedInstanceOfs == 0) {
            throw new IllegalStateException("no instanceof test of " + this.instanceless
                    + " is folded: the option would be in the key without effect");
        }
        LOG.log(
                System.Logger.Level.INFO,
                "folded {0} instanceof tests of the classes without an instance {1}",
                this.foldedInstanceOfs,
                this.instanceless);
    }

    private static byte[] read(final ZipFile jar, final ZipEntry entry) throws IOException {
        try (InputStream in = jar.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    /**
     * Reads the superclass of every class of the jar and the owner's hierarchy (the owner and its subclasses), and
     * requires the getter declared by the owner and overridden by no subclass, so that every folded call dispatches to
     * the owner's getter, the one the premise is about.
     */
    private void readSuperclasses(final ZipFile jar) throws IOException {
        final Set<String> declarers = new HashSet<>();
        final Enumeration<? extends ZipEntry> entries = jar.entries();
        while (entries.hasMoreElements()) {
            final ZipEntry entry = entries.nextElement();
            if (entry.getName().endsWith(CLASS_SUFFIX)) {
                final ClassNode node = new ClassNode();
                new ClassReader(read(jar, entry)).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
                if (node.superName != null) {
                    this.superclasses.put(node.name, node.superName);
                }
                if (this.declares(node)) {
                    declarers.add(node.name);
                }
            }
        }
        if (!this.superclasses.containsKey(this.owner)) {
            throw new IllegalStateException(
                    "the client declares no class " + this.owner + " of the client-side getter");
        }
        for (final String type : this.superclasses.keySet()) {
            if (this.ancestors(type).contains(this.owner)) {
                this.hierarchy.add(type);
            }
        }
        this.requireOnlyOwnerDeclares(declarers);
    }

    /** Requires the getter declared by the owner and by no other class of the owner's hierarchy. */
    private void requireOnlyOwnerDeclares(final Set<String> declarers) {
        if (!declarers.contains(this.owner)) {
            throw new IllegalStateException(
                    "the class " + this.owner + " declares no client-side getter " + this.name + this.descriptor);
        }
        for (final String type : this.hierarchy) {
            if (!type.equals(this.owner) && declarers.contains(type)) {
                throw new IllegalStateException("the subclass " + type + " overrides the client-side getter "
                        + this.owner + "#" + this.name + this.descriptor);
            }
        }
    }

    /** Whether a class declares a method of the getter's name and descriptor that is not static. */
    private boolean declares(final ClassNode node) {
        for (final MethodNode method : node.methods) {
            if (this.name.equals(method.name)
                    && this.descriptor.equals(method.desc)
                    && (method.access & Opcodes.ACC_STATIC) == 0) {
                return true;
            }
        }
        return false;
    }

    /** The class and its superclasses the jar declares, nearest first, ending at a class the jar does not declare. */
    private List<String> ancestors(final String type) {
        final List<String> chain = new ArrayList<>();
        for (String current = type; current != null; current = this.superclasses.get(current)) {
            chain.add(current);
        }
        return chain;
    }

    /** Folds the tests of the getter's result in every method of a class; returns their count. */
    private int fold(final ClassNode node) {
        int count = 0;
        for (final MethodNode method : node.methods) {
            final List<MethodInsnNode> calls = new ArrayList<>();
            for (final AbstractInsnNode instruction : method.instructions) {
                if (this.isGuard(instruction)) {
                    calls.add((MethodInsnNode) instruction);
                }
            }
            for (final MethodInsnNode call : calls) {
                foldGuard(method.instructions, call, (JumpInsnNode) call.getNext());
            }
            count += calls.size();
        }
        return count;
    }

    /** Whether an instruction is a call of the getter on the owner's hierarchy, tested right after it. */
    private boolean isGuard(final AbstractInsnNode instruction) {
        return instruction instanceof final MethodInsnNode call
                && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                && this.name.equals(call.name)
                && this.descriptor.equals(call.desc)
                && this.hierarchy.contains(call.owner)
                && call.getNext() instanceof final JumpInsnNode test
                && (test.getOpcode() == Opcodes.IFEQ || test.getOpcode() == Opcodes.IFNE);
    }

    /** Folds the tests of the classes without an instance in every method of a class; returns their count. */
    private int foldInstanceOfs(final ClassNode node) {
        int count = 0;
        for (final MethodNode method : node.methods) {
            final List<AbstractInsnNode> tests = new ArrayList<>();
            for (final AbstractInsnNode instruction : method.instructions) {
                if (this.isInstanceOfGuard(instruction)) {
                    tests.add(instruction);
                }
            }
            for (final AbstractInsnNode test : tests) {
                foldTest(method.instructions, test, (JumpInsnNode) test.getNext(), Opcodes.IFEQ);
            }
            count += tests.size();
        }
        return count;
    }

    /** Whether an instruction tests a value for a class without an instance, the result branched on right after it. */
    private boolean isInstanceOfGuard(final AbstractInsnNode instruction) {
        return instruction instanceof final TypeInsnNode check
                && check.getOpcode() == Opcodes.INSTANCEOF
                && this.instanceless.contains(check.desc)
                && check.getNext() instanceof final JumpInsnNode test
                && (test.getOpcode() == Opcodes.IFEQ || test.getOpcode() == Opcodes.IFNE);
    }

    /** Replaces the call by {@code pop nop nop} and the test by its outcome when the getter returns true. */
    private static void foldGuard(final InsnList code, final MethodInsnNode call, final JumpInsnNode test) {
        foldTest(code, call, test, Opcodes.IFNE);
    }

    /**
     * Replaces an instruction of three bytes that takes one value and gives a boolean by {@code pop nop nop}, and the
     * jump on the boolean by its outcome: a {@code goto} for the opcode that jumps, else three {@code nop}s.
     */
    private static void foldTest(
            final InsnList code, final AbstractInsnNode value, final JumpInsnNode test, final int jumping) {
        code.insertBefore(value, new InsnNode(Opcodes.POP));
        code.insertBefore(value, new InsnNode(Opcodes.NOP));
        code.insertBefore(value, new InsnNode(Opcodes.NOP));
        code.remove(value);
        if (test.getOpcode() == jumping) {
            code.set(test, new JumpInsnNode(Opcodes.GOTO, test.label));
            return;
        }
        for (int nop = 0; nop < NOPS_PER_INSTRUCTION; nop++) {
            code.insertBefore(test, new InsnNode(Opcodes.NOP));
        }
        code.remove(test);
    }

    /**
     * Writes a folded class with frames computed anew, over the constant pool of the original so no constant
     * instruction changes its length, and checks that every call and allocation site the rewrite keeps is where it was.
     */
    private byte[] rewrite(final ClassReader reader, final ClassNode node, final byte[] original) throws IOException {
        final ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_FRAMES) {
            @Override
            protected String getCommonSuperClass(final String first, final String second) {
                return ClientSideFold.this.commonSuperclass(first, second);
            }
        };
        node.accept(writer);
        final byte[] folded = writer.toByteArray();
        requireSitesKept(node.name, BciIndex.parse(original), BciIndex.parse(folded));
        return folded;
    }

    /**
     * The nearest common superclass the jar declares, else {@value #OBJECT}. The analysis does not verify the frames,
     * so a frame that names a wider type than the verifier would stays without effect.
     */
    private String commonSuperclass(final String first, final String second) {
        final List<String> chain = this.ancestors(first);
        for (final String type : this.ancestors(second)) {
            if (chain.contains(type)) {
                return type;
            }
        }
        return OBJECT;
    }

    /** Requires every site of the folded class at an index and with a line where the original has the same site. */
    private static void requireSitesKept(
            final String type, final Map<String, BciIndex.Code> original, final Map<String, BciIndex.Code> folded) {
        for (final Map.Entry<String, BciIndex.Code> method : folded.entrySet()) {
            final BciIndex.Code before = original.get(method.getKey());
            if (before == null
                    || !before.invokes().containsAll(method.getValue().invokes())
                    || !before.allocations().containsAll(method.getValue().allocations())) {
                throw new IllegalStateException(
                        "folding the client-side tests moved a site of " + type + "#" + method.getKey());
            }
        }
    }
}
