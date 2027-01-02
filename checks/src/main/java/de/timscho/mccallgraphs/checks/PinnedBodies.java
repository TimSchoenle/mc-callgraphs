package de.timscho.mccallgraphs.checks;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * The methods of the pinned files by the numbers a published graph gives them, and which of them have their body in a
 * class file. The order is that of the file format: classes by the bytes of their name, methods as the class file has
 * them; of a class with several versions the last that Java 25 takes; of two with one name the first.
 */
final class PinnedBodies {
    private static final int JAVA = 25;
    private static final String VERSIONS = "META-INF/versions/";
    private static final byte[] CODE = "Code".getBytes(StandardCharsets.US_ASCII);

    private final Map<String, Type> types = new TreeMap<>();

    /** The classes of the file that is read, by the name of their entry without the version, then by version. */
    private final Map<String, Map<Integer, Type>> inFile = new TreeMap<>();

    /**
     * A class.
     *
     * @param name its name, a sign for each byte, so that it sorts by them
     * @param methods how many it has
     * @param withCode those that have a body, by their place in the class
     */
    record Type(String name, int methods, BitSet withCode) {}

    /**
     * All methods, numbered.
     *
     * @param count how many there are
     * @param withCode the numbers of those with a body
     */
    record Numbered(int count, BitSet withCode) {}

    /** Reads what follows the constants of a class file. */
    static Type type(final ByteBuffer in, final byte[][] constants) throws IOException {
        in.getShort(); // its access
        final String name = new String(
                constants[place(constants[Short.toUnsignedInt(in.getShort())])], StandardCharsets.ISO_8859_1);
        in.getShort(); // the class above
        for (int interfaces = Short.toUnsignedInt(in.getShort()); interfaces > 0; interfaces--) {
            in.getShort();
        }
        members(in, constants);
        final Type methods = members(in, constants);
        return new Type(name, methods.methods, methods.withCode);
    }

    private static int place(final byte[] reference) throws IOException {
        if (reference.length != 2) {
            throw new IOException("a class file without its name");
        }
        return Short.toUnsignedInt(ByteBuffer.wrap(reference).getShort());
    }

    /** Reads the fields or the methods; gives how many there are and which of them have code. */
    private static Type members(final ByteBuffer in, final byte[][] constants) {
        final int count = Short.toUnsignedInt(in.getShort());
        final BitSet withCode = new BitSet();
        for (int member = 0; member < count; member++) {
            in.position(in.position() + 6); // access, name, descriptor
            for (int attributes = Short.toUnsignedInt(in.getShort()); attributes > 0; attributes--) {
                if (Arrays.equals(constants[Short.toUnsignedInt(in.getShort())], CODE)) {
                    withCode.set(member);
                }
                in.position(Math.addExact(in.position() + 4, in.getInt(in.position())));
            }
        }
        return new Type("", count, withCode);
    }

    /** Takes a class of the file that is read. */
    void take(final String entry, final Type type) {
        final int end = entry.startsWith(VERSIONS) ? entry.indexOf('/', VERSIONS.length()) : -1;
        final int version = end < 0 ? 0 : Integer.parseInt(entry.substring(VERSIONS.length(), end));
        if (version <= JAVA) {
            this.inFile
                    .computeIfAbsent(entry.substring(end + 1), _ -> new HashMap<>())
                    .putIfAbsent(version, type);
        }
    }

    /** All classes of a file were given; those for a later Java count only if it says that it has some. */
    void endOfFile(final boolean hasVersions) {
        for (final Map<Integer, Type> versions : this.inFile.values()) {
            final int last = hasVersions ? versions.keySet().stream().reduce(0, Math::max) : 0;
            final Type type = versions.get(last);
            if (type != null) {
                this.types.putIfAbsent(type.name, type);
            }
        }
        this.inFile.clear();
    }

    Numbered numbered() {
        final BitSet withCode = new BitSet();
        int count = 0;
        for (final Type type : this.types.values()) {
            final int first = count;
            type.withCode.stream().forEach(place -> withCode.set(first + place));
            count += type.methods;
        }
        return new Numbered(count, withCode);
    }
}
