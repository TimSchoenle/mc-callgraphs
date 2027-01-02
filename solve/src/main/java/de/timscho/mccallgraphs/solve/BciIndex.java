package de.timscho.mccallgraphs.solve;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;

/**
 * The invoke instructions of the methods of a jar's classes, with their bytecode index, read from the class files
 * (JVMS 4). The analysis's intermediate form keeps only an instruction's line, so its call sites are matched to these
 * instructions by {@link #match}.
 */
final class BciIndex implements AutoCloseable {

    /**
     * One invoke instruction.
     *
     * @param bci the bytecode index
     * @param key the called name and descriptor, {@code name(desc)ret}
     * @param line the source line, or -1 without a line table entry
     */
    record Site(int bci, String key, int line) {}

    /**
     * The instructions of one method that call sites stand for.
     *
     * @param invokes the invoke instructions, keyed by the called name and descriptor
     * @param allocations the {@code new} instructions, keyed by the internal name of the allocated class
     * @param nops the bytecode indexes of the {@code nop} instructions
     */
    record Code(List<Site> invokes, List<Site> allocations, Set<Integer> nops) {}

    private static final int MAGIC = 0xCAFEBABE;

    /** The {@code nop} opcode (JVMS 6.5). */
    private static final int NOP = 0x00;

    /** The {@code new} opcode (JVMS 6.5). */
    private static final int NEW = 0xbb;

    /** Instruction lengths of the fixed-size opcodes (JVMS 6.5); 0 = variable length or unused. */
    private static final int[] SIZE = sizes();

    private final ZipFile jar;
    private final Map<String, Map<String, Code>> classes = new HashMap<>();

    /**
     * Opens the index of a jar.
     *
     * @param jar the jar
     * @throws IOException if the jar cannot be opened
     */
    BciIndex(final Path jar) throws IOException {
        this.jar = new ZipFile(jar.toFile());
    }

    /**
     * Returns the invoke instructions of a method, in bytecode order.
     *
     * @param internalClass the class's internal name
     * @param nameDesc the method's name and descriptor
     * @return the instructions, or null if the jar has no such class or method with code
     */
    @Nullable
    List<Site> sites(final String internalClass, final String nameDesc) {
        final Code code = this.lookup(internalClass, nameDesc);
        return code == null ? null : code.invokes();
    }

    /**
     * Returns the {@code new} instructions of a method, in bytecode order.
     *
     * @param internalClass the class's internal name
     * @param nameDesc the method's name and descriptor
     * @return the instructions, or null if the jar has no such class or method with code
     */
    @Nullable
    List<Site> allocations(final String internalClass, final String nameDesc) {
        final Code code = this.lookup(internalClass, nameDesc);
        return code == null ? null : code.allocations();
    }

    /**
     * Returns whether a method has a {@code nop} at a bytecode index.
     *
     * @param internalClass the class's internal name
     * @param nameDesc the method's name and descriptor
     * @param bci the bytecode index
     * @return whether the jar has such a method with code and the instruction there is a {@code nop}
     */
    boolean isNop(final String internalClass, final String nameDesc, final int bci) {
        final Code code = this.lookup(internalClass, nameDesc);
        return code != null && code.nops().contains(bci);
    }

    private @Nullable Code lookup(final String internalClass, final String nameDesc) {
        return this.classes.computeIfAbsent(internalClass, this::scan).get(nameDesc);
    }

    private Map<String, Code> scan(final String internalClass) {
        final ZipEntry entry = this.jar.getEntry(internalClass + ".class");
        if (entry == null) {
            return Map.of();
        }
        try (InputStream in = this.jar.getInputStream(entry)) {
            return parse(in.readAllBytes());
        } catch (final IOException e) {
            throw new UncheckedIOException("cannot read the class file of " + internalClass, e);
        }
    }

    @Override
    public void close() throws IOException {
        this.jar.close();
    }

