package de.timscho.mccallgraphs.packer;

import java.nio.file.Path;
import java.util.List;

/**
 * The files the numbers of a published graph point into. Each is fixed by its checksum; the caller checks that before.
 *
 * @param program the jar of the game: the client, or the inner jar of the server's bundle
 * @param libraries the jars of its libraries, in the order of the class path
 * @param runtime the folder of the Java runtime with {@code release}, {@code lib/modules} and {@code lib/jrt-fs.jar}.
 *     The last one only reads the other files and is no input of the graph: it is a copy from the Java that runs the
 *     solver
 */
public record PinnedFiles(Path program, List<Path> libraries, Path runtime) {

    /** Copies the list. */
    public PinnedFiles {
        libraries = List.copyOf(libraries);
    }
}
