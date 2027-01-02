package de.timscho.mccallgraphs.checks;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Every word in a text of a class file of the pinned files: the letters and digits between two other signs. And which
 * methods have their body in such a file. It reads the class files itself, because a jar may hold classes for a later
 * Java that the library's reader refuses.
 */
final class JarWords {
    private static final int MAGIC = 0xCAFEBABE;
    private static final String CLASS = ".class";

    private final Set<String> words = new HashSet<>();
    private final PinnedBodies bodies = new PinnedBodies();

    private JarWords() {}

    /**
     * What the pinned files hold.
     *
     * @param words the words in their texts
     * @param bodies the methods that have their body there
     */
    record Found(Set<String> words, PinnedBodies.Numbered bodies) {}

    /** What is in jars and, for a folder, in the Java runtime there. The jars come first, as in the program's own order. */
    static Found read(final List<Path> pinned) throws IOException {
        final JarWords reader = new JarWords();
        for (final Path one : pinned) {
            if (!Files.isDirectory(one)) {
                reader.jar(one);
            }
        }
        for (final Path one : pinned) {
            if (Files.isDirectory(one)) {
                reader.runtime(one);
            }
        }
        return new Found(reader.words, reader.bodies.numbered());
    }

    private void runtime(final Path folder) throws IOException {
        try (FileSystem image = FileSystems.newFileSystem(URI.create("jrt:/"), Map.of("java.home", folder.toString()));
                Stream<Path> all = Files.walk(image.getPath("/modules"))) {
            for (final Path one : (Iterable<Path>) all::iterator) {
                if (one.toString().endsWith(CLASS)) {
                    this.bodies.take(one.toString(), this.type(Files.readAllBytes(one)));
                }
            }
        }
        this.bodies.endOfFile(false);
    }

    private void jar(final Path path) throws IOException {
        try (ZipInputStream in = new ZipInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            boolean hasEntry = false;
            boolean hasVersions = false;
            ZipEntry entry = in.getNextEntry();
            while (entry != null) {
                hasEntry = true;
                if (entry.getName().endsWith(CLASS)) {
                    this.bodies.take(entry.getName(), this.type(in.readAllBytes()));
                } else if (entry.getName().equalsIgnoreCase(JarFile.MANIFEST_NAME)) {
                    hasVersions = Boolean.parseBoolean(
                            new Manifest(in).getMainAttributes().getValue(Attributes.Name.MULTI_RELEASE));
                }
                entry = in.getNextEntry();
            }
            if (!hasEntry) {
                throw new IOException("a pinned file is no jar");
            }
            this.bodies.endOfFile(hasVersions);
        }
    }

    /** Takes the words of a class file; gives its name and methods. */
    private PinnedBodies.Type type(final byte[] data) throws IOException {
        final ByteBuffer in = ByteBuffer.wrap(data);
        if (in.remaining() < 10 || in.getInt() != MAGIC) {
            throw new IOException("a class file that is none");
        }
        in.getInt(); // its version
        final int entries = Short.toUnsignedInt(in.getShort());
        final byte[][] constants = new byte[entries][];
        int entry = 1;
        while (entry < entries) {
            entry += this.constant(in, constants, entry);
        }
        return PinnedBodies.type(in, constants);
    }

    /** Reads one constant and keeps its content; gives the number of places it takes. */
    private int constant(final ByteBuffer in, final byte[][] constants, final int entry) throws IOException {
        final int tag = in.get();
        final int size = switch (tag) {
            case 1 -> Short.toUnsignedInt(in.getShort());
            case 7, 8, 16, 19, 20 -> 2;
            case 15 -> 3;
            case 3, 4, 9, 10, 11, 12, 17, 18 -> 4;
            case 5, 6 -> 8;
            default -> throw new IOException("a class file with an unknown constant");
        };
        final byte[] content = new byte[size];
        in.get(content);
        constants[entry] = content;
        if (tag == 1) {
            this.text(content);
        }
        return tag == 5 || tag == 6 ? 2 : 1;
    }

    private void text(final byte[] data) {
        int from = 0;
        for (int i = 0; i <= data.length; i++) {
            if (i == data.length || !isPart(data[i])) {
                if (i > from) {
                    this.words.add(new String(data, from, i - from, StandardCharsets.US_ASCII));
                }
                from = i + 1;
            }
        }
    }

    /** Whether a byte is a letter or a digit. */
    static boolean isPart(final int sign) {
        return (sign >= '0' && sign <= '9') || (sign >= 'A' && sign <= 'Z') || (sign >= 'a' && sign <= 'z');
    }
}
