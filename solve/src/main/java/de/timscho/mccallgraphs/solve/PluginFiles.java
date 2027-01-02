package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.Comparator;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * The files of this project's class path entry, by what runs: each by its path in the entry (a jar, or a directory of
 * the compiled classes and resources), with the SHA-256 of a class file's canonical form ({@link #canonical}) or of
 * another file's bytes. The key of a call graph takes its plugin digests from these ({@link CallGraphKey}), so an edit
 * that leaves the bytecode as it is (a comment, Javadoc, a format change, a renamed local, a moved method) leaves the
 * key equal, and every edit of what runs changes it.
 */
final class PluginFiles {

    private static final String CLASS = ".class";

    /** The order of the canonical form's fields and methods: by name, then by descriptor. */
    private static final Comparator<FieldNode> FIELD_ORDER =
            Comparator.comparing((FieldNode field) -> field.name).thenComparing(field -> field.desc);

    private static final Comparator<MethodNode> METHOD_ORDER =
            Comparator.comparing((MethodNode method) -> method.name).thenComparing(method -> method.desc);

    private PluginFiles() {}

    /**
     * The digest of every file of a class path entry, by its path in the entry ({@code /} separated), sorted by UTF-8
     * bytes; a jar's directory entries are left out.
     *
     * @param entry the jar, or the directory of the compiled classes and resources
     * @return the SHA-256 of each file, as hexadecimal digits
     * @throws IOException if the entry or a file cannot be read, or a class file is malformed
     */
    static NavigableMap<String, String> digests(final Path entry) throws IOException {
        final NavigableMap<String, String> digests = new TreeMap<>(CallGraphText.BYTE_ORDER);
        if (Files.isDirectory(entry)) {
            try (Stream<Path> walk = Files.walk(entry)) {
                for (final Path file : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                    final String path = entry.relativize(file).toString().replace('\\', '/');
                    digests.put(path, digest(path, Files.readAllBytes(file)));
                }
            }
        } else {
            try (ZipFile jar = new ZipFile(entry.toFile())) {
                for (final ZipEntry file : Collections.list(jar.entries())) {
                    if (file.isDirectory()) {
                        continue;
                    }
                    try (InputStream in = jar.getInputStream(file)) {
                        digests.put(file.getName(), digest(file.getName(), in.readAllBytes()));
                    }
                }
            }
        }
        if (digests.isEmpty()) {
            throw new IOException("no plugin files in " + entry);
        }
        return digests;
    }

    /**
     * The bytes of one file of a class path entry.
     *
     * @param entry the jar, or the directory of the compiled classes and resources
     * @param path the file's path in the entry, {@code /} separated
     * @return its bytes, or null if the entry has no such file
     * @throws IOException if the entry or the file cannot be read
     */
    static byte @Nullable [] read(final Path entry, final String path) throws IOException {
        if (Files.isDirectory(entry)) {
            final Path file = entry.resolve(path);
            return Files.isRegularFile(file) ? Files.readAllBytes(file) : null;
        }
        try (ZipFile jar = new ZipFile(entry.toFile())) {
            final ZipEntry file = jar.getEntry(path);
            if (file == null || file.isDirectory()) {
                return null;
            }
            try (InputStream in = jar.getInputStream(file)) {
                return in.readAllBytes();
            }
        }
    }

    /** The digest of a file: of its canonical form for a class file, of its bytes for any other. */
    private static String digest(final String path, final byte[] bytes) throws IOException {
        return CallGraphText.hex(sha256().digest(path.endsWith(CLASS) ? canonical(path, bytes) : bytes));
    }

    /**
     * The canonical form of a class file: what the JVM runs, without what javac writes only for debuggers and
     * reflection on names, in one order. Left out are the attributes {@code SourceFile}, {@code SourceDebugExtension},
     * {@code LineNumberTable}, {@code LocalVariableTable}, {@code LocalVariableTypeTable} and {@code MethodParameters}
     * (no class of this project reads a parameter's name), and the constant pool is written anew from what is left;
     * the fields and the methods are sorted by name and descriptor. Kept are every instruction and operand, every
     * constant, signature, flag, annotation (visible or not), and the other attributes (inner classes, nest, record,
     * bootstrap methods, stack map frames).
     *
     * @param path the class file's path, for the message of a malformed one
     * @param bytes the class file
     * @return the canonical form
     * @throws IOException if the class file is malformed
     */
    static byte[] canonical(final String path, final byte[] bytes) throws IOException {
        final ClassNode node = new ClassNode();
        try {
            new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG);
        } catch (final IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
            // ASM signals a malformed or too new class file by these unchecked exceptions.
            throw new IOException("not a readable class file: " + path, e);
        }
        node.fields.sort(FIELD_ORDER);
        node.methods.sort(METHOD_ORDER);
        final ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform provides SHA-256", e);
        }
    }
}