    /**
     * Matches the call sites of a method in the analysis's order to its invoke instructions: the n-th site with a key
     * is the n-th instruction with that key, and their lines agree where both have one.
     *
     * @param method the method's key, for the message
     * @param keys the called name and descriptor of each site, in the analysis's order
     * @param lines the line of each site, -1 without one
     * @param sites the method's invoke instructions in bytecode order
     * @return the bytecode index of each site
     * @throws IllegalStateException if a site matches no instruction, an instruction no site, or the lines disagree
     */
    static int[] match(final String method, final List<String> keys, final int[] lines, final List<Site> sites) {
        final Map<String, List<Site>> byKey = new HashMap<>();
        for (final Site site : sites) {
            byKey.computeIfAbsent(site.key(), key -> new ArrayList<>()).add(site);
        }
        final Map<String, Integer> seen = new HashMap<>();
        final int[] bcis = new int[keys.size()];
        for (int index = 0; index < keys.size(); index++) {
            final String key = keys.get(index);
            final int occurrence = seen.merge(key, 1, Integer::sum) - 1;
            final List<Site> candidates = byKey.getOrDefault(key, List.of());
            if (occurrence >= candidates.size()) {
                throw new IllegalStateException(
                        "call site " + index + " (" + key + ") of " + method + " matches no invoke instruction");
            }
            final Site site = candidates.get(occurrence);
            if (site.line() >= 0 && lines[index] >= 0 && site.line() != lines[index]) {
                throw new IllegalStateException("call site " + index + " (" + key + ") of " + method + " is on line "
                        + lines[index] + ", its instruction at " + site.bci() + " on line " + site.line());
            }
            bcis[index] = site.bci();
        }
        // An instruction without a site (code the analysis left out) would shift the pairing of its key: refuse it.
        for (final Map.Entry<String, List<Site>> instructions : byKey.entrySet()) {
            final int matched = seen.getOrDefault(instructions.getKey(), 0);
            if (matched != instructions.getValue().size()) {
                throw new IllegalStateException(
                        method + " has " + instructions.getValue().size() + " invoke instructions of "
                                + instructions.getKey() + " but " + matched + " call sites");
            }
        }
        return bcis;
    }

    /**
     * Lists the invoke and {@code new} instructions of every method with code of a class file.
     *
     * @param bytes the class file
     * @return the instructions by method name and descriptor
     * @throws IOException if the class file is malformed
     */
    static Map<String, Code> parse(final byte[] bytes) throws IOException {
        final DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        if (in.readInt() != MAGIC) {
            throw new IOException("not a class file");
        }
        in.readUnsignedShort();
        in.readUnsignedShort();
        final int count = in.readUnsignedShort();
        final String[] utf = new String[count];
        final int[] first = new int[count];
        final int[] second = new int[count];
        int index = 1;
        while (index < count) {
            final int tag = in.readUnsignedByte();
            switch (tag) {
                case 1 -> utf[index] = in.readUTF();
                case 3, 4 -> in.readInt();
                case 5, 6 -> {
                    // A long or double takes two entries (JVMS 4.4.5).
                    in.readLong();
                    index++;
                }
                case 7, 8, 16, 19, 20 -> first[index] = in.readUnsignedShort();
                case 9, 10, 11, 12, 17, 18 -> {
                    first[index] = in.readUnsignedShort();
                    second[index] = in.readUnsignedShort();
                }
                case 15 -> {
                    in.readUnsignedByte();
                    in.readUnsignedShort();
                }
                default -> throw new IOException("unknown constant tag " + tag + " at " + index);
            }
            index++;
        }
        in.skipNBytes(6);
        in.skipNBytes(2L * in.readUnsignedShort());
        final int fields = in.readUnsignedShort();
        for (int field = 0; field < fields; field++) {
            in.skipNBytes(6);
            skipAttributes(in);
        }
        final Map<String, Code> result = new HashMap<>();
        final int methods = in.readUnsignedShort();
        for (int method = 0; method < methods; method++) {
            in.readUnsignedShort();
            final String name = utf[in.readUnsignedShort()];
            final String desc = utf[in.readUnsignedShort()];
            final int attributes = in.readUnsignedShort();
            for (int attribute = 0; attribute < attributes; attribute++) {
                final String attributeName = utf[in.readUnsignedShort()];
                final byte[] body = in.readNBytes(in.readInt());
                if ("Code".equals(attributeName)) {
                    result.put(name + desc, code(ByteBuffer.wrap(body), utf, first, second));
                }
            }
        }
        return result;
    }

    private static void skipAttributes(final DataInputStream in) throws IOException {
        final int attributes = in.readUnsignedShort();
        for (int attribute = 0; attribute < attributes; attribute++) {
            in.readUnsignedShort();
            in.skipNBytes(Integer.toUnsignedLong(in.readInt()));
        }
    }

