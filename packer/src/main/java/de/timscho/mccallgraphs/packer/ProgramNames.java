package de.timscho.mccallgraphs.packer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * The classes and methods of one jar in the order a published graph counts them in. The place in its list is the number
 * of a name. These are the numbers within this jar alone; a graph counts over all its pinned files.
 *
 * @param classes {@code a/b/C}, sorted by the bytes of the name
 * @param methods {@code a/b/C#m(I)V}, class by class, in the order of the class file
 */
public record ProgramNames(List<String> classes, List<String> methods) {

    /** Copies the lists. */
    public ProgramNames {
        classes = List.copyOf(classes);
        methods = List.copyOf(methods);
    }

    /**
     * Reads the names of a jar.
     *
     * @param jar the jar, whose checksum the caller has checked
     * @return its names
     * @throws IOException if it cannot be read
     */
    public static ProgramNames read(final Path jar) throws IOException {
        final JarNames names = JarNames.read(jar);
        return new ProgramNames(names.classes(), names.methods());
    }
}
