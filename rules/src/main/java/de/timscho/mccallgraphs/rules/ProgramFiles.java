package de.timscho.mccallgraphs.rules;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * The pinned files a result was made from.
 *
 * @param program the jar of the game that was analysed
 * @param libraries the jars of its libraries, in the order of the class path
 * @param runtime the folder of the Java runtime that was analysed
 */
public record ProgramFiles(Path program, List<Path> libraries, Path runtime) {

    /** Copies the list. */
    public ProgramFiles {
        libraries = List.copyOf(libraries);
    }

    /** All jars, each once, the program first. */
    List<Path> jars() {
        return Stream.concat(Stream.of(this.program), this.libraries.stream())
                .distinct()
                .toList();
    }
}