    private static Code code(final ByteBuffer body, final String[] utf, final int[] first, final int[] second) {
        body.getShort();
        body.getShort();
        final int length = body.getInt();
        final int start = body.position();
        final int[][] lines = lineTable(body, start + length, utf);
        final List<Site> sites = new ArrayList<>();
        final List<Site> allocations = new ArrayList<>();
        final Set<Integer> nops = new HashSet<>();
        int pc = 0;
        while (pc < length) {
            final int op = Byte.toUnsignedInt(body.get(start + pc));
            if (op == NOP) {
                nops.add(pc);
            } else if (op == NEW) {
                // A class constant holds its name first.
                final int type = first[Short.toUnsignedInt(body.getShort(start + pc + 1))];
                allocations.add(new Site(pc, utf[type], lineAt(lines, pc)));
            } else if (isInvoke(op)) {
                // A method reference and an invokedynamic constant both hold their name and type second.
                final int nameAndType = second[Short.toUnsignedInt(body.getShort(start + pc + 1))];
                sites.add(new Site(pc, utf[first[nameAndType]] + utf[second[nameAndType]], lineAt(lines, pc)));
            }
            pc += size(body, start, pc, op);
        }
        return new Code(List.copyOf(sites), List.copyOf(allocations), Set.copyOf(nops));
    }

    private static boolean isInvoke(final int op) {
        return op >= 0xb6 && op <= 0xba;
    }

    /** The length of the instruction at {@code pc}. */
    private static int size(final ByteBuffer body, final int start, final int pc, final int op) {
        if (isInvoke(op)) {
            return op <= 0xb8 ? 3 : 5;
        }
        if (op == 0xaa) {
            final int aligned = (pc + 4) & ~3;
            final int low = body.getInt(start + aligned + 4);
            final int high = body.getInt(start + aligned + 8);
            return aligned - pc + 12 + 4 * (high - low + 1);
        }
        if (op == 0xab) {
            final int aligned = (pc + 4) & ~3;
            return aligned - pc + 8 + 8 * body.getInt(start + aligned + 4);
        }
        if (op == 0xc4) {
            return Byte.toUnsignedInt(body.get(start + pc + 1)) == 0x84 ? 6 : 4;
        }
        final int size = SIZE[op];
        if (size == 0) {
            throw new IllegalStateException("unknown opcode " + op + " at " + pc);
        }
        return size;
    }

    /** The line table of a code attribute, sorted by start index: pairs {start, line}. */
    private static int[][] lineTable(final ByteBuffer body, final int end, final String[] utf) {
        body.position(end);
        final int handlers = Short.toUnsignedInt(body.getShort());
        body.position(body.position() + 8 * handlers);
        final List<int[]> lines = new ArrayList<>();
        final int attributes = Short.toUnsignedInt(body.getShort());
        for (int attribute = 0; attribute < attributes; attribute++) {
            final String name = utf[Short.toUnsignedInt(body.getShort())];
            final int length = body.getInt();
            final int next = body.position() + length;
            if ("LineNumberTable".equals(name)) {
                final int entries = Short.toUnsignedInt(body.getShort());
                for (int entry = 0; entry < entries; entry++) {
                    lines.add(new int[] {Short.toUnsignedInt(body.getShort()), Short.toUnsignedInt(body.getShort())});
                }
            }
            body.position(next);
        }
        lines.sort((left, right) -> Integer.compare(left[0], right[0]));
        return lines.toArray(new int[0][]);
    }

    private static int lineAt(final int[][] lines, final int pc) {
        int line = -1;
        for (final int[] entry : lines) {
            if (entry[0] > pc) {
                break;
            }
            line = entry[1];
        }
        return line;
    }

    private static int[] sizes() {
        final int[] size = new int[256];
        for (int op = 0x00; op <= 0xc9; op++) {
            size[op] = 1;
        }
        size[0x10] = 2;
        size[0x11] = 3;
        size[0x12] = 2;
        size[0x13] = 3;
        size[0x14] = 3;
        for (int op = 0x15; op <= 0x19; op++) {
            size[op] = 2;
        }
        for (int op = 0x36; op <= 0x3a; op++) {
            size[op] = 2;
        }
        size[0x84] = 3;
        for (int op = 0x99; op <= 0xa8; op++) {
            size[op] = 3;
        }
        size[0xa9] = 2;
        size[0xaa] = 0;
        size[0xab] = 0;
        for (int op = 0xb2; op <= 0xb5; op++) {
            size[op] = 3;
        }
        size[0xbb] = 3;
        size[0xbc] = 2;
        size[0xbd] = 3;
        size[0xc0] = 3;
        size[0xc1] = 3;
        size[0xc4] = 0;
        size[0xc5] = 4;
        size[0xc6] = 3;
        size[0xc7] = 3;
        size[0xc8] = 5;
        size[0xc9] = 5;
        return size;
    }
}
